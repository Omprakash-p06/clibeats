@file:Suppress("ForbiddenImport", "MagicNumber")

package com.clibeats.integration

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import com.clibeats.data.network.NetworkHandoffCoordinator
import com.clibeats.data.network.NetworkMonitor
import com.clibeats.data.network.StreamQualityPolicy
import com.clibeats.data.network.ValidatedConnection
import com.clibeats.data.preferences.AppPreferences
import com.clibeats.data.provider.YouTubeMusicProvider
import com.clibeats.data.provider.api.InnerTubeApi
import com.clibeats.data.provider.api.InnerTubeHeaderInterceptor
import com.clibeats.data.provider.api.InnerTubeSessionManager
import com.clibeats.data.provider.youtube.ExtractedStreamInfo
import com.clibeats.data.provider.youtube.StreamCacheManager
import com.clibeats.data.provider.youtube.VisionOsStreamResolver
import com.clibeats.domain.model.Playlist
import com.clibeats.domain.model.Track
import com.clibeats.domain.provider.MusicProvider
import com.clibeats.domain.provider.ProviderRegistry
import com.clibeats.domain.provider.ProviderResult
import com.clibeats.domain.repository.PlaybackRepository
import com.clibeats.playback.ChunkedHttpDataSource
import com.clibeats.playback.PlayerAdapter
import com.clibeats.playback.StreamResolver
import com.clibeats.presentation.search.SearchUiState
import com.clibeats.presentation.search.SearchViewModel
import com.google.common.truth.Truth.assertThat
import com.jakewharton.retrofit2.converter.kotlinx.serialization.asConverterFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.atLeastOnce
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicInteger

/**
 * Long-running single-process session tests using the SAME singleton component instances across
 * repeated searches, HTTP 403/429/500 failures, retries, network handoffs (Mobile -> Wi-Fi ->
 * Wi-Fi B -> Offline -> Online), streaming seeks, and playback recoveries without process restart.
 */
@OptIn(UnstableApi::class)
@kotlin.OptIn(ExperimentalCoroutinesApi::class)
class LongRunningSessionTest {
    private val testDispatcher = StandardTestDispatcher()
    private lateinit var searchServer: MockWebServer
    private lateinit var mediaServer: MockWebServer

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        searchServer = MockWebServer().also { it.start() }
        mediaServer = MockWebServer().also { it.start() }
    }

    @After
    fun tearDown() {
        searchServer.shutdown()
        mediaServer.shutdown()
        Dispatchers.resetMain()
    }

    private data class SearchSessionHarness(
        val session: InnerTubeSessionManager,
        val streamCache: StreamCacheManager,
        val visionOs: VisionOsStreamResolver,
        val qualityPolicy: StreamQualityPolicy,
        val validated: ValidatedConnection<String>,
        val handoff: NetworkHandoffCoordinator,
        val localTrack: Track,
        val vm: SearchViewModel,
    )

    private fun createSearchHarness(): SearchSessionHarness {
        val session = InnerTubeSessionManager(searchServer.url("/youtubei/v1/visitor_id").toString())
        val innerTubeClient =
            OkHttpClient.Builder()
                .addInterceptor(InnerTubeHeaderInterceptor(session))
                .build()
        session.attachClient(innerTubeClient)

        val json = Json { ignoreUnknownKeys = true }
        val api =
            retrofit2.Retrofit.Builder()
                .baseUrl(searchServer.url("/youtubei/v1/"))
                .client(innerTubeClient)
                .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
                .build()
                .create(InnerTubeApi::class.java)

        val streamCache = StreamCacheManager()
        val visionOs = mock<VisionOsStreamResolver>()
        val qualityPolicy = mock<StreamQualityPolicy>()
        val validated = ValidatedConnection("mobile")
        val monitor = mock<NetworkMonitor>()
        whenever(monitor.connections).thenReturn(validated.generation)
        whenever(monitor.isOnline).thenReturn(validated.online)

        val handoff =
            NetworkHandoffCoordinator(
                networkMonitor = monitor,
                defaultClient = OkHttpClient(),
                innerTubeClient = innerTubeClient,
                streamingClient = OkHttpClient(),
                resolveClient = OkHttpClient(),
                innerTubeSessionManager = session,
                streamCacheManager = streamCache,
                visionOsStreamResolver = visionOs,
                streamQualityPolicy = qualityPolicy,
            )

        val yt =
            YouTubeMusicProvider(
                api = api,
                poTokenGenerator = mock(),
                streamCacheManager = streamCache,
                newPipeExtractorResolver = mock(),
                sessionManager = session,
            )
        val localTrack = Track("local:nod", "Nod-Krai", "HOYO-MiX", "OST", 200_000L, null, null, "local")
        val local =
            object : MusicProvider {
                override val providerId = "local"
                override val displayName = "Local"

                override suspend fun search(
                    query: String,
                    limit: Int,
                ): ProviderResult<List<Track>> {
                    val found = if (query.lowercase().contains("nod")) listOf(localTrack) else emptyList()
                    return ProviderResult.Success(found)
                }

                override suspend fun trending(limit: Int) = ProviderResult.Success(emptyList<Track>())

                override suspend fun getTrack(trackId: String) = ProviderResult.Error("unused")

                override suspend fun stream(trackId: String) = ProviderResult.Error("unused")

                override suspend fun playlists() = ProviderResult.Success(emptyList<Playlist>())

                override suspend fun queue() = ProviderResult.Success(emptyList<Track>())
            }
        val registry =
            object : ProviderRegistry {
                override val providers = listOf(yt, local)

                override fun getProvider(id: String) = providers.firstOrNull { it.providerId == id }

                override fun defaultProvider() = yt
            }
        val prefs = mock<AppPreferences>()
        whenever(prefs.autoplayEnabled).thenReturn(flowOf(true))
        whenever(prefs.recentSearchTracks).thenReturn(flowOf(emptyList()))
        val vm = SearchViewModel(registry, prefs, mock<PlaybackRepository>(), network = monitor)
        return SearchSessionHarness(session, streamCache, visionOs, qualityPolicy, validated, handoff, localTrack, vm)
    }

    private fun enqueueVisitorResponse(visitorId: String) {
        searchServer.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"responseContext":{"visitorData":"$visitorId"},"contents":{}}"""),
        )
    }

    private fun awaitUiState(
        vm: SearchViewModel,
        timeoutMs: Long = 3_000L,
        predicate: (SearchUiState) -> Boolean,
    ): SearchUiState {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            testDispatcher.scheduler.runCurrent()
            val current = vm.searchResults.value
            if (predicate(current)) return current
            Thread.sleep(15L)
        }
        testDispatcher.scheduler.runCurrent()
        return vm.searchResults.value
    }

    private fun verifyHandoffRecovery(h: SearchSessionHarness) {
        val staleStream =
            ExtractedStreamInfo(
                url = "https://old.googlevideo.com/a",
                host = "old.googlevideo.com",
                itag = 251,
                mimeType = "audio/webm",
                bitrate = 140_000,
                expiresAtMs = Long.MAX_VALUE,
            )
        h.streamCache.put("youtube_music", "vid1", staleStream)
        enqueueVisitorResponse("BOOT_VD_2")
        enqueueVisitorResponse("VD_2")
        h.validated.changed("wifi", true)
        h.validated.changed("mobile", false)
        h.handoff.handleNetworkTransition(h.validated.generation.value)
        val afterHandoff =
            awaitUiState(h.vm) { state ->
                state is SearchUiState.Success && !state.onlineLoading && state.onlineError == null
            } as SearchUiState.Success

        assertThat(h.validated.online.value).isTrue()
        assertThat(h.streamCache.get("youtube_music", "vid1")).isNull()
        verify(h.visionOs, atLeastOnce()).invalidateVisitorData()
        verify(h.qualityPolicy, atLeastOnce()).resetObservedThroughput()
        assertThat(afterHandoff.onlineError).isNull()
        assertThat(h.session.currentVisitorData()).isEqualTo("VD_2")
    }

    @Test
    fun `long-running search survives repeated 403 429 500 errors and network handoffs on same singletons`() =
        runTest {
            val h = createSearchHarness()

            // Phase 1: Initial search succeeds and records visitorData.
            enqueueVisitorResponse("BOOT_VD_1")
            enqueueVisitorResponse("VD_1")
            h.vm.onQueryChange("first query")
            advanceTimeBy(500L)
            val phase1 = awaitUiState(h.vm) { it is SearchUiState.Success && !it.onlineLoading }
            assertThat(phase1).isInstanceOf(SearchUiState.Success::class.java)
            assertThat(h.session.currentVisitorData()).isEqualTo("VD_1")

            // Phase 2: Persistent HTTP 403 (initial 403 + visitor_id + retry 403) while local Nod-Krai stays visible.
            searchServer.enqueue(MockResponse().setResponseCode(403))
            enqueueVisitorResponse("VD_RETRY")
            searchServer.enqueue(MockResponse().setResponseCode(403))
            h.vm.onQueryChange("Nod krai")
            advanceTimeBy(500L)
            val degraded =
                awaitUiState(h.vm) { state ->
                    state is SearchUiState.Success && !state.onlineLoading && state.onlineError != null
                } as SearchUiState.Success
            assertThat(degraded.tracks).containsExactly(h.localTrack)
            assertThat(degraded.onlineError).contains("403")

            // Phase 3: Handoff Mobile -> Wi-Fi (plus stale mobile teardown) clears IP-locked URLs & recovers.
            verifyHandoffRecovery(h)

            // Phase 4: HTTP 429 then HTTP 503 then manual Retry recovers cleanly on same singletons.
            searchServer.enqueue(MockResponse().setResponseCode(429))
            h.vm.onQueryChange("second query")
            advanceTimeBy(500L)
            val after429 = awaitUiState(h.vm) { it is SearchUiState.Error } as SearchUiState.Error
            assertThat(after429.message).contains("429")

            searchServer.enqueue(MockResponse().setResponseCode(503))
            h.vm.retrySearch()
            val after503 =
                awaitUiState(h.vm) { state ->
                    state is SearchUiState.Error && state.message.contains("503")
                } as SearchUiState.Error
            assertThat(after503.message).contains("503")

            enqueueVisitorResponse("VD_3")
            h.vm.retrySearch()
            val afterRetry = awaitUiState(h.vm) { it is SearchUiState.Success && !it.onlineLoading }
            assertThat(afterRetry).isInstanceOf(SearchUiState.Success::class.java)
            assertThat(h.session.currentVisitorData()).isEqualTo("VD_3")
            // Two initial requests, three on 403, two after handoff, then one per query/retry.
            assertThat(searchServer.requestCount).isEqualTo(10)
        }

    private fun buildRangeResponse(
        payload: ByteArray,
        requestNumber: Int,
        rangeHeader: String?,
    ): MockResponse {
        val match = Regex("bytes=(\\d+)-(\\d*)").find(rangeHeader.orEmpty())
        val response =
            if (match == null) {
                MockResponse().setResponseCode(200).setBody(Buffer().write(payload))
            } else {
                val start = match.groupValues[1].toInt()
                val end = match.groupValues[2].toIntOrNull()?.coerceAtMost(payload.lastIndex) ?: payload.lastIndex
                when {
                    start >= payload.size ->
                        MockResponse().setResponseCode(416).setHeader("Content-Range", "bytes */${payload.size}")
                    requestNumber == 3 -> MockResponse().setResponseCode(500)
                    else ->
                        MockResponse()
                            .setResponseCode(206)
                            .setHeader("Content-Range", "bytes $start-$end/${payload.size}")
                            .setBody(Buffer().write(payload.copyOfRange(start, end + 1)))
                }
            }
        return response
    }

    @Test
    fun `long-running streaming session survives repeated seeks and failures on same OkHttpClient and PlayerAdapter`() =
        runTest {
            val payload = ByteArray(1_024) { ((it * 19 + 3) and 0xFF).toByte() }
            val requestCount = AtomicInteger(0)
            mediaServer.dispatcher =
                object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse =
                        buildRangeResponse(payload, requestCount.incrementAndGet(), request.getHeader("Range"))
                }

            val streamingClient = OkHttpClient.Builder().build()
            val factory =
                ChunkedHttpDataSource.CancelableFactory(
                    callFactory = streamingClient,
                    createUpstream = { callFactory -> OkHttpDataSource.Factory(callFactory).createDataSource() },
                    chunkBytes = 128L,
                )
            val dataSource = factory.createDataSource()
            val baseUrl = mediaServer.url("/videoplayback").toString()
            val uri =
                mock<Uri>().also {
                    whenever(it.scheme).thenReturn("http")
                    whenever(it.host).thenReturn("rr1---sn-test.googlevideo.com")
                    whenever(it.getQueryParameter("range")).thenReturn(null)
                    whenever(it.toString()).thenReturn(baseUrl)
                }

            // Perform 6 repeated seeks across the entire file on the SAME DataSource & OkHttpClient!
            for (pos in listOf(0L, 512L, 128L, 768L, 900L, 250L)) {
                val len = dataSource.open(DataSpec.Builder().setUri(uri).setPosition(pos).build())
                assertThat(len).isEqualTo(payload.size - pos)
                val out = ByteArrayOutputStream()
                val buf = ByteArray(64)
                while (true) {
                    val r = dataSource.read(buf, 0, buf.size)
                    if (r == C.RESULT_END_OF_INPUT) break
                    out.write(buf, 0, r)
                }
                dataSource.close()
                assertThat(out.toByteArray()).isEqualTo(payload.copyOfRange(pos.toInt(), payload.size))
            }

            // Confirm PlayerAdapter stays clean across failed track -> new track -> handoff.
            val exo = mock<ExoPlayer>()
            val resolver = mock<StreamResolver>()
            val validated = ValidatedConnection("mobile")
            val monitor = mock<NetworkMonitor>()
            whenever(monitor.connections).thenReturn(validated.generation)
            whenever(exo.playbackState).thenReturn(Player.STATE_READY)
            whenever(exo.playWhenReady).thenReturn(true)
            whenever(exo.currentMediaItemIndex).thenReturn(0)
            whenever(exo.mediaItemCount).thenReturn(1)
            val item = MediaItem.Builder().setMediaId("t2").build()
            whenever(exo.currentMediaItem).thenReturn(item)

            val adapter = PlayerAdapter(exo, resolver, mock<Context>(), networkMonitor = monitor)
            val t1 = Track("t1", "Song 1", "A", "", 180_000L, null, null, "youtube_music")
            val t2 = Track("t2", "Song 2", "B", "", 180_000L, null, null, "youtube_music")
            adapter.setQueue(listOf(t1, t2), 0, "Search")
            adapter.skipToIndex(1)
            adapter.seekTo(45_000L)
            validated.changed("wifi", true)
            testDispatcher.scheduler.runCurrent()

            // Healthy STATE_READY playback is NEVER interrupted by a network handoff.
            verify(exo).seekTo(45_000L)
        }
}
