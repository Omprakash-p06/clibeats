package com.clibeats.presentation.library

import com.clibeats.domain.model.Playlist
import com.clibeats.domain.model.Track

sealed interface LibraryUiState {
    data object Loading : LibraryUiState

    data object Empty : LibraryUiState

    data class Success(
        val tracks: List<Track>,
        val artists: List<ArtistGroup>,
        val albums: List<AlbumGroup>,
        val folders: List<FolderGroup> = emptyList(),
        val localFolderPlaylists: List<LocalFolderPlaylist> = emptyList(),
    ) : LibraryUiState
}

/** One artist in the Library: their songs (most played first), how often they were played, and a cover. */
data class ArtistGroup(
    val name: String,
    val tracks: List<Track>,
    val playCount: Int,
    val artworkUrl: String?,
) {
    val trackCount: Int get() = tracks.size
}

/** One album in the Library: its songs, its main artist, how often they were played, and its cover. */
data class AlbumGroup(
    val title: String,
    val artist: String,
    val tracks: List<Track>,
    val playCount: Int,
    val artworkUrl: String?,
) {
    val trackCount: Int get() = tracks.size

    /** Stable id for lists and for reopening (titles repeat across artists). */
    val key: String get() = "${title.lowercase()}|${artist.lowercase()}"
}

/** How Tracks (and tracks inside a Folder) are ordered: Recent default, then A–Z ↑, Z–A ↓, Artist, Most Played. */
enum class TrackSort(
    val label: String,
) {
    RECENT("RECENT"),
    A_TO_Z("A–Z ↑"),
    Z_TO_A("Z–A ↓"),
    ARTIST("ARTIST"),
    MOST_PLAYED("MOST PLAYED"),
}

/** How Artists, Albums, and Folders are ordered: Recent, A–Z ↑, Z–A ↓, Most Played, Most Songs. */
enum class GroupSort(
    val label: String,
) {
    RECENT("RECENT"),
    A_TO_Z("A–Z ↑"),
    Z_TO_A("Z–A ↓"),
    MOST_PLAYED("MOST PLAYED"),
    MOST_SONGS("MOST SONGS"),
}

/** Tracks loaded live for an `.m3u` / `.m3u8` / `.pls` playlist opened from inside a local folder. */
data class OpenedFolderPlaylist(
    val playlist: Playlist,
    val folderPath: String,
    val tracks: List<Track>,
)

/** An artist, album, folder, or folder playlist opened from the Library. */
sealed interface OpenedGroup {
    data class Artist(
        val name: String,
    ) : OpenedGroup

    data class Album(
        val key: String,
    ) : OpenedGroup

    data class Folder(
        val path: String,
    ) : OpenedGroup

    data object LocalPlaylistsHub : OpenedGroup

    data class FolderPlaylist(
        val playlistId: String,
        val folderPath: String,
        val fromHub: Boolean = true,
    ) : OpenedGroup
}
