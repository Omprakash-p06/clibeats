@file:Suppress("MagicNumber")

package com.clibeats.util

import com.clibeats.domain.model.Track
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class TrackLinksTest {
    @Test
    fun `resolves accurate YouTube Music share links and handles local tracks cleanly`() {
        val prefixedYt =
            Track(
                id = "youtube_music:fHI8X4OXluQ",
                title = "Blinding Lights",
                artist = "The Weeknd",
                album = "After Hours",
                durationMs = 200_000L,
                artworkUrl = null,
                streamUrl = null,
                providerId = "youtube_music",
            )
        assertThat(TrackLinks.youtubeMusicUrl(prefixedYt))
            .isEqualTo("https://music.youtube.com/watch?v=fHI8X4OXluQ")
        assertThat(TrackLinks.shareText(prefixedYt))
            .isEqualTo("https://music.youtube.com/watch?v=fHI8X4OXluQ")
        assertThat(TrackLinks.shareSubject(prefixedYt)).isEqualTo("Blinding Lights — The Weeknd")

        val bareYt = prefixedYt.copy(id = "dQw4w9WgXcQ")
        assertThat(TrackLinks.youtubeMusicUrl(bareYt))
            .isEqualTo("https://music.youtube.com/watch?v=dQw4w9WgXcQ")

        val local =
            Track(
                id = "local:99",
                title = "Iron Man 3",
                artist = "Brian Tyler",
                album = "Iron Man 3",
                durationMs = 144_000L,
                artworkUrl = null,
                streamUrl = "content://media/99",
                providerId = "local",
            )
        assertThat(TrackLinks.youtubeMusicUrl(local)).isNull()
        assertThat(TrackLinks.shareText(local)).isEqualTo("Iron Man 3 — Brian Tyler")

        val malformed = prefixedYt.copy(id = "youtube_music:bad id/with spaces")
        assertThat(TrackLinks.youtubeMusicUrl(malformed)).isNull()
        assertThat(TrackLinks.shareText(malformed)).isEqualTo("Blinding Lights — The Weeknd")
    }
}
