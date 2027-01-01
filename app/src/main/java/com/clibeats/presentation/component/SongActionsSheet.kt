@file:Suppress("ktlint:standard:function-naming", "ForbiddenImport")

package com.clibeats.presentation.component

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.PlaylistAdd
import androidx.compose.material.icons.automirrored.outlined.PlaylistPlay
import androidx.compose.material.icons.automirrored.outlined.QueueMusic
import androidx.compose.material.icons.outlined.Album
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.clibeats.data.download.DownloadStatus
import com.clibeats.domain.model.Track
import com.clibeats.presentation.library.splitArtists
import com.clibeats.presentation.navigation.AppRoute
import com.clibeats.presentation.navigation.LocalAppNavigator
import com.clibeats.presentation.theme.CliBeatsAccent
import com.clibeats.presentation.theme.CliBeatsDivider
import com.clibeats.presentation.theme.CliBeatsSurface
import com.clibeats.presentation.theme.CliBeatsTextPrimary
import com.clibeats.presentation.theme.CliBeatsTextSecondary
import com.clibeats.presentation.theme.LocalAccentColor

/**
 * The menu that opens when you hold a song: play next, add to queue, add to a playlist, add to favorites,
 * view artist (with a multi-artist picker when a song has collaborations), view album, and offline download.
 *
 * Rendered as an instant bottom-anchored dialog with `decorFitsSystemWindows = true` so it opens on the
 * first frame and is never obscured by the Android gesture navigation bar.
 */
@Suppress("FunctionNaming", "LongMethod", "LongParameterList")
@Composable
fun SongActionsSheet(
    track: Track,
    onDismiss: () -> Unit,
    onPicked: (Track) -> Unit = {},
    extraActionLabel: String? = null,
    onExtraAction: (() -> Unit)? = null,
    actions: TrackActionsViewModel = hiltViewModel(),
) {
    var pickPlaylist by remember { mutableStateOf(false) }
    var pickArtist by remember { mutableStateOf(false) }
    if (pickPlaylist) {
        AddToPlaylistDialog(track = track, onDismiss = onDismiss)
        return
    }
    val artists =
        remember(track.artist) {
            if (track.artist.isBlank()) {
                emptyList()
            } else {
                splitArtists(track.artist).filterNot { it.equals("Unknown Artist", ignoreCase = true) }
            }
        }
    val navigator = LocalAppNavigator.current
    // Capture the Activity's real navigation bar height BEFORE entering the Dialog window:
    // on Android 15 (targetSdk 35) edge-to-edge Dialogs can drop system-bar insets and hide the bottom row.
    val navBarBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    Dialog(
        onDismissRequest = onDismiss,
        properties =
            DialogProperties(
                usePlatformDefaultWidth = false,
                decorFitsSystemWindows = false,
            ),
    ) {
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = SCRIM_ALPHA))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onDismiss,
                    ).padding(start = 12.dp, end = 12.dp, top = 48.dp, bottom = navBarBottom + 32.dp),
            contentAlignment = Alignment.BottomCenter,
        ) {
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .background(CliBeatsSurface)
                        .border(1.dp, LocalAccentColor.current.copy(alpha = BORDER_ALPHA))
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = {},
                        ).verticalScroll(rememberScrollState())
                        .padding(top = 8.dp, bottom = 12.dp),
            ) {
                if (pickArtist && artists.size > 1) {
                    ArtistPickerContent(
                        allArtistsLabel = track.artist,
                        artists = artists,
                        onBack = { pickArtist = false },
                        onSelect = { artistName ->
                            onPicked(track)
                            onDismiss()
                            navigator(AppRoute.ArtistDetail(artistName, providerId = track.providerId))
                        },
                    )
                } else {
                    SongActionsMainContent(
                        track = track,
                        artists = artists,
                        actions = actions,
                        onPicked = onPicked,
                        onDismiss = onDismiss,
                        onPickPlaylist = { pickPlaylist = true },
                        onPickArtist = { pickArtist = true },
                        onOpenArtist = { artistName ->
                            onPicked(track)
                            onDismiss()
                            navigator(AppRoute.ArtistDetail(artistName, providerId = track.providerId))
                        },
                        onOpenAlbum = {
                            onPicked(track)
                            onDismiss()
                            navigator(
                                AppRoute.AlbumDetail(
                                    albumName = track.album.ifBlank { track.title },
                                    artistName = track.artist,
                                    providerId = track.providerId,
                                ),
                            )
                        },
                        extraActionLabel = extraActionLabel,
                        onExtraAction = onExtraAction,
                    )
                }
            }
        }
    }
}

@Suppress("FunctionNaming", "LongParameterList", "LongMethod")
@Composable
private fun SongActionsMainContent(
    track: Track,
    artists: List<String>,
    actions: TrackActionsViewModel,
    onPicked: (Track) -> Unit,
    onDismiss: () -> Unit,
    onPickPlaylist: () -> Unit,
    onPickArtist: () -> Unit,
    onOpenArtist: (String) -> Unit,
    onOpenAlbum: () -> Unit,
    extraActionLabel: String? = null,
    onExtraAction: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TrackArtwork(artworkUrl = track.artworkUrl, size = 48)
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = track.title,
                style = MaterialTheme.typography.bodyLarge,
                color = CliBeatsTextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = track.artist,
                style = MaterialTheme.typography.labelMedium,
                color = CliBeatsTextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
    HorizontalDivider(thickness = 1.dp, color = CliBeatsDivider)
    SheetAction(Icons.AutoMirrored.Outlined.PlaylistPlay, "Play next") {
        actions.playNext(track)
        onPicked(track)
        onDismiss()
    }
    SheetAction(Icons.AutoMirrored.Outlined.QueueMusic, "Add to queue") {
        actions.addToQueue(track)
        onPicked(track)
        onDismiss()
    }
    SheetAction(Icons.AutoMirrored.Outlined.PlaylistAdd, "Add to playlist") {
        onPicked(track)
        onPickPlaylist()
    }
    SheetAction(Icons.Outlined.FavoriteBorder, "Add to favorites") {
        actions.favorite(track)
        onPicked(track)
        onDismiss()
    }
    SheetAction(Icons.Outlined.Share, "Share") {
        shareTrack(context, track)
        onPicked(track)
        onDismiss()
    }
    if (artists.size == 1) {
        SheetAction(Icons.Outlined.Person, "View artist") { onOpenArtist(artists.first()) }
    } else if (artists.size > 1) {
        SheetAction(Icons.Outlined.Person, "View artist (${artists.size})") { onPickArtist() }
    }
    if (track.album.isNotBlank() || track.title.isNotBlank()) {
        SheetAction(Icons.Outlined.Album, "View album", onOpenAlbum)
    }
    val isLocal =
        track.providerId == "local" ||
            track.streamUrl?.startsWith("content://") == true
    if (!isLocal) {
        DownloadActionRow(
            track = track,
            actions = actions,
            onPicked = onPicked,
            onDismiss = onDismiss,
        )
    }
    if (extraActionLabel != null && onExtraAction != null) {
        HorizontalDivider(thickness = 1.dp, color = CliBeatsDivider)
        SheetAction(Icons.Outlined.Delete, extraActionLabel) {
            onExtraAction()
            onDismiss()
        }
    }
}

@Suppress("FunctionNaming")
@Composable
private fun ArtistPickerContent(
    allArtistsLabel: String,
    artists: List<String>,
    onBack: () -> Unit,
    onSelect: (String) -> Unit,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .clickable(role = Role.Button, onClick = onBack)
                .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(
            imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
            contentDescription = "Back",
            tint = CliBeatsAccent,
            modifier = Modifier.size(20.dp),
        )
        Text(
            text = "> view --artist",
            style = MaterialTheme.typography.titleMedium,
            color = CliBeatsAccent,
        )
    }
    HorizontalDivider(thickness = 1.dp, color = CliBeatsDivider)
    SheetAction(Icons.Outlined.Person, "All together (${artists.size})") {
        onSelect(allArtistsLabel)
    }
    HorizontalDivider(thickness = 1.dp, color = CliBeatsDivider)
    artists.forEach { artistName ->
        SheetAction(Icons.Outlined.Person, artistName) { onSelect(artistName) }
    }
}

@Suppress("FunctionNaming", "LongMethod")
@Composable
private fun DownloadActionRow(
    track: Track,
    actions: TrackActionsViewModel,
    onPicked: (Track) -> Unit,
    onDismiss: () -> Unit,
) {
    val downloadedIds by actions.downloadedTrackIds.collectAsStateWithLifecycle()
    val downloads by actions.downloads.collectAsStateWithLifecycle()
    val downloadStatus = downloads[track.id]
    val isDownloaded = track.id in downloadedIds
    var showRemoveChoice by remember(track.id) { mutableStateOf(false) }

    if (showRemoveChoice) {
        RemoveDownloadDialog(
            title = track.title,
            onRemoveFromAppOnly = {
                actions.removeDownload(track, deleteFile = false)
                onPicked(track)
                onDismiss()
            },
            onDeleteFile = {
                actions.removeDownload(track, deleteFile = true)
                onPicked(track)
                onDismiss()
            },
            onDismiss = { showRemoveChoice = false },
        )
    }
    when {
        downloadStatus is DownloadStatus.Queued ->
            SheetAction(Icons.Outlined.FileDownload, "Queued for download (tap to cancel)") {
                actions.removeDownload(track)
                onDismiss()
            }
        downloadStatus is DownloadStatus.Downloading -> {
            val accent = LocalAccentColor.current
            val pct = downloadStatus.progressPercent
            val label = if (pct > 0) "Downloading... $pct%" else "Downloading..."
            Column(modifier = Modifier.fillMaxWidth()) {
                SheetAction(Icons.Outlined.FileDownload, label) {}
                if (pct > 0) {
                    LinearProgressIndicator(
                        progress = { pct / PROGRESS_PERCENT },
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).height(2.dp),
                        color = accent,
                        trackColor = CliBeatsDivider,
                    )
                } else {
                    LinearProgressIndicator(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).height(2.dp),
                        color = accent,
                        trackColor = CliBeatsDivider,
                    )
                }
            }
        }
        isDownloaded -> {
            SheetAction(Icons.Outlined.Delete, "Remove download") {
                showRemoveChoice = true
            }
        }
        else -> {
            SheetAction(Icons.Outlined.FileDownload, "Download for offline") {
                actions.download(track)
                onPicked(track)
                onDismiss()
            }
        }
    }
}

@Suppress("FunctionNaming")
@Composable
private fun SheetAction(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .clickable(role = Role.Button, onClick = onClick)
                .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Icon(imageVector = icon, contentDescription = null, tint = CliBeatsAccent, modifier = Modifier.size(22.dp))
        Text(text = label, style = MaterialTheme.typography.bodyLarge, color = CliBeatsTextPrimary)
    }
}

private const val PROGRESS_PERCENT = 100f
private const val SCRIM_ALPHA = 0.55f
private const val BORDER_ALPHA = 0.35f
