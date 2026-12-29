@file:Suppress("ForbiddenImport", "MagicNumber")

package com.clibeats.presentation.search

import com.clibeats.data.home.HomeFeedRepository
import com.clibeats.data.network.NetworkMonitor
import com.clibeats.data.preferences.AppPreferences
import com.clibeats.data.provider.YouTubeMusicProvider
import com.clibeats.data.provider.api.InnerTubeApi
import com.clibeats.data.provider.api.InnerTubeHeaderInterceptor
import com.clibeats.data.provider.api.InnerTubeSessionManager
import com.clibeats.data.provider.youtube.StreamCacheManager
import com.clibeats.domain.model.Playlist
import com.clibeats.domain.model.Track
import com.clibeats.domain.provider.MusicProvider
import com.clibeats.domain.provider.ProviderRegistry
import com.clibeats.domain.provider.ProviderResult
import com.clibeats.domain.repository.PlaybackRepository
import com.google.common.truth.Truth.assertThat
import com.jakewharton.retrofit2.converter.kotlinx.serialization.asConverterFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import retrofit2.HttpException
import retrofit2.Response
import retrofit2.Retrofit
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
class SearchReliabilityTest {
    private val testDispatcher = StandardTestDispatcher()
    private lateinit var server: MockWebServer
    private lateinit var appPreferences: AppPreferences
    private lateinit var playbackRepository: PlaybackRepository

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        server = MockWebServer()
        server.start()
        appPreferences = mock()
        playbackRepository = mock()
        whenever(appPreferences.autoplayEnabled).thenReturn(flowOf(true))
        whenever(appPreferences.recentSearchTracks).thenReturn(flowOf(emptyList()))
    }

    @After
    fun tearDown() {
        server.shutdown()
        Dispatchers.resetMain()
    }

    private fun buildProviderWithServer(session: InnerTubeSessionManager): YouTubeMusicProvider {
        val client =
            OkHttpClient.Builder()
                .addInterceptor(InnerTubeHeaderInterceptor(session))
                .build()
        session.attachClient(client)
        val json = Json { ignoreUnknownKeys = true }
        val api =
            Retrofit.Builder()
                .baseUrl(server.url("/youtubei/v1/"))
                .client(client)
                .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
                .build()
                .create(InnerTubeApi::class.java)
        return YouTubeMusicProvider(
            api = api,
            poTokenGenerator = mock(),
            streamCacheManager = StreamCacheManager(),
            newPipeExtractorResolver = mock(),
            sessionManager = session,
        )
    }

    @Test
    fun `HTTP 403 triggers session reset and single automatic recovery without app restart`() =
        runTest {
            val session = InnerTubeSessionManager(server.url("/youtubei/v1/visitor_id").toString())
            session.recordVisitorData("STALE_VISITOR")
            val provider = buildProviderWithServer(session)

            // 1st search returns 403 -> visitor_id handshake returns fresh token -> retry gets 200.
            server.enqueue(MockResponse().setResponseCode(403).setBody("""{"error":{"code":403}}"""))
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody("""{"responseContext":{"visitorData":"FRESH_VISITOR_HANDSHAKE"}}"""),
            )
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody("""{"responseContext":{"visitorData":"FRESH_VISITOR_200"},"contents":{}}"""),
            )

            val result = provider.search("Nod krai")

            assertThat(result).isInstanceOf(ProviderResult.Success::class.java)
            assertThat(session.currentVisitorData()).isEqualTo("FRESH_VISITOR_200")
            val firstReq = server.takeRequest()
            val visitorReq = server.takeRequest()
            val retryReq = server.takeRequest()
            assertThat(firstReq.getHeader("X-Goog-Visitor-Id")).isEqualTo("STALE_VISITOR")
            assertThat(visitorReq.path).contains("visitor_id")
            assertThat(retryReq.getHeader("X-Goog-Visitor-Id")).isEqualTo("FRESH_VISITOR_HANDSHAKE")
            assertThat(retryReq.getHeader("X-YouTube-Client-Name"))
                .isEqualTo(InnerTubeSessionManager.WEB_REMIX_CLIENT_ID)
        }

    @Test
    fun `classifies HTTP 403 429 5xx timeout DNS and rethrows cancellation`() =
        runTest {
            val api = mock<InnerTubeApi>()
            val provider = YouTubeMusicProvider(api, mock(), StreamCacheManager(), mock())

            whenever(api.search(any())).thenThrow(
                HttpException(Response.error<Any>(403, "".toResponseBody(null))),
            )
            assertThat((provider.search("q") as ProviderResult.Error).message).contains("403")

            whenever(api.search(any())).thenThrow(
                HttpException(Response.error<Any>(429, "".toResponseBody(null))),
            )
            assertThat((provider.search("q") as ProviderResult.Error).message).contains("429")

            whenever(api.search(any())).thenThrow(
                HttpException(Response.error<Any>(503, "".toResponseBody(null))),
            )
            assertThat((provider.search("q") as ProviderResult.Error).message).contains("503")

            whenever(api.search(any())).thenAnswer { throw SocketTimeoutException("read timed out") }
            assertThat((provider.search("q") as ProviderResult.Error).message).contains("timed out")

            whenever(api.search(any())).thenAnswer { throw UnknownHostException("music.youtube.com") }
            assertThat((provider.search("q") as ProviderResult.Error).message).contains("DNS")

            whenever(api.search(any())).thenAnswer { throw CancellationException("cancelled by new query") }
            var cancelled = false
            try {
                provider.search("q")
            } catch (_: CancellationException) {
                cancelled = true
            }
            assertThat(cancelled).isTrue()
        }

    @Test
    fun `retry with unchanged query fires fresh online request without touching local results`() =
        runTest {
            val localCalls = AtomicInteger(0)
            val onlineCalls = AtomicInteger(0)
            val localTrack = track("local:nod", "Nod-Krai", "HOYO-MiX", "local")
            val onlineTrack = track("yt:nod", "Nod-Krai", "HOYO-MiX", "youtube_music")

            val local =
                fakeProvider("local") {
                    localCalls.incrementAndGet()
                    ProviderResult.Success(listOf(localTrack))
                }
            val online =
                fakeProvider("youtube_music") {
                    if (onlineCalls.incrementAndGet() == 1) {
                        ProviderResult.Error("Online search rejected (HTTP 403)")
                    } else {
                        ProviderResult.Success(listOf(onlineTrack))
                    }
                }
            val vm = SearchViewModel(registry(online, local), appPreferences, playbackRepository)

            vm.onQueryChange("Nod krai")
            testDispatcher.scheduler.runCurrent()
            assertThat(localCalls.get()).isEqualTo(1)

            advanceTimeBy(350L)
            testDispatcher.scheduler.runCurrent()
            assertThat(onlineCalls.get()).isEqualTo(1)
            val afterFail = vm.searchResults.value as SearchUiState.Success
            assertThat(afterFail.tracks).containsExactly(localTrack)
            assertThat(afterFail.onlineError).contains("403")

            // Press Retry with exact same query -> online fires fresh attempt #2, local is NOT re-queried!
            vm.retrySearch()
            testDispatcher.scheduler.runCurrent()
            assertThat(onlineCalls.get()).isEqualTo(2)
            assertThat(localCalls.get()).isEqualTo(1)
            val recovered = vm.searchResults.value as SearchUiState.Success
            assertThat(recovered.tracks).containsExactly(localTrack, onlineTrack).inOrder()
            assertThat(recovered.onlineError).isNull()
        }

    @Test
    fun `failed local search preserves online results and failed playlist search preserves songs`() =
        runTest {
            val onlineTrack = track("yt:1", "Blinding Lights", "The Weeknd", "youtube_music")
            val local = fakeProvider("local") { ProviderResult.Error("DB busy") }
            val online = fakeProvider("youtube_music") { ProviderResult.Success(listOf(onlineTrack)) }
            val homeRepo = mock<HomeFeedRepository>()
            whenever(homeRepo.searchPlaylists(any())).thenThrow(RuntimeException("playlist 403"))

            val vm =
                SearchViewModel(
                    providerRegistry = registry(online, local),
                    appPreferences = appPreferences,
                    playbackRepository = playbackRepository,
                    homeFeedRepository = homeRepo,
                )

            vm.onQueryChange("Blinding Lights")
            vm.togglePlaylistsExpanded()
            advanceTimeBy(500L)
            testDispatcher.scheduler.runCurrent()

            val state = vm.searchResults.value as SearchUiState.Success
            assertThat(state.tracks).containsExactly(onlineTrack)
            assertThat(state.onlineError).isNull()
            assertThat(vm.playlistResults.value).isEmpty()
            assertThat(vm.playlistStatus.value.failed).isTrue()
        }

    @Test
    fun `rapid typing debounces without redundant requests and cancels obsolete in-flight call`() =
        runTest {
            val requestedQueries = mutableListOf<String>()
            val firstCancelled = AtomicBoolean(false)
            val gate = CompletableDeferred<Unit>()
            val local = fakeProvider("local") { ProviderResult.Success(emptyList()) }
            val online =
                fakeProvider("youtube_music") { q ->
                    requestedQueries += q
                    if (q == "Nod") {
                        try {
                            gate.await()
                        } catch (c: CancellationException) {
                            firstCancelled.set(true)
                            throw c
                        }
                    }
                    ProviderResult.Success(listOf(track("yt:$q", q, "Artist", "youtube_music")))
                }
            val vm = SearchViewModel(registry(online, local), appPreferences, playbackRepository)

            // Type N -> No -> Nod rapidly within debounce window
            vm.onQueryChange("N")
            advanceTimeBy(80L)
            vm.onQueryChange("No")
            advanceTimeBy(80L)
            vm.onQueryChange("Nod")
            advanceTimeBy(320L)
            testDispatcher.scheduler.runCurrent()
            assertThat(requestedQueries).containsExactly("Nod")

            // Continue typing while "Nod" is still in-flight -> cancels "Nod" and issues only final query
            vm.onQueryChange("Nod k")
            advanceTimeBy(60L)
            vm.onQueryChange("Nod kr")
            advanceTimeBy(60L)
            vm.onQueryChange("Nod kra")
            advanceTimeBy(60L)
            vm.onQueryChange("Nod krai")
            advanceTimeBy(350L)
            testDispatcher.scheduler.runCurrent()

            assertThat(firstCancelled.get()).isTrue()
            assertThat(requestedQueries).containsExactly("Nod", "Nod krai").inOrder()
            val finalState = vm.searchResults.value as SearchUiState.Success
            assertThat(finalState.tracks.map { it.title }).containsExactly("Nod krai")
        }

    @Test
    fun `network handoff recovers stalled online search and ignores completed search`() =
        runTest {
            val monitor = mock<NetworkMonitor>()
            val connections = MutableStateFlow(0L)
            whenever(monitor.connections).thenReturn(connections)

            val calls = AtomicInteger(0)
            val gate = CompletableDeferred<Unit>()
            val local = fakeProvider("local") { ProviderResult.Success(emptyList()) }
            val online =
                fakeProvider("youtube_music") {
                    if (calls.incrementAndGet() == 1) {
                        gate.await()
                    }
                    ProviderResult.Success(listOf(track("yt:ok", "Recovered", "Artist", "youtube_music")))
                }
            val vm = SearchViewModel(registry(online, local), appPreferences, playbackRepository, network = monitor)

            vm.onQueryChange("Recovered")
            advanceTimeBy(350L)
            testDispatcher.scheduler.runCurrent()
            assertThat(vm.searchResults.value).isEqualTo(SearchUiState.Loading)

            // Validated network replacement cancels stalled request #1 and completes on #2
            connections.value++
            testDispatcher.scheduler.runCurrent()
            val state = vm.searchResults.value as SearchUiState.Success
            assertThat(state.tracks.map { it.title }).containsExactly("Recovered")
            assertThat(calls.get()).isEqualTo(2)

            // Next handoff does NOT re-fetch completed results
            connections.value++
            testDispatcher.scheduler.runCurrent()
            assertThat(calls.get()).isEqualTo(2)
        }

    private fun fakeProvider(
        id: String,
        onSearch: suspend (String) -> ProviderResult<List<Track>>,
    ): MusicProvider =
        object : MusicProvider {
            override val providerId = id
            override val displayName = id

            override suspend fun search(
                query: String,
                limit: Int,
            ): ProviderResult<List<Track>> = onSearch(query)

            override suspend fun trending(limit: Int) = ProviderResult.Success(emptyList<Track>())

            override suspend fun getTrack(trackId: String) = ProviderResult.Error("unused")

            override suspend fun stream(trackId: String) = ProviderResult.Error("unused")

            override suspend fun playlists() = ProviderResult.Success(emptyList<Playlist>())

            override suspend fun queue() = ProviderResult.Success(emptyList<Track>())
        }

    private fun registry(vararg providers: MusicProvider): ProviderRegistry =
        object : ProviderRegistry {
            override val providers = providers.toList()

            override fun getProvider(id: String) = this.providers.firstOrNull { it.providerId == id }

            override fun defaultProvider() = this.providers.first()
        }

    private fun track(
        id: String,
        title: String,
        artist: String,
        providerId: String,
    ) = Track(
        id = id,
        title = title,
        artist = artist,
        album = "Album",
        durationMs = 200_000L,
        artworkUrl = null,
        streamUrl = null,
        providerId = providerId,
    )
}
