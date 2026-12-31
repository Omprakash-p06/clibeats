package com.clibeats.presentation.library

import com.clibeats.domain.model.Playlist
import com.clibeats.domain.model.Track
import com.clibeats.presentation.component.FastScrollIndex
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class LibraryFoldersTest {
    private fun localTrack(
        docId: String,
        title: String,
        artist: String = "Artist",
        addedAt: Long = 0L,
    ) = Track(
        id = "local:$docId",
        title = title,
        artist = artist,
        album = "Album",
        durationMs = 180_000L,
        artworkUrl = null,
        streamUrl = "content://doc/$docId",
        providerId = "local",
        addedAt = addedAt,
    )

    private fun localPlaylist(
        docId: String,
        name: String,
        relPath: String,
        count: Int = 3,
    ) = Playlist(
        id = "localpl:$docId",
        name = name,
        description = relPath,
        artworkUrl = null,
        trackCount = count,
        isOwned = false,
        providerId = "local",
    )

    @Test
    fun `extractFolderPath normalizes SAF track and m3u8 playlist ids`() {
        assertThat(extractFolderPath("local:primary:Music/Rock/song.flac", "local:"))
            .isEqualTo("Music/Rock")
        assertThat(extractFolderPath("local:primary:Music/song.mp3", "local:"))
            .isEqualTo("Music")
        assertThat(extractFolderPath("localpl:primary:Music/Rock/chill.m3u8", "localpl:"))
            .isEqualTo("Music/Rock")
        assertThat(extractFolderPath("local:flat_id", "local:"))
            .isEqualTo("Device Music")
    }

    @Test
    fun `buildFolders keeps only music folders and buildLocalFolderPlaylists keeps playlists separate with paths`() {
        val tracks =
            listOf(
                localTrack("primary:Music/Rock/b.mp3", "Beta", addedAt = 100L),
                localTrack("primary:Music/Rock/a.mp3", "Alpha", addedAt = 500L),
                localTrack("primary:Music/Jazz/j.flac", "Jazz Tune", addedAt = 200L),
                localTrack("primary:Music/root.mp3", "Root Song", addedAt = 300L),
            )
        val playlists =
            listOf(
                localPlaylist("primary:Music/Rock/best.m3u8", "Best Rock", "rock/best.m3u8", 2),
                localPlaylist("primary:Music/English.m3u8", "English", "english.m3u8", 116),
                localPlaylist("primary:Music/PlaylistsOnly/mix.m3u8", "Mix", "playlistsonly/mix.m3u8", 5),
            )

        val folders =
            buildFolders(
                localTracks = tracks,
                localPlaylists = playlists,
                playCounts = emptyMap(),
                lastPlayed = emptyMap(),
                folderSort = GroupSort.A_TO_Z,
                trackSort = TrackSort.RECENT,
            )

        // Only music folders with tracks appear (playlist-only folders do not clutter the folder list).
        assertThat(folders.map { it.name }).containsExactly("Music", "Jazz", "Rock").inOrder()
        val rock = folders.first { it.name == "Rock" }
        assertThat(rock.path).isEqualTo("Music/Rock")
        assertThat(rock.parentPath).isEqualTo("Music")
        assertThat(rock.tracks.map { it.title }).containsExactly("Alpha", "Beta").inOrder()
        assertThat(rock.playlists).isEmpty()

        val hubPlaylists = buildLocalFolderPlaylists(playlists)
        assertThat(hubPlaylists.map { it.playlist.name }).containsExactly("Best Rock", "English", "Mix").inOrder()
        assertThat(hubPlaylists.map { it.filePath })
            .containsExactly("Music/Rock/best.m3u8", "Music/English.m3u8", "Music/PlaylistsOnly/mix.m3u8")
            .inOrder()
    }

    @Test
    fun `sortTracks orders by Recent (play time or file date), A-Z, Artist, and Most Played`() {
        val old = localTrack("primary:Music/old.mp3", "Zebra", artist = "Aaron", addedAt = 100L)
        val newestLocal = localTrack("primary:Music/new.mp3", "Mango", artist = "Zack", addedAt = 900L)
        val playedMostRecently = localTrack("primary:Music/played.mp3", "Apple", artist = "Mia", addedAt = 200L)
        val list = listOf(old, newestLocal, playedMostRecently)
        val lastPlayed = mapOf(playedMostRecently.id to 1_500L)
        val playCounts = mapOf(old.id to 10, playedMostRecently.id to 3)

        assertThat(sortTracks(list, TrackSort.RECENT, playCounts, lastPlayed).map { it.title })
            .containsExactly("Apple", "Mango", "Zebra").inOrder()
        assertThat(sortTracks(list, TrackSort.A_TO_Z, playCounts, lastPlayed).map { it.title })
            .containsExactly("Apple", "Mango", "Zebra").inOrder()
        assertThat(sortTracks(list, TrackSort.ARTIST, playCounts, lastPlayed).map { it.artist })
            .containsExactly("Aaron", "Mia", "Zack").inOrder()
        assertThat(sortTracks(list, TrackSort.MOST_PLAYED, playCounts, lastPlayed).map { it.title })
            .containsExactly("Zebra", "Apple", "Mango").inOrder()
    }

    @Test
    fun `FastScrollIndex maps letters accurately in alphabetical and proportional modes`() {
        assertThat(FastScrollIndex.leadingBucket("99 Problems")).isEqualTo('#')
        assertThat(FastScrollIndex.leadingBucket("  beta")).isEqualTo('B')
        assertThat(FastScrollIndex.leadingBucket("!!!")).isEqualTo('#')

        val labels = listOf("123", "Alpha", "Bravo", "Delta", "Zulu")
        assertThat(FastScrollIndex.targetForFraction(0f, labels, alphabetical = true)).isEqualTo(0 to '#')
        assertThat(FastScrollIndex.targetForFraction(1f, labels, alphabetical = true)).isEqualTo(4 to 'Z')

        val (midIdx, midChar) = FastScrollIndex.targetForFraction(0.5f, labels, alphabetical = false)
        assertThat(midIdx).isEqualTo(2)
        assertThat(midChar).isEqualTo('B')
    }
}
