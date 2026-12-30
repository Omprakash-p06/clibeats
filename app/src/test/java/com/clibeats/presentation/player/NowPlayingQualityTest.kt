@file:Suppress("MagicNumber")

package com.clibeats.presentation.player

import com.clibeats.domain.model.PlaybackState
import com.clibeats.domain.model.RepeatMode
import com.clibeats.domain.model.Track
import com.clibeats.playback.OutputDetails
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class NowPlayingQualityTest {
    private fun stateFor(
        track: Track,
        codec: String?,
        bitrateKbps: Int?,
        sampleRateHz: Int?,
        bitDepth: Int? = null,
    ) = PlaybackState(
        currentTrack = track,
        isPlaying = true,
        positionMs = 0L,
        bufferedPositionMs = 0L,
        repeatMode = RepeatMode.OFF,
        shuffleEnabled = false,
        codec = codec,
        bitrateKbps = bitrateKbps,
        sampleRateHz = sampleRateHz,
        bitDepth = bitDepth,
    )

    @Test
    fun `online lossy file info shows codec without bitrate and hides 32-bit float app output`() {
        val state =
            stateFor(
                track =
                    Track(
                        id = "yt1",
                        title = "Blinding Lights",
                        artist = "The Weeknd",
                        album = "After Hours",
                        durationMs = 200_000L,
                        artworkUrl = null,
                        streamUrl = null,
                        providerId = "youtube_music",
                    ),
                codec = "AAC",
                bitrateKbps = 129,
                sampleRateHz = 44_100,
            )

        assertThat(qualityPill(state)).isEqualTo("AAC · 129K")
        val rows = fileInfoRows(state, OutputDetails(app = "32-bit float · 48000 Hz")).toMap()
        assertThat(rows["Format"]).isEqualTo("AAC")
        assertThat(rows["Bitrate"]).isEqualTo("129 kbps")
        assertThat(rows).doesNotContainKey("App output")
        assertThat(rows).doesNotContainKey("Device output")
    }

    @Test
    fun `local lossless file info keeps lossless format and app output details`() {
        val state =
            stateFor(
                track =
                    Track(
                        id = "local:primary:Music/track.flac",
                        title = "Track",
                        artist = "Artist",
                        album = "Album",
                        durationMs = 180_000L,
                        artworkUrl = null,
                        streamUrl = null,
                        providerId = "local",
                    ),
                codec = "FLAC",
                bitrateKbps = 1024,
                sampleRateHz = 96_000,
                bitDepth = 24,
            )

        val rows = fileInfoRows(state, OutputDetails(app = "32-bit float · 96000 Hz")).toMap()
        assertThat(rows["Format"]).isEqualTo("HI-RES LOSSLESS · FLAC")
        assertThat(rows["App output"]).isEqualTo("32-bit float · 96000 Hz")
    }
}
