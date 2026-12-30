@file:Suppress(
    "FunctionNaming",
    "ktlint:standard:function-naming",
    "ktlint:standard:multiline-expression-wrapping",
    "MagicNumber",
)

package com.clibeats.presentation.library

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.clibeats.domain.model.Track
import com.clibeats.presentation.component.AddToPlaylistDialog
import com.clibeats.presentation.component.AlphabetFastScrollbar
import com.clibeats.presentation.component.SongActionsSheet
import com.clibeats.presentation.component.SongTableHeader
import com.clibeats.presentation.component.SongTableRow
import com.clibeats.presentation.component.TrackActionsViewModel
import com.clibeats.presentation.component.TrackArtwork
import com.clibeats.presentation.playlist.PlaylistDetailView
import com.clibeats.presentation.playlist.PlaylistScreen
import com.clibeats.presentation.playlist.PlaylistViewModel
import com.clibeats.presentation.playlist.SelectionActions
import com.clibeats.presentation.search.formatDuration
import com.clibeats.presentation.theme.CliBeatsAccent
import com.clibeats.presentation.theme.CliBeatsBackground
import com.clibeats.presentation.theme.CliBeatsDivider
import com.clibeats.presentation.theme.CliBeatsTextSecondary

@Suppress("FunctionNaming", "LongMethod", "CyclomaticComplexMethod")
@Composable
fun LibraryScreen(
    viewModel: LibraryViewModel = hiltViewModel(),
    toggleModeRequested: Boolean = false,
    onToggleModeHandled: () -> Unit = {},
) {
    val trackActions: TrackActionsViewModel = hiltViewModel()
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val mode by viewModel.mode.collectAsStateWithLifecycle()
    val downloadedIds by trackActions.downloadedTrackIds.collectAsStateWithLifecycle()
    val playingId by trackActions.playingTrackId.collectAsStateWithLifecycle()
    val playlistViewModel: PlaylistViewModel = hiltViewModel()
    val opened by viewModel.opened.collectAsStateWithLifecycle()
    val tracksListState = rememberLazyListState()
    val foldersListState = rememberLazyListState()
    val artistsGridState = rememberLazyGridState()
    val albumsGridState = rememberLazyGridState()
    LaunchedEffect(toggleModeRequested) {
        if (toggleModeRequested) {
            if (viewModel.stepBack()) {
                // Closed a nested detail view first.
            } else if (mode == LibraryMode.PLAYLISTS && playlistViewModel.isPlaylistOpen) {
                playlistViewModel.selectPlaylist(null)
            } else {
                viewModel.nextMode()
            }
            onToggleModeHandled()
        }
    }
    if (mode == LibraryMode.PLAYLISTS) {
        Column(modifier = Modifier.fillMaxSize().background(CliBeatsBackground)) {
            Box(modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 12.dp)) {
                LibraryModeToggle(mode = mode, onSelect = viewModel::setMode)
            }
            Box(modifier = Modifier.weight(1f)) { PlaylistScreen() }
        }
        return
    }
    if (OpenedGroupView(opened, state, viewModel, trackActions, mode)) return
    val localFolderChosen by viewModel.localFolderChosen.collectAsStateWithLifecycle()
    val trackSort by viewModel.trackSort.collectAsStateWithLifecycle()
    val artistSort by viewModel.artistSort.collectAsStateWithLifecycle()
    val albumSort by viewModel.albumSort.collectAsStateWithLifecycle()
    val folderSort by viewModel.folderSort.collectAsStateWithLifecycle()
    val groupView by viewModel.groupView.collectAsStateWithLifecycle()
    val sourceFilter by viewModel.sourceFilter.collectAsStateWithLifecycle()
    var addToPlaylistTrack by remember { mutableStateOf<Track?>(null) }
    addToPlaylistTrack?.let { track ->
        SongActionsSheet(track = track, onDismiss = { addToPlaylistTrack = null })
    }

    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .background(CliBeatsBackground)
                .padding(horizontal = 12.dp, vertical = 12.dp),
    ) {
        LibraryModeToggle(mode = mode, onSelect = viewModel::setMode)
        Spacer(modifier = Modifier.height(8.dp))

        val success = state as? LibraryUiState.Success
        val sectionTitle = librarySectionTitle(mode, success)
        Row(
            modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "> $sectionTitle",
                style = MaterialTheme.typography.labelMedium,
                color = CliBeatsAccent,
            )
            if (mode != LibraryMode.FOLDERS) {
                Text(
                    text = sourceFilter.label,
                    style = MaterialTheme.typography.labelSmall,
                    color = CliBeatsTextSecondary,
                )
            }
        }

        if (mode != LibraryMode.FOLDERS) {
            LibrarySourceFilterBar(sourceFilter = sourceFilter, onSelect = viewModel::setSourceFilter)
        }
        HorizontalDivider(thickness = 1.dp, color = CliBeatsDivider)
        Spacer(modifier = Modifier.height(4.dp))

        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            when (val currentState = state) {
                is LibraryUiState.Loading -> {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = CliBeatsAccent)
                    }
                }

                is LibraryUiState.Empty -> {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(
                            text =
                                when {
                                    mode == LibraryMode.FOLDERS && !localFolderChosen -> NO_FOLDER
                                    mode == LibraryMode.FOLDERS -> NO_FILES
                                    sourceFilter == LibrarySourceFilter.ONLINE -> NOTHING_PLAYED
                                    sourceFilter == LibrarySourceFilter.LOCAL && !localFolderChosen -> NO_FOLDER
                                    sourceFilter == LibrarySourceFilter.LOCAL -> NO_FILES
                                    else -> NOTHING_IN_LIBRARY
                                },
                            style = MaterialTheme.typography.bodyMedium,
                            color = CliBeatsTextSecondary,
                            modifier = Modifier.padding(16.dp),
                        )
                    }
                }

                is LibraryUiState.Success -> {
                    when (mode) {
                        LibraryMode.TRACKS ->
                            TracksList(
                                tracks = currentState.tracks,
                                sort = trackSort,
                                onSortChange = viewModel::setTrackSort,
                                listState = tracksListState,
                                downloadedIds = downloadedIds,
                                playingTrackId = playingId,
                                onTrackClick = { track, index ->
                                    viewModel.onTrackClick(track, currentState.tracks, index)
                                },
                                onSwipeRight = trackActions::swipeRight,
                                onSwipeLeft = trackActions::swipeLeft,
                                onLongPress = { addToPlaylistTrack = it },
                            )
                        LibraryMode.ARTISTS ->
                            GroupBrowser(
                                entries =
                                    currentState.artists.map { artist ->
                                        artist.toEntry(
                                            onClick = { viewModel.open(OpenedGroup.Artist(artist.name)) },
                                            onPlay = { viewModel.playGroup(artist.tracks, 0, artist.name) },
                                        )
                                    },
                                noun = "artist",
                                viewMode = groupView,
                                onViewModeChange = viewModel::setGroupView,
                                sort = artistSort,
                                onSortChange = viewModel::setArtistSort,
                                gridState = artistsGridState,
                            )
                        LibraryMode.ALBUMS ->
                            GroupBrowser(
                                entries =
                                    currentState.albums.map { album ->
                                        album.toEntry(
                                            onClick = { viewModel.open(OpenedGroup.Album(album.key)) },
                                            onPlay = { viewModel.playGroup(album.tracks, 0, album.title) },
                                        )
                                    },
                                noun = "album",
                                viewMode = groupView,
                                onViewModeChange = viewModel::setGroupView,
                                sort = albumSort,
                                onSortChange = viewModel::setAlbumSort,
                                gridState = albumsGridState,
                            )
                        LibraryMode.FOLDERS ->
                            FolderBrowser(
                                folders = currentState.folders,
                                sort = folderSort,
                                onSortChange = viewModel::setFolderSort,
                                listState = foldersListState,
                                onOpenFolder = { folder -> viewModel.open(OpenedGroup.Folder(folder.path)) },
                                onPlayFolder = { folder -> viewModel.playGroup(folder.tracks, 0, folder.name) },
                            )
                        LibraryMode.PLAYLISTS -> Unit
                    }
                }
            }
        }
    }
}

private fun librarySectionTitle(
    mode: LibraryMode,
    success: LibraryUiState.Success?,
): String =
    when (mode) {
        LibraryMode.TRACKS -> {
            val count = success?.tracks?.size ?: 0
            "TRACKS · $count ${if (count == 1) "song" else "songs"}"
        }
        LibraryMode.ARTISTS -> "ARTISTS · ${success?.artists?.size ?: 0}"
        LibraryMode.ALBUMS -> "ALBUMS · ${success?.albums?.size ?: 0}"
        LibraryMode.FOLDERS -> "FOLDERS · ${success?.folders?.size ?: 0}"
        LibraryMode.PLAYLISTS -> "PLAYLISTS"
    }

@Composable
private fun LibrarySourceFilterBar(
    sourceFilter: LibrarySourceFilter,
    onSelect: (LibrarySourceFilter) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        LibrarySourceFilter.entries.forEach { option ->
            val selected = sourceFilter == option
            val label = if (selected) "[● ${option.label}]" else "[ ${option.label} ]"
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = if (selected) CliBeatsAccent else CliBeatsTextSecondary,
                maxLines = 1,
                textAlign = TextAlign.Center,
                modifier =
                    Modifier
                        .weight(1f)
                        .semantics { this.selected = selected }
                        .border(1.dp, if (selected) CliBeatsAccent else CliBeatsDivider)
                        .clickable(role = Role.Tab) { onSelect(option) }
                        .padding(vertical = 8.dp),
            )
        }
    }
}

@Suppress("FunctionNaming", "LongParameterList")
@Composable
private fun TracksList(
    tracks: List<Track>,
    sort: TrackSort,
    onSortChange: (TrackSort) -> Unit,
    listState: LazyListState,
    downloadedIds: Set<String> = emptySet(),
    playingTrackId: String? = null,
    onTrackClick: (Track, Int) -> Unit,
    onSwipeRight: (Track) -> Unit,
    onLongPress: (Track) -> Unit,
    onSwipeLeft: (Track) -> Unit,
) {
    val scrollLabels =
        if (sort == TrackSort.ARTIST) {
            tracks.map { it.artist }
        } else {
            tracks.map { it.title }
        }
    Column(modifier = Modifier.fillMaxSize()) {
        TrackSortBar(sort = sort, onSelect = onSortChange)
        AlphabetFastScrollbar(
            listState = listState,
            labels = scrollLabels,
            alphabetical = sort == TrackSort.A_TO_Z || sort == TrackSort.ARTIST,
            headerOffset = 1,
            modifier = Modifier.weight(1f),
        ) {
            LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
                item(key = "tracks_table_header") {
                    SongTableHeader()
                }
                itemsIndexed(items = tracks, key = { _, track -> track.id }) { index, track ->
                    SongTableRow(
                        swipeTrack = track,
                        trackTitle = track.title,
                        artist = track.artist,
                        duration = formatDuration(track.durationMs),
                        index = index + 1,
                        isDownloaded = track.id in downloadedIds,
                        isNowPlaying = track.id == playingTrackId,
                        artworkContent = { TrackArtwork(artworkUrl = track.artworkUrl, size = 32) },
                        onClick = { onTrackClick(track, index) },
                        onSwipeRight = { onSwipeRight(track) },
                        onLongPress = { onLongPress(track) },
                        onSwipeLeft = { onSwipeLeft(track) },
                    )
                }
            }
        }
    }
}

private const val NOTHING_IN_LIBRARY = "> No songs yet. Play music online or add a local folder in Settings."
private const val NOTHING_PLAYED = "> Nothing played yet. Songs you play show up here."
private const val NO_FOLDER = "> No local folder. Settings → Local Music → Choose folder"
private const val NO_FILES = "> No audio files found. Settings → Local Music → Rescan"

@Suppress("FunctionNaming")
@Composable
private fun LibraryModeToggle(
    mode: LibraryMode,
    onSelect: (LibraryMode) -> Unit,
) {
    val scrollState = rememberScrollState()
    LaunchedEffect(mode) {
        when (mode) {
            LibraryMode.PLAYLISTS -> scrollState.animateScrollTo(0)
            LibraryMode.FOLDERS -> scrollState.animateScrollTo(scrollState.maxValue)
            else -> Unit
        }
    }
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .horizontalScroll(scrollState),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        LibraryMode.entries.forEach { option ->
            val selected = option == mode
            val label =
                when (option) {
                    LibraryMode.PLAYLISTS -> "PLAYLISTS"
                    LibraryMode.TRACKS -> "TRACKS"
                    LibraryMode.ARTISTS -> "ARTISTS"
                    LibraryMode.ALBUMS -> "ALBUMS"
                    LibraryMode.FOLDERS -> "FOLDERS"
                }
            val color = if (selected) CliBeatsAccent else CliBeatsTextSecondary
            Row(
                modifier =
                    Modifier
                        .semantics { this.selected = selected }
                        .border(1.dp, if (selected) CliBeatsAccent else CliBeatsDivider)
                        .clickable(role = Role.Tab) { onSelect(option) }
                        .padding(horizontal = 10.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                if (option == LibraryMode.FOLDERS) {
                    Icon(
                        imageVector = Icons.Outlined.Folder,
                        contentDescription = null,
                        tint = color,
                        modifier = Modifier.size(14.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                }
                Text(
                    text = if (selected) "[● $label]" else "[$label]",
                    style = MaterialTheme.typography.labelSmall,
                    color = color,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }
}

/**
 * The artist, album, folder, or folder M3U8 playlist that's open, with the Library switch above it.
 * Returns false (draws nothing) when none is open.
 */
@Suppress("FunctionNaming", "LongMethod", "ReturnCount", "CyclomaticComplexMethod")
@Composable
private fun OpenedGroupView(
    opened: OpenedGroup?,
    state: LibraryUiState,
    viewModel: LibraryViewModel,
    trackActions: TrackActionsViewModel,
    mode: LibraryMode,
): Boolean {
    if (opened == null) return false
    val success = state as? LibraryUiState.Success ?: return false
    val downloadedIds by trackActions.downloadedTrackIds.collectAsStateWithLifecycle()
    val downloads by trackActions.downloads.collectAsStateWithLifecycle()
    val playingId by trackActions.playingTrackId.collectAsStateWithLifecycle()
    val trackSort by viewModel.trackSort.collectAsStateWithLifecycle()
    val openedFolderPlaylist by viewModel.openedFolderPlaylist.collectAsStateWithLifecycle()
    var menuTrack by remember { mutableStateOf<Track?>(null) }
    var bulkAddTracks by remember { mutableStateOf<List<Track>?>(null) }
    menuTrack?.let { SongActionsSheet(track = it, onDismiss = { menuTrack = null }) }
    bulkAddTracks?.let { AddToPlaylistDialog(tracks = it, onDismiss = { bulkAddTracks = null }) }

    if (opened is OpenedGroup.Folder) {
        val folder = success.folders.firstOrNull { it.path.equals(opened.path, ignoreCase = true) }
        if (folder == null) {
            LaunchedEffect(opened) { viewModel.open(null) }
            return false
        }
        Column(modifier = Modifier.fillMaxSize().background(CliBeatsBackground)) {
            Box(modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 8.dp)) {
                LibraryModeToggle(mode = mode, onSelect = viewModel::setMode)
            }
            Box(modifier = Modifier.weight(1f)) {
                OpenedFolderView(
                    folder = folder,
                    trackSort = trackSort,
                    onTrackSortChange = viewModel::setTrackSort,
                    downloadedIds = downloadedIds,
                    playingTrackId = playingId,
                    onBack = { viewModel.open(null) },
                    onOpenPlaylist = { pl ->
                        viewModel.open(OpenedGroup.FolderPlaylist(pl.id, folder.path))
                    },
                    onPlayTracks = viewModel::playGroup,
                    onSwipeRight = trackActions::swipeRight,
                    onSwipeLeft = trackActions::swipeLeft,
                    onLongPress = { menuTrack = it },
                )
            }
        }
        return true
    }

    val selection =
        remember(trackActions) {
            SelectionActions(
                download = trackActions::downloadAll,
                addToPlaylist = { bulkAddTracks = it },
                queue = trackActions::addAllToQueue,
                playNext = trackActions::playAllNext,
                favorite = trackActions::favoriteAll,
                more = { menuTrack = it },
            )
        }

    if (opened is OpenedGroup.FolderPlaylist) {
        val resolved = openedFolderPlaylist
        BackHandler { viewModel.open(OpenedGroup.Folder(opened.folderPath)) }
        Column(modifier = Modifier.fillMaxSize().background(CliBeatsBackground)) {
            Box(modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 12.dp)) {
                LibraryModeToggle(mode = mode, onSelect = viewModel::setMode)
            }
            Box(modifier = Modifier.weight(1f)) {
                val tracks = resolved?.tracks.orEmpty()
                val pl = resolved?.playlist
                val trackWord = if (tracks.size == 1) "track" else "tracks"
                PlaylistDetailView(
                    title = pl?.name ?: "Playlist",
                    subtitle = "[M3U8] ${tracks.size} $trackWord · ${opened.folderPath}",
                    tracks = tracks,
                    emptyText =
                        if (resolved == null) {
                            "Loading playlist…"
                        } else {
                            "No matching songs found. Rescan in Settings → Local Music."
                        },
                    onBackClick = { viewModel.open(OpenedGroup.Folder(opened.folderPath)) },
                    onTrackClick = { list, index -> viewModel.playGroup(list, index, pl?.name ?: "Playlist") },
                    onRemoveClick = null,
                    removeLabel = "",
                    onSwipeRight = trackActions::swipeRight,
                    onSwipeLeft = trackActions::swipeLeft,
                    selection = selection,
                    headerAction =
                        if (pl != null && tracks.isNotEmpty()) {
                            "[ SAVE AS APP PLAYLIST ]" to { viewModel.saveFolderPlaylistAsAppPlaylist(pl, tracks) }
                        } else {
                            null
                        },
                    downloadedIds = downloadedIds,
                    downloads = downloads,
                    playingTrackId = playingId,
                    playAll = true,
                )
            }
        }
        return true
    }

    val detail =
        when (opened) {
            is OpenedGroup.Artist ->
                success.artists.firstOrNull { it.name.equals(opened.name, ignoreCase = true) }?.let { artist ->
                    OpenedDetail(
                        title = artist.name,
                        subtitle = "Artist · ${statsLabel(artist.trackCount, artist.playCount)}",
                        tracks = artist.tracks,
                        coverUrl = artist.artworkUrl,
                    )
                }
            is OpenedGroup.Album ->
                success.albums.firstOrNull { it.key == opened.key }?.let { album ->
                    OpenedDetail(
                        title = album.title,
                        subtitle = "Album · ${album.artist} · ${statsLabel(album.trackCount, album.playCount)}",
                        tracks = album.tracks,
                        coverUrl = album.artworkUrl,
                    )
                }
            is OpenedGroup.Folder, is OpenedGroup.FolderPlaylist -> null
        }
    if (detail == null) {
        LaunchedEffect(opened) { viewModel.open(null) }
        return false
    }
    BackHandler { viewModel.open(null) }
    Column(modifier = Modifier.fillMaxSize().background(CliBeatsBackground)) {
        Box(modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 12.dp)) {
            LibraryModeToggle(mode = mode, onSelect = viewModel::setMode)
        }
        Box(modifier = Modifier.weight(1f)) {
            PlaylistDetailView(
                title = detail.title,
                subtitle = detail.subtitle,
                tracks = detail.tracks,
                emptyText = "No songs here.",
                onBackClick = { viewModel.open(null) },
                onTrackClick = { list, index -> viewModel.playGroup(list, index, detail.title) },
                onRemoveClick = null,
                removeLabel = "",
                onSwipeRight = trackActions::swipeRight,
                onSwipeLeft = trackActions::swipeLeft,
                selection = selection,
                coverUrl = detail.coverUrl,
                downloadedIds = downloadedIds,
                downloads = downloads,
                playingTrackId = playingId,
                playAll = true,
            )
        }
    }
    return true
}

private class OpenedDetail(
    val title: String,
    val subtitle: String,
    val tracks: List<Track>,
    val coverUrl: String?,
)
