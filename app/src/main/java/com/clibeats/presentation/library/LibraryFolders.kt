@file:Suppress("MatchingDeclarationName")

package com.clibeats.presentation.library

import com.clibeats.domain.model.Playlist
import com.clibeats.domain.model.Track

/** One local music folder: its tracks and any `.m3u` / `.m3u8` / `.pls` playlists inside it. */
data class FolderGroup(
    val path: String,
    val name: String,
    val parentPath: String,
    val tracks: List<Track>,
    val playlists: List<Playlist>,
    val playCount: Int,
    val artworkUrl: String?,
) {
    val trackCount: Int get() = tracks.size
    val playlistCount: Int get() = playlists.size
}

/**
 * Extracts a clean folder path from a local SAF document id such as
 * `"local:primary:Music/Rock/song.flac"` → `"Music/Rock"` or
 * `"localpl:primary:Music/chill.m3u8"` → `"Music"`.
 */
internal fun extractFolderPath(
    compositeId: String,
    prefix: String,
): String {
    val raw = compositeId.removePrefix(prefix)
    val afterVolume = if (':' in raw) raw.substringAfter(':') else raw
    val normalized = afterVolume.replace('\\', '/').trimStart('/')
    val dir = normalized.substringBeforeLast('/', "").trimEnd('/')
    return dir.ifBlank { DEFAULT_FOLDER_LABEL }
}

/**
 * Groups local tracks and local `.m3u` / `.m3u8` / `.pls` file playlists by their parent directory.
 */
@Suppress("LongParameterList")
internal fun buildFolders(
    localTracks: List<Track>,
    localPlaylists: List<Playlist>,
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

    val playlistsByFolder = LinkedHashMap<String, MutableList<Pair<String, Playlist>>>()
    localPlaylists.forEach { playlist ->
        val path = extractFolderPath(playlist.id, LOCAL_PLAYLIST_PREFIX)
        playlistsByFolder.getOrPut(path.lowercase()) { mutableListOf() } += path to playlist
    }

    val allKeys = (tracksByFolder.keys + playlistsByFolder.keys).distinct()
    val groups =
        allKeys.map { key ->
            val trackEntries = tracksByFolder[key].orEmpty()
            val playlistEntries = playlistsByFolder[key].orEmpty()
            val displayPath =
                trackEntries.firstOrNull()?.first
                    ?: playlistEntries.firstOrNull()?.first
                    ?: DEFAULT_FOLDER_LABEL
            val sortedTracks =
                sortTracks(
                    tracks = trackEntries.map { it.second }.distinctBy { it.id },
                    sort = trackSort,
                    playCounts = playCounts,
                    lastPlayed = lastPlayed,
                )
            val sortedPlaylists =
                playlistEntries
                    .map { it.second }
                    .distinctBy { it.id }
                    .sortedBy { it.name.lowercase() }
            val name = displayPath.substringAfterLast('/').ifBlank { displayPath }
            val parent = displayPath.substringBeforeLast('/', "").takeIf { it != displayPath }.orEmpty()
            FolderGroup(
                path = displayPath,
                name = name,
                parentPath = parent,
                tracks = sortedTracks,
                playlists = sortedPlaylists,
                playCount = sortedTracks.sumOf { playCounts[it.id] ?: 0 },
                artworkUrl = sortedTracks.firstNotNullOfOrNull { it.artworkUrl },
            )
        }

    return sortFolders(groups, folderSort, lastPlayed)
}

private fun sortFolders(
    groups: List<FolderGroup>,
    folderSort: GroupSort,
    lastPlayed: Map<String, Long>,
): List<FolderGroup> {
    // Always keep music folders (with primary "Music" first) at the top, and playlist-only folders at the bottom.
    val priority =
        compareBy<FolderGroup> { folder ->
            when {
                folder.trackCount > 0 && folder.name.equals("Music", ignoreCase = true) -> 0
                folder.trackCount > 0 -> 1
                else -> 2
            }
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
                    .thenByDescending { it.playlistCount }
                    .thenBy { it.name.lowercase() },
            )
    }
}

private const val LOCAL_TRACK_PREFIX = "local:"
private const val LOCAL_PLAYLIST_PREFIX = "localpl:"
private const val DEFAULT_FOLDER_LABEL = "Device Music"
