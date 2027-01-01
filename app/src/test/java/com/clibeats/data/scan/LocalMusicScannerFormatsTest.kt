package com.clibeats.data.scan

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class LocalMusicScannerFormatsTest {
    @Test
    fun `major formats are picked up by name even without an audio mime type`() {
        listOf("a.mp3", "a.m4a", "a.flac", "a.ogg", "a.opus", "a.wav", "a.aac", "a.webm", "A.FLAC").forEach { name ->
            assertThat(LocalMusicScanner.isAudio("application/octet-stream", name)).isTrue()
        }
        assertThat(LocalMusicScanner.isAudio("video/webm", "Track [0123456789abcdef].webm")).isTrue()
    }

    @Test
    fun `aiff is skipped because it cannot be played`() {
        assertThat(LocalMusicScanner.isAudio("audio/x-aiff", "song.aiff")).isFalse()
        assertThat(LocalMusicScanner.isAudio("application/octet-stream", "song.aif")).isFalse()
    }

    @Test
    fun `other audio mime types are kept`() {
        assertThat(LocalMusicScanner.isAudio("audio/mpeg", "track")).isTrue()
        assertThat(LocalMusicScanner.isAudio("image/jpeg", "cover.jpg")).isFalse()
    }

    @Test
    fun `lyric sidecars are skipped even when declared as audio`() {
        assertThat(LocalMusicScanner.isAudio("audio/x-lrc", "song.LRC")).isFalse()
    }

    @Test
    fun `ghost zero-byte, dot-prefixed, and hidden-directory MediaStore entries are skipped`() {
        val ghostName = "ho2X6kOlncMY35beCj9A38pK7qbXE7JlNp7zOXSrwgRZALNNcuSMkgkxcljifAjW.flac"
        assertThat(LocalMusicScanner.isValidMediaStoreEntry(ghostName, "audio/flac", 0L, "Music/")).isFalse()
        assertThat(LocalMusicScanner.isValidMediaStoreEntry(".trashed-123-song.flac", "audio/flac", 1024L, "Music/"))
            .isFalse()
        assertThat(LocalMusicScanner.isValidMediaStoreEntry("thumb.mp3", "audio/mpeg", 1024L, "Music/.thumbnails/"))
            .isFalse()
        assertThat(LocalMusicScanner.isValidMediaStoreEntry("song.flac", "audio/flac", 4_200_000L, "Music/English/"))
            .isTrue()
    }
}
