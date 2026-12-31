@file:Suppress("ForbiddenImport")

package com.clibeats.data.repository

import com.clibeats.data.local.dao.PlaylistDao
import com.clibeats.data.local.dao.SongDao
import com.clibeats.data.local.entity.PlaylistEntity
import com.clibeats.data.local.entity.SongEntity
import com.clibeats.domain.model.Track
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

class PlaylistRepositoryImplTest {
    private lateinit var playlistDao: PlaylistDao
    private lateinit var songDao: SongDao
    private lateinit var repository: PlaylistRepositoryImpl

    @Before
    fun setUp() {
        playlistDao = mock()
        songDao = mock()
        repository = PlaylistRepositoryImpl(playlistDao, mock(), songDao)
    }

    @Test
    fun `getAllPlaylistsAsFlow maps entities to domain models`() =
        runTest {
            val entity =
                PlaylistEntity(
                    id = "p1",
                    name = "Favorites",
                    description = "My favorite tracks",
                    artworkUrl = null,
                    trackCount = 2,
                    isOwned = true,
                    providerId = "local",
                    createdAt = System.currentTimeMillis(),
                    updatedAt = System.currentTimeMillis(),
                )
            whenever(playlistDao.getAllAsFlow()).thenReturn(flowOf(listOf(entity)))

            val playlists = repository.getAllPlaylistsAsFlow().first()
            assertThat(playlists).hasSize(1)
            assertThat(playlists[0].name).isEqualTo("Favorites")
            assertThat(playlists[0].trackCount).isEqualTo(2)
        }

    @Test
    fun `reorderPlaylistSongs delegates to playlistDao`() =
        runTest {
            repository.reorderPlaylistSongs("p1", listOf("s2", "s1"))
            verify(playlistDao).reorderPlaylistSongs("p1", listOf("s2", "s1"))
        }

    @Test
    fun `addTrackToPlaylist rejects prefixed vs bare YouTube id duplicate`() =
        runTest {
            whenever(playlistDao.getSongsForPlaylist("dd")).thenReturn(
                listOf(songEntity(id = "youtube_music:J7p4bzqLvCw", title = "Blinding Lights", artist = "The Weeknd")),
            )

            val added =
                repository.addTrackToPlaylist(
                    "dd",
                    track(id = "J7p4bzqLvCw", title = "Blinding Lights", artist = "The Weeknd"),
                )

            assertThat(added).isFalse()
            verify(playlistDao, never()).appendSong(any(), any())
            verify(songDao, never()).upsertAll(any())
        }

    @Test
    fun `addTrackToPlaylist rejects different YouTube release id for same title and artist`() =
        runTest {
            whenever(playlistDao.getSongsForPlaylist("dd")).thenReturn(
                listOf(songEntity(id = "fHI8X4OXluQ", title = "Blinding Lights", artist = "The Weeknd")),
            )

            val added =
                repository.addTrackToPlaylist(
                    "dd",
                    track(id = "J7p4bzqLvCw", title = "Blinding Lights", artist = "The Weeknd"),
                )

            assertThat(added).isFalse()
            verify(playlistDao, never()).appendSong(any(), any())
            verify(songDao, never()).upsertAll(any())
        }

    @Test
    fun `addTrackToPlaylist rejects official audio or video upload duplicate and Topic artist suffix`() =
        runTest {
            whenever(playlistDao.getSongsForPlaylist("dd")).thenReturn(
                listOf(songEntity(id = "fHI8X4OXluQ", title = "Blinding Lights", artist = "The Weeknd")),
            )

            val added =
                repository.addTrackToPlaylist(
                    "dd",
                    track(
                        id = "4NRXx6U8ABQ",
                        title = "Blinding Lights (Official Music Video)",
                        artist = "The Weeknd - Topic",
                    ),
                )

            assertThat(added).isFalse()
            verify(playlistDao, never()).appendSong(any(), any())
        }

    @Test
    fun `addTrackToPlaylist allows remix or cover version of same base song`() =
        runTest {
            whenever(playlistDao.getSongsForPlaylist("dd")).thenReturn(
                listOf(songEntity(id = "fHI8X4OXluQ", title = "Blinding Lights", artist = "The Weeknd")),
            )
            whenever(playlistDao.appendSong("dd", "remix1")).thenReturn(true)
            whenever(playlistDao.appendSong("dd", "cover1")).thenReturn(true)

            val remixAdded =
                repository.addTrackToPlaylist(
                    "dd",
                    track(id = "remix1", title = "Blinding Lights (Slowed)", artist = "The Weeknd"),
                )
            val coverAdded =
                repository.addTrackToPlaylist(
                    "dd",
                    track(id = "cover1", title = "Blinding Lights", artist = "Pentatonix"),
                )

            assertThat(remixAdded).isTrue()
            assertThat(coverAdded).isTrue()
            verify(playlistDao).appendSong("dd", "remix1")
            verify(playlistDao).appendSong("dd", "cover1")
        }

    @Test
    fun `addTrackToPlaylist does not collide distinct untagged tracks with Unknown Artist`() =
        runTest {
            whenever(playlistDao.getSongsForPlaylist("dd")).thenReturn(
                listOf(
                    songEntity(
                        id = "local:1",
                        title = "Track 01",
                        artist = "Unknown Artist",
                        providerId = "local",
                    ),
                ),
            )
            whenever(playlistDao.appendSong("dd", "local:2")).thenReturn(true)

            val added =
                repository.addTrackToPlaylist(
                    "dd",
                    track(id = "local:2", title = "Track 01", artist = "Unknown Artist", providerId = "local"),
                )

            assertThat(added).isTrue()
            verify(playlistDao).appendSong("dd", "local:2")
        }

    private fun songEntity(
        id: String,
        title: String,
        artist: String,
        providerId: String = "youtube_music",
    ) = SongEntity(
        id = id,
        title = title,
        artist = artist,
        album = "",
        durationMs = 200_000L,
        artworkUrl = null,
        streamUrl = null,
        providerId = providerId,
    )

    private fun track(
        id: String,
        title: String,
        artist: String,
        providerId: String = "youtube_music",
    ) = Track(
        id = id,
        title = title,
        artist = artist,
        album = "",
        durationMs = 200_000L,
        artworkUrl = null,
        streamUrl = null,
        providerId = providerId,
    )
}
