@file:Suppress("MatchingDeclarationName")

package com.clibeats.presentation.library

import com.clibeats.domain.model.Playlist
import com.clibeats.domain.model.Track

/** One local music folder containing audio tracks. */
data class FolderGroup(
    val path: String,
    val name: String,
    val parentPath: String,
    val tracks: List<Track>,
    val playlists: List<Playlist> = emptyList(),
    val playCount: Int,
    val artworkUrl: String?,
) {
    val trackCount: Int get() = tracks.size
    val playlistCount: Int get() = playlists.size
}

/** One local `.m3u` / `.m3u8` / `.pls` file playlist with its storage path for the Folders → Playlists hub. */
data class LocalFolderPlaylist(
    val playlist: Playlist,
    val folderPath: String,
    val filePath: String,
)

/**
 * Extracts a clean folder path from a local SAF document id such as
 * `"local:primary:Music/Rock/song.flac"` → `"Music/Rock"` or
 * `"localpl:primary:Music/chill.m3u8"` → `"Music"`.
 */
internal fun extractFolderPath(
    compositeId: String,
    prefix: String,
): String {
    val normalized = extractFilePath(compositeId, prefix)
    val dir = normalized.substringBeforeLast('/', "").trimEnd('/')
    return dir.ifBlank { DEFAULT_FOLDER_LABEL }
}

/**
 * Extracts a clean file path from a local document id such as
 * `"localpl:primary:Music/English.m3u8"` → `"Music/English.m3u8"`.
 */
internal fun extractFilePath(
    compositeId: String,
    prefix: String,
): String {
    val raw = compositeId.removePrefix(prefix)
    val afterVolume = if (':' in raw) raw.substringAfter(':') else raw
    return afterVolume.replace('\\', '/').trimStart('/').ifBlank { DEFAULT_FOLDER_LABEL }
}

/**
 * Groups local audio tracks by their parent directory (only music folders with tracks).
 * Local `.m3u` / `.m3u8` / `.pls` playlists are kept separate via [buildLocalFolderPlaylists]
 * so they appear under the dedicated Playlists entry at the bottom of Library → Folders.
 */
@Suppress("LongParameterList", "UnusedParameter")
internal fun buildFolders(
    localTracks: List<Track>,
    localPlaylists: List<Playlist> = emptyList(),
    playCounts: Map<String, Int>,
    lastPlayed: Map<String, Long>,
    folderSort: GroupSort,
    trackSort: TrackSort,
): List<FolderGroup> {
    val tracksByFolder = LinkedHashMap<String, MutableList<Pair<String, Track>>>()
    localTracks.forEach { track ->
        val path = extractFolderPath(track.id, LOCAL_TRACK_PREFIX)
        tracksByFolder.getOrPut(path.lowercase()) { mutableListOf() } += path to track
    }

    val groups =
        tracksByFolder.values.map { trackEntries ->
            val displayPath = trackEntries.first().first
            val sortedTracks =
                sortTracks(
                    tracks = trackEntries.map { it.second }.distinctBy { it.id },
                    sort = trackSort,
                    playCounts = playCounts,
                    lastPlayed = lastPlayed,
                )
            val name = displayPath.substringAfterLast('/').ifBlank { displayPath }
            val parent = displayPath.substringBeforeLast('/', "").takeIf { it != displayPath }.orEmpty()
            FolderGroup(
                path = displayPath,
                name = name,
                parentPath = parent,
                tracks = sortedTracks,
                playlists = emptyList(),
                playCount = sortedTracks.sumOf { playCounts[it.id] ?: 0 },
                artworkUrl = sortedTracks.firstNotNullOfOrNull { it.artworkUrl },
            )
        }

    return sortFolders(groups, folderSort, lastPlayed)
}

/** Collects all local `.m3u` / `.m3u8` / `.pls` file playlists sorted A–Z with their storage path. */
internal fun buildLocalFolderPlaylists(localPlaylists: List<Playlist>): List<LocalFolderPlaylist> =
    localPlaylists
        .distinctBy { it.id }
        .map { playlist ->
            val filePath = extractFilePath(playlist.id, LOCAL_PLAYLIST_PREFIX)
            val folderPath = extractFolderPath(playlist.id, LOCAL_PLAYLIST_PREFIX)
            LocalFolderPlaylist(
                playlist = playlist,
                folderPath = folderPath,
                filePath = filePath,
            )
        }
        .sortedWith(compareBy<LocalFolderPlaylist> { it.playlist.name.lowercase() }.thenBy { it.filePath.lowercase() })

private fun sortFolders(
    groups: List<FolderGroup>,
    folderSort: GroupSort,
    lastPlayed: Map<String, Long>,
): List<FolderGroup> {
    val priority =
        compareBy<FolderGroup> { folder ->
            if (folder.name.equals("Music", ignoreCase = true)) 0 else 1
        }
    val byName = priority.thenBy { it.name.lowercase() }.thenBy { it.path.lowercase() }
    return when (folderSort) {
        GroupSort.RECENT ->
            groups.sortedWith(
                priority.thenByDescending { folder ->
                    folder.tracks.maxOfOrNull { maxOf(lastPlayed[it.id] ?: 0L, it.addedAt) } ?: 0L
                }.thenBy { it.name.lowercase() },
            )
        GroupSort.A_TO_Z -> groups.sortedWith(byName)
        GroupSort.Z_TO_A ->
            groups.sortedWith(
                priority.thenByDescending { it.name.lowercase() }.thenByDescending { it.path.lowercase() },
            )
        GroupSort.MOST_PLAYED ->
            groups.sortedWith(
                priority
                    .thenByDescending { it.playCount }
                    .thenByDescending { it.trackCount }
                    .thenBy { it.name.lowercase() },
            )
        GroupSort.MOST_SONGS ->
            groups.sortedWith(
                priority
                    .thenByDescending { it.trackCount }
                    .thenBy { it.name.lowercase() },
            )
    }
}

private const val LOCAL_TRACK_PREFIX = "local:"
private const val LOCAL_PLAYLIST_PREFIX = "localpl:"
private const val DEFAULT_FOLDER_LABEL = "Device Music"
