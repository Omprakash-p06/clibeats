@file:Suppress("ForbiddenImport", "MagicNumber")

package com.clibeats.data.provider.youtube

import com.google.common.truth.Truth.assertThat
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.After
import org.junit.Before
import org.junit.Test

class StreamProberTest {
    private lateinit var server: MockWebServer
    private lateinit var prober: StreamProber

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        prober = StreamProber(OkHttpClient())
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `probes past 1 MiB auth boundary and returns OK for valid audio bytes`() {
        server.enqueue(
            MockResponse()
                .setResponseCode(206)
                .setHeader("Content-Type", "audio/webm")
                .setBody(Buffer().write(ByteArray(24_000) { 0x2A })),
        )
        val url = server.url("/videoplayback?c=VISIONOS&cver=1.04&itag=251&clen=4000000").toString()

        val verdict = prober.probe(url)
        val recorded = server.takeRequest()

        assertThat(verdict).isEqualTo(StreamProber.Verdict.OK)
        assertThat(recorded.getHeader("Range")).startsWith("bytes=1048576-")
        assertThat(recorded.getHeader("User-Agent")).contains("com.google.ios.youtube")
        assertThat(recorded.getHeader("Origin")).isNull()
    }

    @Test
    fun `returns REFUSED when CDN returns 403 past 1 MiB`() {
        server.enqueue(
            MockResponse()
                .setResponseCode(403)
                .setHeader("Content-Type", "text/plain")
                .setBody("Forbidden"),
        )
        val url = server.url("/videoplayback?c=ANDROID_VR&cver=1.65.10&itag=251&clen=4000000").toString()

        val verdict = prober.probe(url)
        assertThat(verdict).isEqualTo(StreamProber.Verdict.REFUSED)
    }

    @Test
    fun `returns REFUSED when CDN serves non-audio interstitial`() {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "text/html")
                .setBody("<html>Sign in</html>"),
        )
        val url = server.url("/videoplayback?c=WEB_REMIX&clen=4000000").toString()

        val verdict = prober.probe(url)
        assertThat(verdict).isEqualTo(StreamProber.Verdict.REFUSED)
    }
}
