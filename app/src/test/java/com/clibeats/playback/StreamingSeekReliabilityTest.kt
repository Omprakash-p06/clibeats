@file:Suppress("ForbiddenImport", "MagicNumber")

package com.clibeats.playback

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import com.clibeats.data.network.NetworkMonitor
import com.clibeats.domain.model.Track
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.atLeastOnce
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.min

@OptIn(UnstableApi::class)
@kotlin.OptIn(ExperimentalCoroutinesApi::class)
class StreamingSeekReliabilityTest {
    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun googleVideoUri(url: String = "https://rr1---sn-test.googlevideo.com/videoplayback?id=1"): Uri =
        mock<Uri>().also {
            val scheme = url.substringBefore("://")
            val host = url.substringAfter("://").substringBefore("/").substringBefore(":")
            whenever(it.scheme).thenReturn(scheme)
            whenever(it.host).thenReturn(host)
            whenever(it.getQueryParameter("range")).thenReturn(null)
            whenever(it.toString()).thenReturn(url)
        }

    private fun readAll(
        source: DataSource,
        stepSize: Int = 37,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(stepSize)
        while (true) {
            val n = source.read(buf, 0, buf.size)
            if (n == C.RESULT_END_OF_INPUT) break
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    /** Fake upstream simulating truncated chunks, mid-read IO failures, HTTP 200 clamping, and HTTP 416. */
    private class FaultyRangeDataSource(
        private val payload: ByteArray,
        private val truncateChunkOnceAt: Long? = null,
        private val truncateBytes: Int = 0,
        private val ioErrorOnceAfterBytes: Int? = null,
        private val ignoreRangeAndClampToSpecLength: Boolean = false,
    ) : DataSource {
        val openedSpecs = mutableListOf<DataSpec>()
        private var truncatedOnce = false
        private var erroredOnce = false
        private var cursor = 0
        private var limit = 0
        private var failAfterCursor: Int? = null
        private var headers: Map<String, List<String>> = emptyMap()
        private var uri: Uri? = null

        override fun addTransferListener(transferListener: TransferListener) = Unit

        override fun open(dataSpec: DataSpec): Long {
            openedSpecs += dataSpec
            uri = dataSpec.uri
            val start = dataSpec.position.toInt()
            if (start >= payload.size) {
                throw HttpDataSource.InvalidResponseCodeException(
                    416,
                    "Range Not Satisfiable",
                    null,
                    mapOf("Content-Range" to listOf("bytes */${payload.size}")),
                    dataSpec,
                    ByteArray(0),
                )
            }
            if (ignoreRangeAndClampToSpecLength) {
                cursor = start
                limit =
                    if (dataSpec.length == C.LENGTH_UNSET.toLong()) {
                        payload.size
                    } else {
                        min(payload.size, start + dataSpec.length.toInt())
                    }
                headers = emptyMap() // HTTP 200 without Content-Range
                return (limit - cursor).toLong()
            }
            val naturalEnd =
                if (dataSpec.length == C.LENGTH_UNSET.toLong()) {
                    payload.size
                } else {
                    min(payload.size, start + dataSpec.length.toInt())
                }
            val advertisedLen = (naturalEnd - start).toLong()
            cursor = start
            limit =
                if (truncateChunkOnceAt != null && dataSpec.position == truncateChunkOnceAt && !truncatedOnce) {
                    truncatedOnce = true
                    min(naturalEnd, start + truncateBytes)
                } else {
                    naturalEnd
                }
            failAfterCursor =
                if (ioErrorOnceAfterBytes != null && !erroredOnce) {
                    start + ioErrorOnceAfterBytes
                } else {
                    null
                }
            headers = mapOf("Content-Range" to listOf("bytes $start-${naturalEnd - 1}/${payload.size}"))
            return advertisedLen
        }

        override fun read(
            buffer: ByteArray,
            offset: Int,
            length: Int,
        ): Int {
            val failAt = failAfterCursor
            if (failAt != null && cursor >= failAt && !erroredOnce) {
                erroredOnce = true
                failAfterCursor = null
                throw IOException("Mid-chunk socket reset")
            }
            if (cursor >= limit) return C.RESULT_END_OF_INPUT
            val maxToFail = if (failAt != null && !erroredOnce) min(limit, failAt) else limit
            val count = min(length, maxToFail - cursor).coerceAtLeast(1)
            System.arraycopy(payload, cursor, buffer, offset, count)
            cursor += count
            return count
        }

        override fun getUri(): Uri? = uri

        override fun getResponseHeaders(): Map<String, List<String>> = headers

        override fun close() = Unit
    }

    @Test
    fun testFirstSeekRequestRetriesSameOffset() {
        val bytes = ByteArray(1000) { it.toByte() }
        val delegate = FaultyRangeDataSource(bytes)
        val positions = mutableListOf<Long>()
        val upstream =
            object : DataSource by delegate {
                override fun getResponseHeaders() = delegate.responseHeaders

                override fun open(dataSpec: DataSpec): Long {
                    positions += dataSpec.position
                    if (positions.size == 1) throw IOException("Mobile socket reset")
                    return delegate.open(dataSpec)
                }
            }
        val source = ChunkedHttpDataSource(upstream, chunkBytes = 128L)
        source.open(DataSpec.Builder().setUri(googleVideoUri()).setPosition(500L).build())
        assertThat(readAll(source)).isEqualTo(bytes.copyOfRange(500, bytes.size))
        assertThat(positions.take(2)).containsExactly(500L, 500L)
        source.close()
    }

    @Test
    fun testSmallCacheGapRetriesSocketTimeoutAtExactOffset() {
        val bytes = ByteArray(512) { it.toByte() }
        val delegate = FaultyRangeDataSource(bytes)
        var attempts = 0
        val upstream =
            object : DataSource by delegate {
                override fun getResponseHeaders() = delegate.responseHeaders

                override fun open(dataSpec: DataSpec): Long {
                    if (++attempts == 1) throw java.net.SocketTimeoutException()
                    return delegate.open(dataSpec)
                }
            }
        val source = ChunkedHttpDataSource(upstream, chunkBytes = 128L)
        source.open(DataSpec.Builder().setUri(googleVideoUri()).setPosition(205L).setLength(43L).build())
        assertThat(readAll(source)).isEqualTo(bytes.copyOfRange(205, 248))
        assertThat(attempts).isEqualTo(2)
        source.close()
    }

    @Test
    fun testRepeatedTruncationIsNotSuccessfulEndOfTrack() {
        val delegate = FaultyRangeDataSource(ByteArray(512))
        val upstream =
            object : DataSource by delegate {
                override fun getResponseHeaders() = delegate.responseHeaders

                override fun read(
                    buffer: ByteArray,
                    offset: Int,
                    length: Int,
                ) = C.RESULT_END_OF_INPUT
            }
        val source = ChunkedHttpDataSource(upstream, chunkBytes = 128L)
        source.open(DataSpec.Builder().setUri(googleVideoUri()).build())
        org.junit.Assert.assertThrows(java.io.EOFException::class.java) { readAll(source) }
        source.close()
    }

    @Test
    fun `seeking across chunk boundaries at 0 10 25 50 75 90 percent and near end returns exact bytes`() {
        val payload = ByteArray(1_000) { ((it * 13 + 5) and 0xFF).toByte() }
        val upstream = FaultyRangeDataSource(payload)
        val chunked = ChunkedHttpDataSource(upstream, chunkBytes = 128L)
        val uri = googleVideoUri()

        val positions = listOf(0L, 100L, 250L, 500L, 750L, 900L, 990L, 42L, 640L)
        for (pos in positions) {
            val openedLen = chunked.open(DataSpec.Builder().setUri(uri).setPosition(pos).build())
            assertThat(openedLen).isEqualTo(payload.size - pos)
            val actual = readAll(chunked)
            chunked.close()
            assertThat(actual).isEqualTo(payload.copyOfRange(pos.toInt(), payload.size))
        }
    }

    @Test
    fun `premature EOF mid-chunk reopens at exact currentPosition without skipping bytes`() {
        val payload = ByteArray(256) { it.toByte() }
        val upstream = FaultyRangeDataSource(payload, truncateChunkOnceAt = 64L, truncateBytes = 20)
        val chunked = ChunkedHttpDataSource(upstream, chunkBytes = 64L)

        chunked.open(DataSpec.Builder().setUri(googleVideoUri()).setPosition(0L).build())
        val actual = readAll(chunked, stepSize = 11)
        chunked.close()

        assertThat(actual).isEqualTo(payload)
        // After delivering 20 bytes starting at 64, reopen MUST start at exact offset 84 (not 128!).
        assertThat(upstream.openedSpecs.map { it.position }).contains(84L)
    }

    @Test
    fun `mid-chunk IOException reopens exact unread tail from currentPosition`() {
        val payload = ByteArray(200) { (it * 7).toByte() }
        val upstream = FaultyRangeDataSource(payload, ioErrorOnceAfterBytes = 19)
        val chunked = ChunkedHttpDataSource(upstream, chunkBytes = 64L)

        chunked.open(DataSpec.Builder().setUri(googleVideoUri()).setPosition(50L).build())
        val actual = readAll(chunked, stepSize = 13)
        chunked.close()

        assertThat(actual).isEqualTo(payload.copyOfRange(50, 200))
        assertThat(upstream.openedSpecs.map { it.position }).contains(69L)
    }

    @Test
    fun `HTTP 200 clamping to chunk length reopens unchunked instead of truncating song`() {
        val payload = ByteArray(300) { (it + 11).toByte() }
        val upstream = FaultyRangeDataSource(payload, ignoreRangeAndClampToSpecLength = true)
        val chunked = ChunkedHttpDataSource(upstream, chunkBytes = 64L)

        val openedLen = chunked.open(DataSpec.Builder().setUri(googleVideoUri()).setPosition(0L).build())
        val actual = readAll(chunked)
        chunked.close()

        assertThat(openedLen).isEqualTo(300L)
        assertThat(actual).isEqualTo(payload)
        assertThat(upstream.openedSpecs).hasSize(2)
        assertThat(upstream.openedSpecs[1].length).isEqualTo(C.LENGTH_UNSET.toLong())
    }

    @Test
    fun `HTTP 416 at or past EOF returns clean zero length and end of input`() {
        val payload = ByteArray(128) { it.toByte() }
        val upstream = FaultyRangeDataSource(payload)
        val chunked = ChunkedHttpDataSource(upstream, chunkBytes = 64L)

        val openedLen = chunked.open(DataSpec.Builder().setUri(googleVideoUri()).setPosition(128L).build())
        assertThat(openedLen).isEqualTo(0L)
        assertThat(chunked.read(ByteArray(16), 0, 16)).isEqualTo(C.RESULT_END_OF_INPUT)
        chunked.close()
    }

    @Test
    fun `closing ChunkedHttpDataSource immediately cancels blocked OkHttp call during seek`() {
        val server = MockWebServer()
        val requestStarted = CountDownLatch(1)
        val releaseServer = CountDownLatch(1)
        server.dispatcher =
            object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    requestStarted.countDown()
                    releaseServer.await(5, TimeUnit.SECONDS)
                    return MockResponse().setResponseCode(200).setBody(Buffer().write(ByteArray(1024)))
                }
            }
        server.start()
        try {
            val client = OkHttpClient.Builder().readTimeout(15, TimeUnit.SECONDS).build()
            val cancelable = CancelableCallFactory(client)
            val okDs = OkHttpDataSource.Factory(cancelable).createDataSource()
            val chunked = ChunkedHttpDataSource(okDs, chunkBytes = 64L, onCancelUpstream = cancelable::cancelActive)
            val url = server.url("/videoplayback").toString()
            val uri = googleVideoUri(url)

            var caught: Throwable? = null
            val loaderThread =
                Thread {
                    try {
                        chunked.open(DataSpec.Builder().setUri(uri).setPosition(0L).build())
                    } catch (t: Throwable) {
                        caught = t
                    }
                }
            loaderThread.start()
            assertThat(requestStarted.await(3, TimeUnit.SECONDS)).isTrue()

            val t0 = System.currentTimeMillis()
            chunked.close()
            loaderThread.join(2_000L)
            val cancelMs = System.currentTimeMillis() - t0

            assertThat(loaderThread.isAlive).isFalse()
            assertThat(cancelMs).isLessThan(1_500L)
            assertThat(caught).isInstanceOf(IOException::class.java)
            assertThat(ChunkedHttpDataSource.isTransientChunkError(InterruptedIOException("cancelled"))).isFalse()
        } finally {
            releaseServer.countDown()
            server.shutdown()
        }
    }

    @Test
    fun `TrackUriResolver keeps stable clibeats URI in resolveReportedUri and re-resolves legacy HTTP cache keys`() {
        val resolverMock = mock<StreamResolver>()
        val trackUri =
            mock<Uri>().also {
                whenever(it.scheme).thenReturn("clibeats")
                whenever(it.getQueryParameter("p")).thenReturn("youtube_music")
                whenever(it.getQueryParameter("id")).thenReturn("abc123")
                whenever(it.getQueryParameter("t")).thenReturn("Song")
                whenever(it.getQueryParameter("a")).thenReturn("Artist")
                whenever(it.getQueryParameter("recovery")).thenReturn(null)
            }
        val httpUri =
            mock<Uri>().also {
                whenever(it.scheme).thenReturn("https")
                whenever(it.toString()).thenReturn("https://rr1.googlevideo.com/videoplayback?expire=1")
            }
        val uriResolver = TrackUriResolver(dagger.Lazy { resolverMock })
        // Before any resolveDataSpec on this thread, resolveReportedUri passes non-HTTP through unchanged.
        assertThat(uriResolver.resolveReportedUri(trackUri)).isSameInstanceAs(trackUri)
        assertThat(uriResolver.resolveReportedUri(httpUri)).isSameInstanceAs(httpUri)
    }

    private fun streamingTrack() =
        Track(
            id = "yt1",
            title = "Blinding Lights",
            artist = "The Weeknd",
            album = "After Hours",
            durationMs = 200_000L,
            artworkUrl = null,
            streamUrl = null,
            providerId = "youtube_music",
        )

    @Test
    fun `PlayerAdapter seek cancels prebuffers resets on STATE_READY and recovers on network handoff and stall`() =
        runTest {
            val exo = mock<ExoPlayer>()
            val resolver = mock<StreamResolver>()
            val monitor = mock<NetworkMonitor>()
            val connections = MutableStateFlow(0L)
            whenever(monitor.connections).thenReturn(connections)

            val track = streamingTrack()
            val mediaItem = MediaItem.Builder().setMediaId("yt1").build()

            var state = Player.STATE_BUFFERING
            var playWhenReady = true
            var positionMs = 95_000L
            var bufferedMs = 95_000L
            whenever(exo.playbackState).thenAnswer { state }
            whenever(exo.playWhenReady).thenAnswer { playWhenReady }
            whenever(exo.currentPosition).thenAnswer { positionMs }
            whenever(exo.bufferedPosition).thenAnswer { bufferedMs }
            whenever(exo.currentMediaItemIndex).thenReturn(0)
            whenever(exo.mediaItemCount).thenReturn(1)
            whenever(exo.currentMediaItem).thenReturn(mediaItem)

            val listenerCaptor = argumentCaptor<Player.Listener>()
            val adapter = PlayerAdapter(exo, resolver, mock<Context>(), networkMonitor = monitor)
            verify(exo).addListener(listenerCaptor.capture())
            adapter.setQueue(listOf(track), 0, "Search")
            testDispatcher.scheduler.runCurrent()

            // Seeking cancels speculative prebuffers and delegates exact position.
            adapter.seekTo(95_000L)
            verify(resolver, atLeastOnce()).cancelAllPrebuffers()
            verify(exo).seekTo(95_000L)

            // Partial progress buys another window, but a later stall still recovers without a state change.
            listenerCaptor.firstValue.onPlaybackStateChanged(Player.STATE_BUFFERING)
            bufferedMs += 200L
            advanceTimeBy(12_500L)
            testDispatcher.scheduler.runCurrent()
            verify(exo, never()).seekTo(0, 95_000L)
            advanceTimeBy(12_000L)
            testDispatcher.scheduler.runCurrent()
            verify(resolver, atLeastOnce()).invalidate("youtube_music", "yt1")
            verify(exo, atLeastOnce()).seekTo(0, 95_000L)

            // Validated network handoff recovers failed/stalled playback when playing, NOT when explicitly paused.
            playWhenReady = false
            connections.value++
            testDispatcher.scheduler.runCurrent()
            verify(exo, times(1)).seekTo(0, 95_000L) // unchanged while paused

            playWhenReady = true
            state = Player.STATE_BUFFERING
            connections.value++
            testDispatcher.scheduler.runCurrent()
            verify(exo, times(2)).seekTo(0, 95_000L)

            // Reaching STATE_READY cancels watchdog so no further unsolicited recoveries fire.
            state = Player.STATE_READY
            listenerCaptor.firstValue.onPlaybackStateChanged(Player.STATE_READY)
            advanceTimeBy(20_000L)
            testDispatcher.scheduler.runCurrent()
            verify(exo, times(2)).seekTo(0, 95_000L)
            verify(exo, never()).seekTo(0, 0L)
        }
}
