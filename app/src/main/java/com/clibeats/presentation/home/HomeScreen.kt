@file:Suppress(
    "ktlint:standard:function-naming",
    "FunctionNaming",
    "LongMethod",
)

package com.clibeats.presentation.home

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.clibeats.domain.model.Track
import com.clibeats.presentation.component.CliConfirmDialog
import com.clibeats.presentation.component.FastLongPress
import com.clibeats.presentation.component.SongActionsSheet
import com.clibeats.presentation.component.SongTableHeader
import com.clibeats.presentation.component.SongTableRow
import com.clibeats.presentation.component.TrackActionsViewModel
import com.clibeats.presentation.component.TrackArtwork
import com.clibeats.presentation.playlist.PlaylistViewMode
import com.clibeats.presentation.playlist.ViewModeBar
import com.clibeats.presentation.theme.CliBeatsAccent
import com.clibeats.presentation.theme.CliBeatsDivider
import com.clibeats.presentation.theme.CliBeatsSurface
import com.clibeats.presentation.theme.CliBeatsTextSecondary
import com.clibeats.presentation.theme.LocalAccentColor

/**
 * Home dashboard in the spotify-tui style.
 *
 * Shows a system status block, quick navigation shortcuts, and a live
 * trending tracks feed (YouTube Music) so songs are listed on launch.
 */
@Suppress("FunctionNaming", "LongMethod", "CyclomaticComplexMethod")
@Composable
fun HomeScreen(
    homeViewModel: HomeViewModel = hiltViewModel(),
    toggleSourceRequested: Boolean = false,
    onToggleSourceHandled: () -> Unit = {},
) {
    // Tapping the Home tab while already on Home: first closes a playlist opened from Home (back to the Home page);
    // on the Home page itself, switches the source Online <-> Local.
    LaunchedEffect(toggleSourceRequested) {
        if (toggleSourceRequested) {
            when {
                homeViewModel.opened.value != null -> homeViewModel.closeCollection()
                homeViewModel.chartsHubOpen.value -> homeViewModel.closeChartsHub()
                else -> homeViewModel.toggleSource()
            }
            onToggleSourceHandled()
        }
    }
    val trackActions: TrackActionsViewModel = hiltViewModel()
    val downloadedIds by trackActions.downloadedTrackIds.collectAsStateWithLifecycle()
    val playingId by trackActions.playingTrackId.collectAsStateWithLifecycle()
    val uiState by homeViewModel.uiState.collectAsStateWithLifecycle()
    val isRefreshing by homeViewModel.isRefreshing.collectAsStateWithLifecycle()
    val providerName by homeViewModel.activeProviderName.collectAsStateWithLifecycle()
    val activeProviderId by homeViewModel.activeProviderId.collectAsStateWithLifecycle()
    val recentlyPlayed by homeViewModel.recentlyPlayed.collectAsStateWithLifecycle()
    val isOnline by homeViewModel.isOnline.collectAsStateWithLifecycle()
    val viewMode by homeViewModel.viewMode.collectAsStateWithLifecycle()
    val feed by homeViewModel.feed.collectAsStateWithLifecycle()
    val explore by homeViewModel.explore.collectAsStateWithLifecycle()
    val homeListState = rememberLazyListState()
    // Each sideways row's position, by row name; kept here so it survives opening a card.
    val rowStates = remember { HashMap<String, LazyListState>() }
    val moods by homeViewModel.moods.collectAsStateWithLifecycle()
    val selectedMood by homeViewModel.selectedMood.collectAsStateWithLifecycle()
    val opened by homeViewModel.opened.collectAsStateWithLifecycle()
    val chartsHubOpen by homeViewModel.chartsHubOpen.collectAsStateWithLifecycle()
    val localHome by homeViewModel.local.collectAsStateWithLifecycle()
    val languages by homeViewModel.languages.collectAsStateWithLifecycle()
    val localSetup by homeViewModel.localSetup.collectAsStateWithLifecycle()
    val context = LocalContext.current
    // The same folder picker as Settings -> Local Music; read access is kept across reboots.
    val pickMusicFolder =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            if (uri != null) {
                runCatching {
                    context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                homeViewModel.addLocalFolder(uri.toString())
            }
        }
    val languagesAsked by homeViewModel.languagesAsked.collectAsStateWithLifecycle()
    var pickLanguages by remember { mutableStateOf(false) }
    if (pickLanguages) {
        LanguagePickerDialog(
            current = languages,
            onDone = homeViewModel::setLanguages,
            onDismiss = { pickLanguages = false },
        )
    }
    var addToPlaylistTrack by remember { mutableStateOf<Track?>(null) }
    var menuFromRecentlyPlayed by remember { mutableStateOf(false) }
    addToPlaylistTrack?.let { track ->
        SongActionsSheet(
            track = track,
            onDismiss = {
                addToPlaylistTrack = null
                menuFromRecentlyPlayed = false
            },
            extraActionLabel = if (menuFromRecentlyPlayed) "Remove from playback history" else null,
            onExtraAction =
                if (menuFromRecentlyPlayed) {
                    { homeViewModel.removeFromHistory(track.id) }
                } else {
                    null
                },
        )
    }

    // A playlist or album opened from a card (or from Charts Hub) shows over Home; Back returns to the same spot.
    opened?.let { collection ->
        OpenedCollectionView(
            opened = collection,
            onBack = homeViewModel::closeCollection,
            onPlay = homeViewModel::playCollection,
            onRetry = { homeViewModel.openCollection(collection.item) },
            onSave = homeViewModel::saveCollection,
            trackActions = trackActions,
            playingTrackId = playingId,
            downloadedIds = downloadedIds,
            onSongMenu = { addToPlaylistTrack = it },
        )
        return
    }
    if (chartsHubOpen) {
        ChartsHubView(
            charts = explore.chartsCollections,
            isSignedIn = homeViewModel.isSignedIn,
            viewMode = viewMode,
            onSelectViewMode = homeViewModel::setViewMode,
            onBack = homeViewModel::closeChartsHub,
            onOpenChart = homeViewModel::openCollection,
        )
        return
    }
    val feedActions =
        remember(homeViewModel) {
            FeedActions(
                playSong = homeViewModel::playFromRow,
                songMenu = { addToPlaylistTrack = it },
                open = homeViewModel::openCollection,
                selectMood = homeViewModel::selectMood,
                language =
                    LanguageActions(
                        edit = { pickLanguages = true },
                        skip = { homeViewModel.setLanguages(emptySet()) },
                    ),
                rowState = { name -> rowStates.getOrPut(name) { LazyListState() } },
            )
        }
    val exploreActions =
        remember(homeViewModel) {
            ExploreActions(
                playMix = homeViewModel::playCollection,
                songMenu = { addToPlaylistTrack = it },
                openCollection = homeViewModel::openCollection,
                openChartsHub = homeViewModel::openChartsHub,
                editLanguages = { pickLanguages = true },
                rowState = { name -> rowStates.getOrPut(name) { LazyListState() } },
            )
        }

    var confirmClearRecent by remember { mutableStateOf(false) }
    if (confirmClearRecent) {
        CliConfirmDialog(
            command = "clear --recently-played",
            message = "Clear the Recently Played list? Favorites and playlists aren't touched.",
            confirmLabel = "Clear",
            onConfirm = homeViewModel::clearRecentlyPlayed,
            onDismiss = { confirmClearRecent = false },
        )
    }

    LazyColumn(
        state = homeListState,
        modifier =
            Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
                .padding(12.dp),
    ) {
        // 1. Compact single-row status & Online/Local toggle bar
        item {
            val isLocal = activeProviderId == "local"
            HomeSourceBar(
                providerName = providerName,
                isLocal = isLocal,
                isOnline = isOnline,
                onSelectOnline = {
                    val onlineId =
                        homeViewModel.providers.firstOrNull { it.providerId != "local" }?.providerId
                            ?: com.clibeats.domain.provider.ProviderRegistry.DEFAULT_PROVIDER_ID
                    homeViewModel.setActiveProvider(onlineId)
                },
                onSelectLocal = { homeViewModel.setActiveProvider("local") },
                hasLocal = homeViewModel.providers.any { it.providerId == "local" },
            )
            Spacer(modifier = Modifier.height(6.dp))
            ViewModeBar(label = "View", selected = viewMode, onSelect = homeViewModel::setViewMode)
            Spacer(modifier = Modifier.height(10.dp))
        }

        item(key = "year_recap", contentType = "recap") {
            com.clibeats.presentation.recap.RecapRoute()
        }

        // 3. Recently played (from history): 6 tiles in 3-col Small Grid so both rows fill evenly; 4 otherwise.
        val displayedRecent =
            recentlyPlayed.take(
                if (viewMode == PlaylistViewMode.GRID_SMALL) RECENT_SMALL_GRID_COUNT else RECENT_DEFAULT_COUNT,
            )
        if (displayedRecent.isNotEmpty()) {
            item {
                SectionHeader(
                    title = "Recently Played",
                    actionLabel = "[ CLEAR ]",
                    onAction = { confirmClearRecent = true },
                )
            }
            homeTracks(
                keyPrefix = "recent",
                tracks = displayedRecent,
                mode = viewMode,
                downloadedIds = downloadedIds,
                playingTrackId = playingId,
                onPlay = { index -> homeViewModel.playFromList(displayedRecent, index) },
                onQueue = trackActions::swipeRight,
                onFavorite = trackActions::swipeLeft,
                onLongPress = {
                    menuFromRecentlyPlayed = true
                    addToPlaylistTrack = it
                },
            )
            item { Spacer(modifier = Modifier.height(12.dp)) }
        }

        // 4. Online: redesigned Explore section (dynamic recs, live Trending, daily-cached Charts & Top 50).
        val isLocalHome = activeProviderId == "local"
        feed?.let { state ->
            item(key = "feed_header") {
                val busy = isRefreshing || state is FeedState.Loading
                SectionHeader(
                    title = if (isLocalHome) "Home / $providerName" else "Explore / $providerName",
                    actionLabel = if (busy) "[ LOADING… ]" else "[ ↻ REFRESH ]",
                    onAction = homeViewModel::refreshTrending,
                    actionEnabled = !busy,
                    actionDescription = if (isLocalHome) "Refresh home" else "Refresh explore",
                )
                localHome?.takeIf { it.allSongs.isEmpty() }?.let {
                    LocalSetupCard(
                        setup = localSetup,
                        onChooseFolder = {
                            pickMusicFolder.launch(com.clibeats.presentation.onboarding.defaultMusicFolderUri())
                        },
                    )
                }
                localHome?.takeIf { it.allSongs.isNotEmpty() }?.let { page ->
                    LocalQuickActions(
                        songCount = page.allSongs.size,
                        albumCount = page.albums.size,
                        onShuffleAll = homeViewModel::shuffleAll,
                        onSurpriseAlbum = homeViewModel::surpriseAlbum,
                    )
                }
            }
            homeFeed(
                state = state,
                // Moods and languages belong to the online Explore page only.
                moods = if (isLocalHome) emptyList() else moods,
                selectedMood = if (isLocalHome) null else selectedMood,
                playingTrackId = playingId,
                actions = feedActions,
                languagesLabel = if (!isLocalHome) languages.joinToString(", ") { it.label } else null,
                suggestLanguages = !isLocalHome && !languagesAsked && state is FeedState.Loaded,
                // Local's empty library has its own set-up card above.
                emptyText = if (localHome != null) null else "Nothing to show yet.",
                explore = if (isLocalHome) com.clibeats.domain.model.ExploreSection() else explore,
                exploreActions = if (isLocalHome) null else exploreActions,
            )
            return@LazyColumn
        }

        // 4. Trending Tracks Block Header
        item {
            // Trending loads once when the app opens; after that only this button reloads it.
            val busy = isRefreshing || uiState is HomeUiState.Loading
            SectionHeader(
                title = "Trending / $providerName",
                actionLabel = if (busy) "[ LOADING… ]" else "[ ↻ REFRESH ]",
                onAction = homeViewModel::refreshTrending,
                actionEnabled = !busy,
                actionDescription = "Refresh trending",
            )
            if (!viewMode.isGrid) SongTableHeader(showDuration = false)
        }

        // 4. Track List Content
        when (val state = uiState) {
            is HomeUiState.Loading -> {
                item {
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .padding(24.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CircularProgressIndicator(
                            color = CliBeatsAccent,
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Text(
                            text = "Fetching trending tracks...",
                            style = MaterialTheme.typography.bodySmall,
                            color = CliBeatsTextSecondary,
                        )
                    }
                }
            }
            is HomeUiState.Success -> {
                if (state.tracks.isEmpty()) {
                    item {
                        EmptyHomeState()
                    }
                } else {
                    homeTracks(
                        keyPrefix = "trend",
                        tracks = state.tracks,
                        mode = viewMode,
                        downloadedIds = downloadedIds,
                        playingTrackId = playingId,
                        onPlay = { index -> homeViewModel.playFromList(state.tracks, index) },
                        onQueue = trackActions::swipeRight,
                        onFavorite = trackActions::swipeLeft,
                        onLongPress = { addToPlaylistTrack = it },
                    )
                }
            }
            is HomeUiState.Error -> {
                item {
                    Column(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .background(CliBeatsSurface)
                                .border(1.dp, CliBeatsDivider)
                                .padding(16.dp),
                    ) {
                        Text(
                            text = "> error --provider_offline",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = state.message,
                            style = MaterialTheme.typography.bodySmall,
                            color = CliBeatsTextSecondary,
                        )
                    }
                }
            }
        }
    }
}

@Suppress("FunctionNaming")
@Composable
private fun SectionHeader(
    title: String,
    actionLabel: String? = null,
    onAction: () -> Unit = {},
    actionEnabled: Boolean = true,
    actionDescription: String? = null,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text = title, style = MaterialTheme.typography.labelMedium, color = CliBeatsAccent)
        if (actionLabel != null) {
            Text(
                text = actionLabel,
                style = MaterialTheme.typography.labelMedium,
                color = CliBeatsTextSecondary.copy(alpha = if (actionEnabled) 1f else DISABLED_ALPHA),
                modifier =
                    Modifier
                        .clickable(enabled = actionEnabled, role = Role.Button, onClick = onAction)
                        .then(
                            if (actionDescription != null) {
                                Modifier.semantics { contentDescription = actionDescription }
                            } else {
                                Modifier
                            },
                        ).padding(8.dp),
            )
        }
    }
}

@Suppress("FunctionNaming")
@Composable
private fun EmptyHomeState() {
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .background(CliBeatsSurface)
                .border(1.dp, CliBeatsDivider)
                .padding(16.dp),
    ) {
        Text(
            text = "> home --welcome",
            style = MaterialTheme.typography.labelSmall,
            color = CliBeatsAccent,
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text =
                "Welcome to CLIBeats Terminal Player.\n" +
                    "Use [Search] to discover music or browse your local [Library].",
            style = MaterialTheme.typography.bodySmall,
            color = CliBeatsTextSecondary,
        )
    }
}

@Suppress("FunctionNaming", "LongParameterList")
@Composable
private fun HomeSourceBar(
    providerName: String,
    isLocal: Boolean,
    isOnline: Boolean,
    hasLocal: Boolean,
    onSelectOnline: () -> Unit,
    onSelectLocal: () -> Unit,
) {
    val accent = LocalAccentColor.current
    val statusHealthy = isLocal || isOnline
    val statusText =
        when {
            isLocal -> "● LOCAL"
            isOnline -> "● ${providerName.uppercase()}"
            else -> "● OFFLINE"
        }
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .background(CliBeatsSurface)
                .border(1.dp, CliBeatsDivider)
                .padding(horizontal = 10.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = statusText,
            style = MaterialTheme.typography.labelSmall,
            color = if (statusHealthy) accent else MaterialTheme.colorScheme.error,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).padding(end = 8.dp),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            SourcePill(label = "ONLINE", selected = !isLocal, onClick = onSelectOnline)
            if (hasLocal) {
                SourcePill(label = "LOCAL", selected = isLocal, onClick = onSelectLocal)
            }
        }
    }
}

@Suppress("FunctionNaming")
@Composable
private fun SourcePill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val accent = LocalAccentColor.current
    Text(
        text = if (selected) "● $label" else label,
        style = MaterialTheme.typography.labelSmall,
        color = if (selected) accent else CliBeatsTextSecondary,
        softWrap = false,
        modifier =
            Modifier
                .border(1.dp, if (selected) accent else CliBeatsDivider)
                .clickable(role = Role.Tab, onClick = onClick)
                .padding(horizontal = 9.dp, vertical = 4.dp),
    )
}

private const val DISABLED_ALPHA = 0.5f
private const val RECENT_DEFAULT_COUNT = 4
private const val RECENT_SMALL_GRID_COUNT = 6

/**
 * Home song lists in the chosen view: List (compact rows), Details (taller rows, bigger covers), or a
 * small / large grid of covers. Tap plays; hold adds to a playlist; in the row views, swipe right queues
 * and swipe left adds to favorites.
 */
@Suppress("LongParameterList")
private fun LazyListScope.homeTracks(
    keyPrefix: String,
    tracks: List<Track>,
    mode: PlaylistViewMode,
    downloadedIds: Set<String> = emptySet(),
    playingTrackId: String? = null,
    onPlay: (Int) -> Unit,
    onQueue: (Track) -> Unit,
    onFavorite: (Track) -> Unit,
    onLongPress: (Track) -> Unit,
) {
    if (!mode.isGrid) {
        val large = mode == PlaylistViewMode.DETAILS
        itemsIndexed(tracks, key = { _, t -> "${keyPrefix}_${t.id}" }) { index, track ->
            SongTableRow(
                swipeTrack = track,
                trackTitle = track.title,
                artist = track.artist,
                duration = null,
                artworkContent = {
                    TrackArtwork(artworkUrl = track.artworkUrl, size = if (large) DETAILS_ART_DP else LIST_ART_DP)
                },
                large = large,
                isDownloaded = track.id in downloadedIds,
                isNowPlaying = track.id == playingTrackId,
                onClick = { onPlay(index) },
                onSwipeRight = { onQueue(track) },
                onSwipeLeft = { onFavorite(track) },
                onLongPress = { onLongPress(track) },
            )
        }
        return
    }
    val rows = tracks.withIndex().chunked(mode.columns)
    items(rows.size, key = { "${keyPrefix}_grid_${mode.columns}_$it" }) { row ->
        Row(
            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            rows[row].forEach { (index, track) ->
                SongTile(
                    track = track,
                    playing = track.id == playingTrackId,
                    onClick = { onPlay(index) },
                    onLongClick = { onLongPress(track) },
                    modifier = Modifier.weight(1f),
                )
            }
            // Keep the last row's tiles the same width as the rest.
            repeat(mode.columns - rows[row].size) { Spacer(modifier = Modifier.weight(1f)) }
        }
    }
}

@Suppress("FunctionNaming")
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SongTile(
    track: Track,
    playing: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptic = LocalHapticFeedback.current
    FastLongPress {
        BoxWithConstraints(
            modifier =
                modifier
                    .semantics(mergeDescendants = true) {}
                    .combinedClickable(
                        onClickLabel = "Play",
                        onLongClickLabel = "Add to playlist",
                        onClick = onClick,
                        onLongClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            onLongClick()
                        },
                    ),
        ) {
            val side = maxWidth.value.toInt()
            val accent = LocalAccentColor.current
            Column {
                // The song playing now: framed in the accent colour, title in accent with a ▶.
                TrackArtwork(
                    artworkUrl = track.artworkUrl,
                    size = side,
                    modifier = if (playing) Modifier.border(2.dp, accent) else Modifier,
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = if (playing) "▶ ${track.title}" else track.title,
                    style = MaterialTheme.typography.labelMedium,
                    color = if (playing) accent else MaterialTheme.colorScheme.onBackground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = track.artist,
                    style = MaterialTheme.typography.labelSmall,
                    color = CliBeatsTextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

private const val LIST_ART_DP = 32
private const val DETAILS_ART_DP = 52
