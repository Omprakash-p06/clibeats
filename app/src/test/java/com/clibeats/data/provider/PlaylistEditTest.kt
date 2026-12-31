@file:Suppress("ForbiddenImport")

package com.clibeats.data.provider

import com.clibeats.data.provider.dto.PlaylistEdit
import com.clibeats.domain.model.Track
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class PlaylistEditTest {
    @Test
    fun normalizesRemoteIdsAndRejectsLocalTracks() {
        val song = Track("youtube_music:abc", "Title", "Band", "", 0, null, null, "youtube_music")
        val edit = PlaylistEdit.create("VLPL42", listOf(song, song))
        assertEquals("PL42", edit.playlistId)
        assertEquals("abc", edit.actions.single().addedVideoId)
        assertThrows(IllegalArgumentException::class.java) {
            PlaylistEdit.create("PL42", listOf(song.copy(providerId = "local")))
        }
    }
}
