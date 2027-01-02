@file:Suppress(
    "FunctionNaming",
    "ktlint:standard:function-naming",
    "LongParameterList",
    "LongMethod",
    "MagicNumber",
)

package com.clibeats.presentation.library

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.QueueMusic
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Shuffle
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.clibeats.domain.model.Playlist
import com.clibeats.domain.model.Track
import com.clibeats.presentation.component.AlphabetFastScrollbar
import com.clibeats.presentation.component.SongTableHeader
import com.clibeats.presentation.component.SongTableRow
import com.clibeats.presentation.component.TrackArtwork
import com.clibeats.presentation.playlist.PlayButton
import com.clibeats.presentation.playlist.PlaylistViewMode
import com.clibeats.presentation.search.formatDuration
import com.clibeats.presentation.theme.CliBeatsAccent
import com.clibeats.presentation.theme.CliBeatsBorderInactive
import com.clibeats.presentation.theme.CliBeatsDivider
import com.clibeats.presentation.theme.CliBeatsSurface
import com.clibeats.presentation.theme.CliBeatsSurfaceVariant
import com.clibeats.presentation.theme.CliBeatsTextPrimary
import com.clibeats.presentation.theme.CliBeatsTextSecondary
import com.clibeats.presentation.theme.LocalAccentColor

/**
 * Local storage Folders browser inside Library: supports Small Grid, Large Grid, List, and Details
 * view modes alongside sorting, with a dedicated Playlists entry pinned at the bottom when local
 * `.m3u8` / `.m3u` / `.pls` playlists exist.
 */
@Composable
internal fun FolderBrowser(
    folders: List<FolderGroup>,
    localPlaylists: List<LocalFolderPlaylist> = emptyList(),
    folderSort: GroupSort = GroupSort.A_TO_Z,
    viewMode: PlaylistViewMode = PlaylistViewMode.DETAILS,
    listState: LazyListState,
    gridState: LazyGridState = rememberLazyGridState(),
    onOpenFolder: (FolderGroup) -> Unit,
    onPlayFolder: (FolderGroup) -> Unit,
    onOpenPlaylistsHub: () -> Unit = {},
) {
    val alphabetical = folderSort == GroupSort.A_TO_Z || folderSort == GroupSort.Z_TO_A
    if (viewMode.isGrid) {
        AlphabetFastScrollbar(
            gridState = gridState,
            labels = folders.map { it.name },
            alphabetical = alphabetical,
            enabled = alphabetical && folders.isNotEmpty(),
            descending = folderSort == GroupSort.Z_TO_A,
            modifier = Modifier.fillMaxSize(),
        ) {
            LazyVerticalGrid(
                columns = GridCells.Fixed(viewMode.columns),
                state = gridState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(top = 10.dp, bottom = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(folders, key = { it.path.lowercase() }) { folder ->
                    FolderTile(
                        folder = folder,
                        large = viewMode == PlaylistViewMode.GRID_LARGE,
                        onClick = { onOpenFolder(folder) },
                        onPlay = { onPlayFolder(folder) },
                    )
                }
                if (localPlaylists.isNotEmpty()) {
                    item(key = "local_playlists_hub_entry", span = { GridItemSpan(maxLineSpan) }) {
                        PlaylistsHubEntryRow(
                            playlistCount = localPlaylists.size,
                            onClick = onOpenPlaylistsHub,
                        )
                    }
                }
            }
        }
        return
    }
    AlphabetFastScrollbar(
        listState = listState,
        labels = folders.map { it.name },
        alphabetical = alphabetical,
        enabled = alphabetical && folders.isNotEmpty(),
        descending = folderSort == GroupSort.Z_TO_A,
        modifier = Modifier.fillMaxSize(),
    ) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(top = 8.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(if (viewMode == PlaylistViewMode.LIST) 6.dp else 10.dp),
        ) {
            items(folders, key = { it.path.lowercase() }) { folder ->
                FolderRow(
                    folder = folder,
                    compact = viewMode == PlaylistViewMode.LIST,
                    onClick = { onOpenFolder(folder) },
                    onPlay = { onPlayFolder(folder) },
                )
            }
            if (localPlaylists.isNotEmpty()) {
                item(key = "local_playlists_hub_entry") {
                    PlaylistsHubEntryRow(
                        playlistCount = localPlaylists.size,
                        onClick = onOpenPlaylistsHub,
                    )
                }
            }
        }
    }
}

@Composable
private fun FolderTile(
    folder: FolderGroup,
    large: Boolean,
    onClick: () -> Unit,
    onPlay: () -> Unit,
) {
    val accent = LocalAccentColor.current
    val shape = RoundedCornerShape(6.dp)
    val trackWord = if (folder.trackCount == 1) "1 track" else "${folder.trackCount} tracks"
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(shape)
                .background(CliBeatsSurface)
                .border(1.dp, CliBeatsBorderInactive, shape)
                .clickable(role = Role.Button, onClick = onClick)
                .padding(if (large) 10.dp else 8.dp),
    ) {
        Box(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .aspectRatio(1f)
                    .clip(RoundedCornerShape(4.dp))
                    .background(CliBeatsSurfaceVariant)
                    .border(1.dp, CliBeatsDivider, RoundedCornerShape(4.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Outlined.Folder,
                contentDescription = null,
                tint = accent,
                modifier = Modifier.size(if (large) 44.dp else 32.dp),
            )
            if (folder.tracks.isNotEmpty()) {
                Box(modifier = Modifier.align(Alignment.BottomEnd).padding(6.dp)) {
                    PlayButton(title = folder.name, size = if (large) 30.dp else 24.dp, onClick = onPlay)
                }
            }
        }
        Spacer(Modifier.height(if (large) 8.dp else 6.dp))
        Text(
            text = folder.name,
            style =
                if (large) {
                    MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold)
                } else {
                    MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold)
                },
            color = CliBeatsTextPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = trackWord,
            style = MaterialTheme.typography.labelSmall,
            color = accent,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 2.dp),
        )
    }
}

@Composable
private fun PlaylistsHubEntryRow(
    playlistCount: Int,
    onClick: () -> Unit,
) {
    val accent = LocalAccentColor.current
    val shape = RoundedCornerShape(6.dp)
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(shape)
                .background(CliBeatsSurface)
                .border(1.dp, accent.copy(alpha = 0.55f), shape)
                .clickable(role = Role.Button, onClick = onClick)
                .padding(horizontal = 12.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier =
                Modifier
                    .size(FOLDER_ICON_BOX)
                    .clip(RoundedCornerShape(4.dp))
                    .background(CliBeatsSurfaceVariant)
                    .border(1.dp, CliBeatsDivider, RoundedCornerShape(4.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Outlined.QueueMusic,
                contentDescription = null,
                tint = accent,
                modifier = Modifier.size(24.dp),
            )
        }
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "Playlists",
                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
                color = CliBeatsTextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = if (playlistCount == 1) "1 local playlist" else "$playlistCount local playlists",
                style = MaterialTheme.typography.labelSmall,
                color = accent,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
        Spacer(Modifier.width(8.dp))
        Text(text = "›", style = MaterialTheme.typography.titleLarge, color = accent)
    }
}

/**
 * Dedicated local Playlists list opened from the Playlists entry at the bottom of Library → Folders.
 * Lists every local `.m3u` / `.m3u8` / `.pls` file playlist alongside its full storage path.
 */
@Composable
internal fun LocalPlaylistsHubView(
    playlists: List<LocalFolderPlaylist>,
    onBack: () -> Unit,
    onOpenPlaylist: (LocalFolderPlaylist) -> Unit,
) {
    BackHandler(onBack = onBack)
    val accent = LocalAccentColor.current
    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .background(CliBeatsSurface)
                    .padding(horizontal = 4.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(
                    imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                    contentDescription = "Back to folders",
                    tint = CliBeatsTextPrimary,
                )
            }
            Icon(
                imageVector = Icons.AutoMirrored.Outlined.QueueMusic,
                contentDescription = null,
                tint = accent,
                modifier = Modifier.size(20.dp),
            )
            Spacer(Modifier.width(8.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Playlists",
                    style = MaterialTheme.typography.titleMedium,
                    color = CliBeatsTextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text =
                        if (playlists.size == 1) {
                            "1 local playlist (.m3u8 / .m3u / .pls)"
                        } else {
                            "${playlists.size} local playlists (.m3u8 / .m3u / .pls)"
                        },
                    style = MaterialTheme.typography.labelSmall,
                    color = CliBeatsTextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        HorizontalDivider(thickness = 1.dp, color = CliBeatsDivider)
        if (playlists.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                Text(
                    text = "> No local playlist files found.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = CliBeatsTextSecondary,
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f).fillMaxWidth().padding(horizontal = 12.dp),
                contentPadding = PaddingValues(top = 10.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(playlists, key = { "hub_${it.playlist.id}" }) { entry ->
                    LocalHubPlaylistRow(entry = entry, onClick = { onOpenPlaylist(entry) })
                }
            }
        }
    }
}

@Composable
private fun LocalHubPlaylistRow(
    entry: LocalFolderPlaylist,
    onClick: () -> Unit,
) {
    val accent = LocalAccentColor.current
    val shape = RoundedCornerShape(6.dp)
    val trackWord = if (entry.playlist.trackCount == 1) "track" else "tracks"
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(shape)
                .background(CliBeatsSurface)
                .border(1.dp, CliBeatsBorderInactive, shape)
                .clickable(role = Role.Button, onClick = onClick)
                .padding(horizontal = 12.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier =
                Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(CliBeatsSurfaceVariant)
                    .border(1.dp, CliBeatsDivider, RoundedCornerShape(4.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Outlined.QueueMusic,
                contentDescription = null,
                tint = accent,
                modifier = Modifier.size(20.dp),
            )
        }
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = entry.playlist.name,
                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                color = CliBeatsTextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = entry.filePath,
                style = MaterialTheme.typography.labelSmall,
                color = CliBeatsTextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "${entry.playlist.trackCount} $trackWord",
                style = MaterialTheme.typography.labelSmall,
                color = accent,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 1.dp),
            )
        }
        Spacer(Modifier.width(8.dp))
        Text(text = "›", style = MaterialTheme.typography.titleLarge, color = accent)
    }
}

@Composable
private fun FolderRow(
    folder: FolderGroup,
    compact: Boolean = false,
    onClick: () -> Unit,
    onPlay: () -> Unit,
) {
    val accent = LocalAccentColor.current
    val shape = RoundedCornerShape(6.dp)
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(shape)
                .background(CliBeatsSurface)
                .border(1.dp, CliBeatsBorderInactive, shape)
                .clickable(role = Role.Button, onClick = onClick)
                .padding(horizontal = 12.dp, vertical = if (compact) 8.dp else 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier =
                Modifier
                    .size(if (compact) 34.dp else FOLDER_ICON_BOX)
                    .clip(RoundedCornerShape(4.dp))
                    .background(CliBeatsSurfaceVariant)
                    .border(1.dp, CliBeatsDivider, RoundedCornerShape(4.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Outlined.Folder,
                contentDescription = null,
                tint = accent,
                modifier = Modifier.size(if (compact) 18.dp else 24.dp),
            )
        }
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = folder.name,
                style =
                    if (compact) {
                        MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium)
                    } else {
                        MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold)
                    },
                color = CliBeatsTextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!compact && folder.parentPath.isNotBlank()) {
                Text(
                    text = folder.path,
                    style = MaterialTheme.typography.labelSmall,
                    color = CliBeatsTextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            val meta =
                buildString {
                    append(if (folder.trackCount == 1) "1 track" else "${folder.trackCount} tracks")
                    if (folder.playlistCount > 0) {
                        append(" · ")
                        append(
                            if (folder.playlistCount == 1) {
                                "1 M3U8 playlist"
                            } else {
                                "${folder.playlistCount} M3U8 playlists"
                            },
                        )
                    }
                }
            Text(
                text = meta,
                style = MaterialTheme.typography.labelSmall,
                color = accent,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = if (compact) 0.dp else 2.dp),
            )
        }
        if (folder.tracks.isNotEmpty()) {
            Spacer(Modifier.width(8.dp))
            PlayButton(title = folder.name, size = if (compact) 28.dp else PLAY_BTN_DP, onClick = onPlay)
        } else {
            Spacer(Modifier.width(8.dp))
            Text(text = "›", style = MaterialTheme.typography.titleLarge, color = CliBeatsTextSecondary)
        }
    }
}

/**
 * Inside one local folder: shows any `.m3u` / `.m3u8` / `.pls` playlists located inside that folder
 * (with a playlist icon), followed by all audio tracks with compact sort + A–Z fast-scrollbar.
 */
@Composable
internal fun OpenedFolderView(
    folder: FolderGroup,
    trackSort: TrackSort,
    onTrackSortChange: (TrackSort) -> Unit,
    downloadedIds: Set<String>,
    playingTrackId: String?,
    onBack: () -> Unit,
    onOpenPlaylist: (Playlist) -> Unit,
    onPlayTracks: (List<Track>, Int, String) -> Unit,
    onSwipeRight: (Track) -> Unit,
    onSwipeLeft: (Track) -> Unit,
    onLongPress: (Track) -> Unit,
) {
    BackHandler(onBack = onBack)
    val accent = LocalAccentColor.current
    val listState = rememberLazyListState()
    val trackHeaderOffset = 1
    val alphabetical =
        trackSort == TrackSort.A_TO_Z || trackSort == TrackSort.Z_TO_A || trackSort == TrackSort.ARTIST
    val scrollLabels =
        if (trackSort == TrackSort.ARTIST) {
            folder.tracks.map { it.artist }
        } else {
            folder.tracks.map { it.title }
        }

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .background(CliBeatsSurface)
                    .padding(horizontal = 4.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(
                    imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                    contentDescription = "Back to folders",
                    tint = CliBeatsTextPrimary,
                )
            }
            Icon(
                imageVector = Icons.Outlined.Folder,
                contentDescription = null,
                tint = accent,
                modifier = Modifier.size(20.dp),
            )
            Spacer(Modifier.width(8.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = folder.name,
                    style = MaterialTheme.typography.titleMedium,
                    color = CliBeatsTextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val sub =
                    buildString {
                        append(folder.path)
                        append(" · ")
                        append(if (folder.trackCount == 1) "1 track" else "${folder.trackCount} tracks")
                        if (folder.playlistCount > 0) {
                            append(" · ${folder.playlistCount} ")
                            append(if (folder.playlistCount == 1) "playlist" else "playlists")
                        }
                    }
                Text(
                    text = sub,
                    style = MaterialTheme.typography.labelSmall,
                    color = CliBeatsTextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        HorizontalDivider(thickness = 1.dp, color = CliBeatsDivider)

        if (folder.tracks.isNotEmpty()) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FolderActionChip(
                        label = "PLAY",
                        icon = Icons.Outlined.PlayArrow,
                        onClick = { onPlayTracks(folder.tracks, 0, folder.name) },
                    )
                    FolderActionChip(
                        label = "SHUFFLE",
                        icon = Icons.Outlined.Shuffle,
                        onClick = { onPlayTracks(folder.tracks.shuffled(), 0, folder.name) },
                    )
                }
                CompactSortChip(
                    command = "sort --folder",
                    currentLabel = trackSort.label,
                    options = TrackSort.entries,
                    optionLabel = { it.label },
                    isSelected = { it == trackSort },
                    onSelect = onTrackSortChange,
                )
            }
        }

        AlphabetFastScrollbar(
            listState = listState,
            labels = scrollLabels,
            alphabetical = alphabetical,
            enabled = alphabetical,
            headerOffset = trackHeaderOffset,
            descending = trackSort == TrackSort.Z_TO_A,
            modifier = Modifier.weight(1f),
        ) {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp),
                contentPadding = PaddingValues(bottom = 16.dp),
            ) {
                if (folder.tracks.isNotEmpty()) {
                    item(key = "folder_tracks_header") {
                        SongTableHeader()
                    }
                    itemsIndexed(items = folder.tracks, key = { _, t -> "ft_${t.id}" }) { index, track ->
                        SongTableRow(
                            swipeTrack = track,
                            trackTitle = track.title,
                            artist = track.artist,
                            duration = formatDuration(track.durationMs),
                            index = index + 1,
                            isDownloaded = track.id in downloadedIds,
                            isNowPlaying = track.id == playingTrackId,
                            artworkContent = { TrackArtwork(artworkUrl = track.artworkUrl, size = 32) },
                            onClick = { onPlayTracks(folder.tracks, index, folder.name) },
                            onSwipeRight = { onSwipeRight(track) },
                            onSwipeLeft = { onSwipeLeft(track) },
                            onLongPress = { onLongPress(track) },
                        )
                    }
                }
                if (folder.playlists.isNotEmpty()) {
                    if (folder.tracks.isNotEmpty()) {
                        item(key = "folder_pl_spacer") {
                            Spacer(Modifier.height(12.dp))
                            HorizontalDivider(thickness = 1.dp, color = CliBeatsDivider)
                        }
                    }
                    item(key = "folder_pl_header") {
                        Text(
                            text = "> PLAYLISTS IN THIS FOLDER (.M3U8) · ${folder.playlists.size}",
                            style = MaterialTheme.typography.labelMedium,
                            color = accent,
                            modifier = Modifier.padding(top = 10.dp, bottom = 6.dp),
                        )
                    }
                    items(folder.playlists, key = { "fpl_${it.id}" }) { pl ->
                        FolderPlaylistRow(playlist = pl, onClick = { onOpenPlaylist(pl) })
                    }
                } else if (folder.tracks.isEmpty()) {
                    item(key = "folder_empty") {
                        Box(
                            modifier = Modifier.fillMaxWidth().padding(24.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = "> No audio tracks in this folder.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = CliBeatsTextSecondary,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FolderPlaylistRow(
    playlist: Playlist,
    onClick: () -> Unit,
) {
    val accent = LocalAccentColor.current
    val shape = RoundedCornerShape(4.dp)
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(vertical = 3.dp)
                .clip(shape)
                .background(CliBeatsSurface)
                .border(1.dp, CliBeatsBorderInactive, shape)
                .clickable(role = Role.Button, onClick = onClick)
                .padding(horizontal = 10.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.AutoMirrored.Outlined.QueueMusic,
            contentDescription = null,
            tint = accent,
            modifier = Modifier.size(20.dp),
        )
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = playlist.name,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                color = CliBeatsTextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val ext =
                playlist.description
                    ?.substringAfterLast('/')
                    ?.takeIf { it.isNotBlank() }
                    ?: "M3U8 playlist"
            Text(
                text = "$ext · ${playlist.trackCount} ${if (playlist.trackCount == 1) "track" else "tracks"}",
                style = MaterialTheme.typography.labelSmall,
                color = CliBeatsTextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Text(text = "›", style = MaterialTheme.typography.titleMedium, color = accent)
    }
}

@Composable
private fun FolderActionChip(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(4.dp)
    Row(
        modifier =
            Modifier
                .clip(shape)
                .border(1.dp, CliBeatsAccent.copy(alpha = 0.55f), shape)
                .clickable(role = Role.Button, onClick = onClick)
                .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(imageVector = icon, contentDescription = null, tint = CliBeatsAccent, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(5.dp))
        Text(text = label, style = MaterialTheme.typography.labelMedium, color = CliBeatsAccent, maxLines = 1)
    }
}

private val FOLDER_ICON_BOX = 44.dp
private val PLAY_BTN_DP = 36.dp
