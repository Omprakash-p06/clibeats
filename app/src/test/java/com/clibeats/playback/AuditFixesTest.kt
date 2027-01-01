@file:Suppress("ForbiddenImport")

package com.clibeats.playback

import com.clibeats.data.provider.dto.InnerTubeContext
import com.clibeats.data.provider.dto.InnerTubeUser
import com.clibeats.data.provider.dto.PlaylistEdit
import com.clibeats.data.provider.dto.PlaylistRemoveEdit
import com.clibeats.data.repository.HistoryRepositoryImpl
import com.clibeats.domain.model.Track
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class AuditFixesTest {
    private fun track(id: String) =
        Track(
            id = id,
            title = "Title $id",
            artist = "Artist",
            album = "Album",
            durationMs = 180_000L,
            artworkUrl = null,
            streamUrl = null,
            providerId = "youtube_music",
        )

    @Test
    fun `addToQueue with beforeRadio false stays strictly after radio tracks even when shuffle is on`() {
        val controller = QueueController()
        controller.replaceQueue(listOf(track("playing"), track("q1")), startIndex = 0, source = "Test")
        controller.toggleShuffle(0)
        assertThat(controller.shuffleEnabled).isTrue()

        controller.addAutoplayTracks(listOf(track("radio1"), track("radio2"), track("radio3")))

        repeat(20) { i ->
            val added = track("user_$i")
            val insertedAt = controller.addToQueue(currentIndex = 0, track = added, beforeRadio = false)
            assertThat(insertedAt).isNotNull()
            val snapshot = controller.snapshot()
            val lastRadioIndex = snapshot.indexOfLast { it.id in controller.radioTrackIds.value }
            assertThat(insertedAt!!).isGreaterThan(lastRadioIndex)
        }
    }

    @Test
    fun `addToQueue and playNext reject consecutive duplicate songs but allow non-consecutive re-adds`() {
        val controller = QueueController()
        controller.replaceQueue(listOf(track("playing")), startIndex = 0, source = "Test")

        // Consecutive addToQueue of same song blocked; different song in between allows re-adding.
        assertThat(controller.addToQueue(0, track("A"))).isEqualTo(1)
        assertThat(controller.addToQueue(0, track("A"))).isNull()
        assertThat(controller.addToQueue(0, track("B"))).isEqualTo(2)
        assertThat(controller.addToQueue(0, track("A"))).isEqualTo(3)
        assertThat(controller.snapshot().map { it.id }).containsExactly("playing", "A", "B", "A").inOrder()

        // Consecutive playNext of same song blocked; different song in between allows re-adding.
        assertThat(controller.playNext(0, track("X"))).isEqualTo(1)
        assertThat(controller.playNext(0, track("X"))).isNull()
        assertThat(controller.playNext(0, track("Y"))).isEqualTo(1)
        assertThat(controller.playNext(0, track("X"))).isEqualTo(1)
        assertThat(controller.snapshot().take(4).map { it.id }).containsExactly("playing", "X", "Y", "X").inOrder()
    }

    @Test
    fun `PlaylistEdit and PlaylistRemoveEdit preserve Brand Account session context`() {
        val ctx =
            InnerTubeContext.default(visitorData = "vis123", clientVersion = "1.20260101.01.00")
                .copy(user = InnerTubeUser(onBehalfOfUser = "brand-page-42"))
        val edit = PlaylistEdit.create("VLPLabc123", listOf(track("youtube_music:dQw4w9WgXcQ")), context = ctx)

        assertThat(edit.playlistId).isEqualTo("PLabc123")
        assertThat(edit.context.client.visitorData).isEqualTo("vis123")
        assertThat(edit.context.user?.onBehalfOfUser).isEqualTo("brand-page-42")

        val remove =
            PlaylistRemoveEdit.create(
                browseId = "VLPLabc123",
                track = track("youtube_music:dQw4w9WgXcQ"),
                setVideoId = "SETVID999",
                context = ctx,
            )
        assertThat(remove.playlistId).isEqualTo("PLabc123")
        assertThat(remove.actions).containsExactly(
            PlaylistRemoveEdit.Removal("ACTION_REMOVE_VIDEO", "dQw4w9WgXcQ", "SETVID999"),
        )
        assertThat(remove.context.user?.onBehalfOfUser).isEqualTo("brand-page-42")
    }

    @Test
    fun `history retention cap covers a full year of Year Recap plays`() {
        assertThat(HistoryRepositoryImpl.MAX_HISTORY_ROWS).isAtLeast(20_000)
    }
}
