@file:Suppress(
    "ktlint:standard:function-naming",
    "ktlint:standard:multiline-expression-wrapping",
    "MagicNumber",
)

package com.clibeats.presentation.search

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.PlaylistAdd
import androidx.compose.material.icons.automirrored.outlined.PlaylistPlay
import androidx.compose.material.icons.outlined.Clear
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.clibeats.domain.model.HomeItem
import com.clibeats.domain.model.Track
import com.clibeats.presentation.component.AddToPlaylistDialog
import com.clibeats.presentation.component.CliConfirmDialog
import com.clibeats.presentation.component.ProviderSwitcher
import com.clibeats.presentation.component.SongActionsSheet
import com.clibeats.presentation.component.SongTableHeader
import com.clibeats.presentation.component.SongTableRow
import com.clibeats.presentation.component.TrackActionsViewModel
import com.clibeats.presentation.component.TrackArtwork
import com.clibeats.presentation.component.TuiBlock
import com.clibeats.presentation.component.TuiTextField
import com.clibeats.presentation.home.FeedCard
import com.clibeats.presentation.home.OpenedCollection
import com.clibeats.presentation.home.OpenedCollectionView
import com.clibeats.presentation.home.keepSwipesInRow
import com.clibeats.presentation.theme.CliBeatsBackground
import com.clibeats.presentation.theme.CliBeatsDivider
import com.clibeats.presentation.theme.CliBeatsTextSecondary
import com.clibeats.presentation.theme.LocalAccentColor

@Suppress("FunctionNaming", "LongMethod", "CyclomaticComplexMethod")
@Composable
fun SearchScreen(
    focusRequested: Boolean = false,
    onFocusHandled: () -> Unit = {},
    viewModel: SearchViewModel = hiltViewModel(),
    toggleSourceRequested: Boolean = false,
    onToggleSourceHandled: () -> Unit = {},
) {
    val searchFocus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(focusRequested) {
        if (!focusRequested) return@LaunchedEffect
        repeat(SEARCH_FOCUS_FRAMES) {
            runCatching { searchFocus.requestFocus() }
            withFrameNanos { }
        }
        keyboard?.show()
        onFocusHandled()
    }
    val trackActions: TrackActionsViewModel = hiltViewModel()
    val downloadedIds by trackActions.downloadedTrackIds.collectAsStateWithLifecycle()
    val playingId by trackActions.playingTrackId.collectAsStateWithLifecycle()
    val query by viewModel.query.collectAsStateWithLifecycle()
    val state by viewModel.searchResults.collectAsStateWithLifecycle()
    val providerName by viewModel.activeProviderName.collectAsStateWithLifecycle()
    val activeProviderId by viewModel.activeProviderId.collectAsStateWithLifecycle()
    var playlistPickerTrack by remember { mutableStateOf<Track?>(null) }
    var menuTrack by remember { mutableStateOf<Track?>(null) }
    val recentSearches by viewModel.recentSearches.collectAsStateWithLifecycle()
    val playlists by viewModel.playlistResults.collectAsStateWithLifecycle()
    val playlistStatus by viewModel.playlistStatus.collectAsStateWithLifecycle()
    val playlistsExpanded by viewModel.playlistsExpanded.collectAsStateWithLifecycle()
    val opened by viewModel.opened.collectAsStateWithLifecycle()
    val resultsListState = rememberLazyListState()
    val focusManager = LocalFocusManager.current
    var confirmClearRecent by remember { mutableStateOf(false) }
    val isLocal = activeProviderId == UnifiedSearchMerger.LOCAL_PROVIDER_ID

    LaunchedEffect(toggleSourceRequested) {
        if (toggleSourceRequested) {
            if (opened != null) {
                viewModel.closePlaylist()
            } else {
                viewModel.toggleSource()
            }
            onToggleSourceHandled()
        }
    }

    if (confirmClearRecent) {
        CliConfirmDialog(
            command = "clear --recent-searches",
            message = "Clear all recent searches?",
            confirmLabel = "Clear",
            onConfirm = viewModel::clearRecentSearches,
            onDismiss = { confirmClearRecent = false },
        )
    }

    opened?.let { collection ->
        OpenedSearchPlaylist(collection, viewModel, trackActions, playingId, downloadedIds)
        return
    }

    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .background(CliBeatsBackground)
                .padding(12.dp),
    ) {
        TuiTextField(
            value = query,
            onValueChange = viewModel::onQueryChange,
            label = "Search",
            placeholder = "What do you want to play?",
            modifier = Modifier.semantics { contentDescription = "Search music" },
            focusRequester = searchFocus,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions =
                KeyboardActions(
                    onSearch = {
                        viewModel.submitSearch()
                        keyboard?.hide()
                        focusManager.clearFocus()
                    },
                ),
            trailingContent = {
                if (query.isNotEmpty()) {
                    IconButton(
                        onClick = {
                            viewModel.clearQuery()
                            focusManager.clearFocus()
                        },
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Clear,
                            contentDescription = "Clear search",
                            tint = CliBeatsTextSecondary,
                        )
                    }
                }
            },
        )

        Spacer(modifier = Modifier.height(8.dp))

        ProviderSwitcher(
            providers = viewModel.providers,
            activeProviderId = activeProviderId,
            onSelect = viewModel::setActiveProvider,
        )

        Spacer(modifier = Modifier.height(8.dp))

        TuiBlock(title = "Search Results — $providerName", modifier = Modifier.weight(1f)) {
            if (query.isBlank()) {
                val filteredRecent =
                    recentSearches.filter { track ->
                        val localTrack = track.providerId == UnifiedSearchMerger.LOCAL_PROVIDER_ID
                        if (isLocal) localTrack else !localTrack
                    }
                if (filteredRecent.isEmpty()) {
                    SearchIdleState()
                } else {
                    RecentSearchesList(
                        tracks = filteredRecent,
                        downloadedIds = downloadedIds,
                        playingTrackId = playingId,
                        onTrackClick = { index -> viewModel.onPlayRecent(filteredRecent, index) },
                        onClear = { confirmClearRecent = true },
                        onAddToQueue = { track ->
                            trackActions.swipeRight(track)
                            viewModel.rememberPick(track)
                        },
                        onFavorite = { track ->
                            trackActions.swipeLeft(track)
                            viewModel.rememberPick(track)
                        },
                        onMore = { menuTrack = it },
                    )
                }
                return@TuiBlock
            }

            when (val currentState = state) {
                is SearchUiState.Idle -> SearchIdleState()
                is SearchUiState.Loading -> SearchLoadingState(providerName)
                is SearchUiState.Error -> SearchErrorState(currentState.message, onRetry = viewModel::retrySearch)
                is SearchUiState.Success -> {
                    val showPlaylists = !isLocal
                    val hasPlaylistArea = showPlaylists && (playlistsExpanded || playlists.isNotEmpty())
                    if (currentState.tracks.isEmpty() && !hasPlaylistArea) {
                        SearchNoResultsState()
                    } else {
                        SearchResultsList(
                            tracks = currentState.tracks,
                            playlists = if (showPlaylists) playlists else emptyList(),
                            showPlaylistsSection = showPlaylists,
                            playlistStatus = playlistStatus,
                            onRetryPlaylists = viewModel::retryPlaylists,
                            playlistsExpanded = playlistsExpanded,
                            onTogglePlaylists = viewModel::togglePlaylistsExpanded,
                            onPlaylistClick = viewModel::openPlaylist,
                            listState = resultsListState,
                            downloadedIds = downloadedIds,
                            playingTrackId = playingId,
                            onTrackClick = { index -> viewModel.onPlay(currentState.tracks, index) },
                            onAddToQueue = { track ->
                                trackActions.swipeRight(track)
                                viewModel.rememberPick(track)
                            },
                            onFavorite = { track ->
                                trackActions.swipeLeft(track)
                                viewModel.rememberPick(track)
                            },
                            onPlayNext = { track ->
                                trackActions.playNext(track)
                                viewModel.rememberPick(track)
                            },
                            onAddToPlaylist = { track ->
                                playlistPickerTrack = track
                                viewModel.rememberPick(track)
                            },
                            onMore = { menuTrack = it },
                        )
                    }
                }
            }
        }
    }

    playlistPickerTrack?.let { track ->
        AddToPlaylistDialog(track = track, onDismiss = { playlistPickerTrack = null })
    }
    menuTrack?.let { track ->
        SongActionsSheet(track = track, onDismiss = { menuTrack = null }, onPicked = viewModel::rememberPick)
    }
}

@Suppress("FunctionNaming", "LongParameterList")
@Composable
private fun RecentSearchesList(
    tracks: List<Track>,
    downloadedIds: Set<String> = emptySet(),
    playingTrackId: String? = null,
    onTrackClick: (Int) -> Unit,
    onClear: () -> Unit,
    onAddToQueue: (Track) -> Unit,
    onFavorite: (Track) -> Unit,
    onMore: (Track) -> Unit,
) {
    val accent = LocalAccentColor.current
    LazyColumn(modifier = Modifier.fillMaxSize()) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(text = "> RECENT SEARCHES", style = MaterialTheme.typography.labelMedium, color = accent)
                Text(
                    text = "[ CLEAR ]",
                    style = MaterialTheme.typography.labelMedium,
                    color = CliBeatsTextSecondary,
                    modifier = Modifier.clickable(onClick = onClear).padding(8.dp),
                )
            }
        }
        itemsIndexed(
            items = tracks,
            key = { _, track -> "recent:${UnifiedSearchMerger.stableTrackKey(track)}" },
        ) { index, track ->
            SongTableRow(
                swipeTrack = track,
                trackTitle = track.title,
                artist = track.artist,
                duration = formatDuration(track.durationMs),
                isDownloaded = track.id in downloadedIds,
                isNowPlaying = track.id == playingTrackId,
                artworkContent = { TrackArtwork(artworkUrl = track.artworkUrl, size = 32) },
                onClick = { onTrackClick(index) },
                onSwipeRight = { onAddToQueue(track) },
                onSwipeLeft = { onFavorite(track) },
                onLongPress = { onMore(track) },
            )
        }
    }
}

@Suppress("FunctionNaming")
@Composable
private fun SearchIdleState() {
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = "> Type a query to search...",
            style = MaterialTheme.typography.bodyMedium,
            color = CliBeatsTextSecondary,
        )
    }
}

@Suppress("FunctionNaming")
@Composable
private fun SearchLoadingState(providerName: String) {
    val accent = LocalAccentColor.current
    Column(
        modifier = Modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        CircularProgressIndicator(
            color = accent,
            strokeWidth = 2.dp,
            modifier = Modifier.size(24.dp),
        )
        Spacer(modifier = Modifier.height(10.dp))
        Text(
            text = "Searching $providerName…",
            style = MaterialTheme.typography.bodyMedium,
            color = CliBeatsTextSecondary,
        )
    }
}

@Suppress("FunctionNaming")
@Composable
private fun SearchErrorState(
    message: String,
    onRetry: () -> Unit,
) {
    val accent = LocalAccentColor.current
    Column(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            text = "> $message",
            style = MaterialTheme.typography.bodyMedium,
            color = CliBeatsTextSecondary,
        )
        Spacer(modifier = Modifier.height(12.dp))
        Text(
            text = "[ RETRY ]",
            style = MaterialTheme.typography.labelMedium,
            color = accent,
            modifier =
                Modifier
                    .border(1.dp, accent)
                    .clickable(role = Role.Button, onClick = onRetry)
                    .padding(horizontal = 14.dp, vertical = 8.dp),
        )
    }
}

@Suppress("FunctionNaming")
@Composable
private fun SearchNoResultsState() {
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = "> No playable tracks found.",
            style = MaterialTheme.typography.bodyMedium,
            color = CliBeatsTextSecondary,
        )
    }
}

@Suppress("FunctionNaming", "LongParameterList", "LongMethod")
@Composable
private fun SearchResultsList(
    tracks: List<Track>,
    playlists: List<HomeItem.Collection> = emptyList(),
    showPlaylistsSection: Boolean = true,
    playlistStatus: OnlinePlaylistSnapshot,
    onRetryPlaylists: () -> Unit,
    playlistsExpanded: Boolean = false,
    onTogglePlaylists: () -> Unit = {},
    onPlaylistClick: (HomeItem.Collection) -> Unit = {},
    listState: LazyListState = rememberLazyListState(),
    downloadedIds: Set<String> = emptySet(),
    playingTrackId: String? = null,
    onTrackClick: (Int) -> Unit,
    onAddToQueue: (Track) -> Unit,
    onFavorite: (Track) -> Unit,
    onPlayNext: (Track) -> Unit,
    onAddToPlaylist: (Track) -> Unit,
    onMore: (Track) -> Unit,
) {
    LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
        if (showPlaylistsSection) {
            item(key = "playlists") {
                CollapsiblePlaylistResults(
                    playlists = playlists,
                    expanded = playlistsExpanded,
                    onToggle = onTogglePlaylists,
                    onClick = onPlaylistClick,
                ) {
                    PlaylistStatus(playlistStatus, playlists.isEmpty(), onRetryPlaylists)
                }
            }
        }
        if (tracks.isNotEmpty()) {
            item(key = "songs_header") {
                SongTableHeader()
            }
        }
        itemsIndexed(
            items = tracks,
            key = { _, track -> UnifiedSearchMerger.stableTrackKey(track) },
        ) { index, track ->
            SongTableRow(
                swipeTrack = track,
                trackTitle = track.title,
                artist =
                    buildString {
                        append(track.artist)
                        if (track.album.isNotBlank()) append(" • ${track.album}")
                    },
                duration = formatDuration(track.durationMs),
                index = index + 1,
                isDownloaded = track.id in downloadedIds,
                isNowPlaying = track.id == playingTrackId,
                artworkContent = { TrackArtwork(artworkUrl = track.artworkUrl, size = 32) },
                onClick = { onTrackClick(index) },
                onSwipeRight = { onAddToQueue(track) },
                onSwipeLeft = { onFavorite(track) },
                onLongPress = { onMore(track) },
                actions = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(
                            onClick = { onPlayNext(track) },
                            modifier = Modifier.size(28.dp),
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Outlined.PlaylistPlay,
                                contentDescription = "Play next",
                                tint = CliBeatsTextSecondary,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                        IconButton(
                            onClick = { onAddToPlaylist(track) },
                            modifier = Modifier.size(28.dp),
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Outlined.PlaylistAdd,
                                contentDescription = "Add to playlist",
                                tint = CliBeatsTextSecondary,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                },
            )
        }
    }
}

/** Format duration milliseconds as "m:ss" or "h:mm:ss". */
internal fun formatDuration(durationMs: Long): String {
    if (durationMs <= 0L) return "–"
    val totalSec = durationMs / 1_000L
    val hours = totalSec / 3600
    val minutes = (totalSec % 3600) / 60
    val seconds = totalSec % 60
    return if (hours > 0) {
        "%d:%02d:%02d".format(hours, minutes, seconds)
    } else {
        "%d:%02d".format(minutes, seconds)
    }
}

/** Collapsible playlists header near the top of online search results (collapsed by default per new query). */
@Suppress("FunctionNaming")
@Composable
private fun CollapsiblePlaylistResults(
    playlists: List<HomeItem.Collection>,
    expanded: Boolean,
    onToggle: () -> Unit,
    onClick: (HomeItem.Collection) -> Unit,
    status: @Composable () -> Unit,
) {
    val accent = LocalAccentColor.current
    val rowState = rememberLazyListState()
    Column(modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .clickable(
                        role = Role.Button,
                        onClickLabel = if (expanded) "Collapse playlists" else "Expand playlists",
                        onClick = onToggle,
                    )
                    .padding(horizontal = 4.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = if (expanded && playlists.isNotEmpty()) "> PLAYLISTS (${playlists.size})" else "> PLAYLISTS",
                style = MaterialTheme.typography.labelMedium,
                color = accent,
            )
            PlaylistChevron(expanded)
        }
        if (expanded) status()
        AnimatedVisibility(
            visible = expanded && playlists.isNotEmpty(),
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut(),
        ) {
            LazyRow(
                state = rowState,
                modifier = Modifier.fillMaxWidth().keepSwipesInRow().padding(top = 6.dp, bottom = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(playlists, key = { it.browseId }) { item ->
                    FeedCard(
                        title = item.title,
                        subtitle = item.subtitle,
                        artworkUrl = item.artworkUrl,
                        round = false,
                        playing = false,
                        onClick = { onClick(item) },
                        onLongClick = null,
                    )
                }
            }
        }
        HorizontalDivider(thickness = 1.dp, color = CliBeatsDivider)
    }
}

@Suppress("FunctionNaming")
@Composable
private fun OpenedSearchPlaylist(
    collection: OpenedCollection,
    viewModel: SearchViewModel,
    trackActions: TrackActionsViewModel,
    playingId: String?,
    downloadedIds: Set<String>,
) {
    var menuTrack by remember { mutableStateOf<Track?>(null) }
    Box(modifier = Modifier.fillMaxSize().background(CliBeatsBackground)) {
        OpenedCollectionView(
            opened = collection,
            onBack = viewModel::closePlaylist,
            onPlay = viewModel::playCollection,
            onRetry = { viewModel.openPlaylist(collection.item) },
            onSave = viewModel::saveCollection,
            trackActions = trackActions,
            playingTrackId = playingId,
            downloadedIds = downloadedIds,
            onSongMenu = { menuTrack = it },
        )
    }
    menuTrack?.let { track -> SongActionsSheet(track = track, onDismiss = { menuTrack = null }) }
}

private const val SEARCH_FOCUS_FRAMES = 3

@Suppress("FunctionNaming")
@Composable
private fun PlaylistStatus(
    status: OnlinePlaylistSnapshot,
    empty: Boolean,
    onRetry: () -> Unit,
) {
    when {
        status.failed -> Text(
            "Couldn’t load online playlists · Retry",
            modifier = Modifier.clickable(onClick = onRetry).padding(8.dp),
            color = LocalAccentColor.current,
        )
        !status.completed -> Text("Loading playlists…", color = CliBeatsTextSecondary)
        empty -> Text("No matching playlists", color = CliBeatsTextSecondary)
    }
}

@Suppress("FunctionNaming")
@Composable
private fun PlaylistChevron(expanded: Boolean) {
    val rotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        label = "playlist-chevron",
    )
    Icon(
        imageVector = Icons.Outlined.KeyboardArrowDown,
        contentDescription = null,
        tint = LocalAccentColor.current,
        modifier = Modifier.size(18.dp).graphicsLayer { rotationZ = rotation },
    )
}
