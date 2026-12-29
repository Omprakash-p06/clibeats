@file:Suppress("ForbiddenImport", "MaxLineLength")

package com.clibeats.data.provider.youtube

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class YouTubeMediaHeadersTest {
    @Test
    fun `native clients omit Origin and Referer while matching exact client UA`() {
        val visionUrl = "https://rr1---sn-test.googlevideo.com/videoplayback?c=VISIONOS&cver=1.04&itag=251"
        val visionHeaders = YouTubeMediaHeaders.headersFor(visionUrl)
        assertThat(visionHeaders["User-Agent"]).contains("com.google.ios.youtube")
        assertThat(visionHeaders).doesNotContainKey("Origin")
        assertThat(visionHeaders).doesNotContainKey("Referer")

        val legacyVisionUrl = "https://rr1---sn-test.googlevideo.com/videoplayback?c=VISIONOS&cver=0.1&itag=251"
        val legacyHeaders = YouTubeMediaHeaders.headersFor(legacyVisionUrl)
        assertThat(legacyHeaders["User-Agent"]).isEqualTo(YouTubeMediaHeaders.VISIONOS_LEGACY_USER_AGENT)
        assertThat(legacyHeaders).doesNotContainKey("Origin")

        val vrUrl = "https://rr1---sn-test.googlevideo.com/videoplayback?c=ANDROID_VR&cver=1.65.10&itag=251"
        val vrHeaders = YouTubeMediaHeaders.headersFor(vrUrl)
        assertThat(vrHeaders["User-Agent"]).contains("com.google.android.apps.youtube.vr.oculus/1.65.10")
        assertThat(vrHeaders).doesNotContainKey("Origin")
    }

    @Test
    fun `web clients include Origin and Referer headers`() {
        val webRemixUrl = "https://rr1---sn-test.googlevideo.com/videoplayback?c=WEB_REMIX&cver=1.20261213.16.00"
        val headers = YouTubeMediaHeaders.headersFor(webRemixUrl)
        assertThat(headers["Origin"]).isEqualTo("https://music.youtube.com")
        assertThat(headers["Referer"]).isEqualTo("https://music.youtube.com/")

        val tvUrl = "https://rr1---sn-test.googlevideo.com/videoplayback?c=TVHTML5&cver=7.20260707.07.00"
        val tvHeaders = YouTubeMediaHeaders.headersFor(tvUrl)
        assertThat(tvHeaders["Origin"]).isEqualTo("https://www.youtube.com")
        assertThat(tvHeaders["Referer"]).isEqualTo("https://www.youtube.com/")
    }

    @Test
    fun `rangeBytesFor caps ANDROID_VR to 512 KiB and standard clients to 1 MiB`() {
        val vrUrl = "https://rr1---sn-test.googlevideo.com/videoplayback?c=ANDROID_VR&cver=1.65.10"
        val visionUrl = "https://rr1---sn-test.googlevideo.com/videoplayback?c=VISIONOS&cver=1.04"
        val otherUrl = "https://cdn.example.com/audio.mp3"

        assertThat(YouTubeMediaHeaders.rangeBytesFor(vrUrl)).isEqualTo(YouTubeMediaHeaders.NARROW_RANGE_BYTES)
        assertThat(YouTubeMediaHeaders.rangeBytesFor(visionUrl)).isEqualTo(YouTubeMediaHeaders.STANDARD_RANGE_BYTES)
        assertThat(YouTubeMediaHeaders.rangeBytesFor(otherUrl)).isEqualTo(Long.MAX_VALUE)
    }
}
