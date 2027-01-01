package com.clibeats.presentation.library

import com.clibeats.domain.model.Track
import com.clibeats.presentation.component.FastScrollIndex
import com.clibeats.presentation.playlist.SongSort
import com.clibeats.presentation.playlist.sortSongs
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class SortDescendingTest {
    private fun track(
        id: String,
        title: String,
        artist: String = "Artist",
        album: String = "Album",
    ) = Track(
        id = id,
        title = title,
        artist = artist,
        album = album,
        durationMs = 180_000L,
        artworkUrl = null,
        streamUrl = null,
        providerId = "local",
    )

    @Test
    fun `tracks sort A to Z and Z to A cleanly`() {
        val tracks = listOf(track("1", "Bravo"), track("2", "Alpha"), track("3", "Zulu"))

        assertThat(sortTracks(tracks, TrackSort.A_TO_Z).map { it.title })
            .containsExactly("Alpha", "Bravo", "Zulu").inOrder()
        assertThat(sortTracks(tracks, TrackSort.Z_TO_A).map { it.title })
            .containsExactly("Zulu", "Bravo", "Alpha").inOrder()
    }

    @Test
    fun `artists albums and folders support Z to A descending order`() {
        val tracks =
            listOf(
                track("local:primary:Downloads/Alpha/1.mp3", "S1", artist = "Adele", album = "Album A"),
                track("local:primary:Downloads/Zulu/2.mp3", "S2", artist = "Zayn", album = "Album Z"),
                track("local:primary:Downloads/Mid/3.mp3", "S3", artist = "Muse", album = "Album M"),
            )

        val artistsDesc = buildArtists(tracks, emptyMap(), GroupSort.Z_TO_A).map { it.name }
        assertThat(artistsDesc).containsExactly("Zayn", "Muse", "Adele").inOrder()

        val albumsDesc = buildAlbums(tracks, emptyMap(), GroupSort.Z_TO_A).map { it.title }
        assertThat(albumsDesc).containsExactly("Album Z", "Album M", "Album A").inOrder()

        val foldersDesc =
            buildFolders(
                localTracks = tracks,
                playCounts = emptyMap(),
                lastPlayed = emptyMap(),
                folderSort = GroupSort.Z_TO_A,
                trackSort = TrackSort.A_TO_Z,
            ).map { it.name }
        assertThat(foldersDesc).containsExactly("Zulu", "Mid", "Alpha").inOrder()
    }

    @Test
    fun `playlist SongSort supports album descending`() {
        val tracks =
            listOf(
                track("1", "T1", album = "Alpha"),
                track("2", "T2", album = "Omega"),
                track("3", "T3", album = "Middle"),
            )
        assertThat(sortSongs(tracks, SongSort.ALBUM_DESC).map { it.album })
            .containsExactly("Omega", "Middle", "Alpha").inOrder()
    }

    @Test
    fun `FastScrollIndex navigates Z to A when descending is true`() {
        val descLabels = listOf("Zulu", "Mike", "Alpha", "123")
        val (topIdx, topLetter) =
            FastScrollIndex.targetForFraction(0f, descLabels, alphabetical = true, descending = true)
        assertThat(topLetter).isEqualTo('Z')
        assertThat(topIdx).isEqualTo(0)

        val (bottomIdx, bottomLetter) =
            FastScrollIndex.targetForFraction(1f, descLabels, alphabetical = true, descending = true)
        assertThat(bottomLetter).isEqualTo('#')
        assertThat(bottomIdx).isEqualTo(3)
    }
}
