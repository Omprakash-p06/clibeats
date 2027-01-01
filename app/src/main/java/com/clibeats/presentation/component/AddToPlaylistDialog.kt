@file:Suppress("ktlint:standard:function-naming", "MatchingDeclarationName", "ForbiddenImport", "MagicNumber")

package com.clibeats.presentation.component

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.clibeats.R
import com.clibeats.data.provider.YouTubeMusicProvider
import com.clibeats.domain.model.HomeItem
import com.clibeats.domain.model.Playlist
import com.clibeats.domain.model.Track
import com.clibeats.domain.repository.PlaylistRepository
import com.clibeats.presentation.theme.CliBeatsAccent
import com.clibeats.presentation.theme.CliBeatsDivider
import com.clibeats.presentation.theme.CliBeatsSurface
import com.clibeats.presentation.theme.CliBeatsTextPrimary
import com.clibeats.presentation.theme.CliBeatsTextSecondary
import com.clibeats.presentation.theme.LocalAccentColor
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class AddToPlaylistViewModel
    @Inject
    constructor(
        private val playlistRepository: PlaylistRepository,
        private val notices: Notices = Notices(),
        private val youtube: YouTubeMusicProvider? = null,
    ) : ViewModel() {
        suspend fun destinations(): List<HomeItem.Collection>? =
            if (youtube?.isSignedIn == true) {
                youtube.likedPlaylists()?.filter { it.browseId.removePrefix("VL").startsWith("PL") }
            } else {
                emptyList()
            }

        fun append(
            tracks: List<Track>,
            playlist: HomeItem.Collection,
            success: String,
            failure: String,
        ) {
            viewModelScope.launch {
                val saved = attempt { youtube?.appendToPlaylist(playlist.browseId, tracks) }.getOrNull()
                if (saved == true) notices.show(success) else notices.error(failure)
            }
        }

        /** Only app playlists: local M3U/PLS mirrors are read-only. */
        val appPlaylists: StateFlow<List<Playlist>> =
            playlistRepository.getAllPlaylistsAsFlow()
                .map { all -> all.filterNot { it.isLocalFilePlaylist() } }
                .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), emptyList())

        fun add(
            tracks: List<Track>,
            playlistId: String,
        ) {
            viewModelScope.launch {
                notices.addSongs(playlistRepository, tracks, playlistId)
            }
        }

        fun createAndAdd(
            name: String,
            tracks: List<Track>,
        ) {
            if (name.isBlank()) return
            viewModelScope.launch {
                notices.addSongs(playlistRepository, tracks, newName = name)
            }
        }
    }

/** True for playlists mirrored from M3U/M3U8/PLS files in the music folder. */
fun Playlist.isLocalFilePlaylist(): Boolean = id.startsWith("localpl:")

/** Shared "add to playlist" picker used by long-press on any song row. */
@Suppress("FunctionNaming", "LongMethod")
@Composable
fun AddToPlaylistDialog(
    track: Track,
    onDismiss: () -> Unit,
) = AddToPlaylistDialog(tracks = listOf(track), onDismiss = onDismiss)

/** Full-height CLI playlist picker showing both YouTube Music and app playlists cleanly top-to-bottom. */
@Suppress("FunctionNaming", "LongMethod", "CyclomaticComplexMethod")
@Composable
fun AddToPlaylistDialog(
    tracks: List<Track>,
    onDismiss: () -> Unit,
    viewModel: AddToPlaylistViewModel = hiltViewModel(),
) {
    val playlists by viewModel.appPlaylists.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val accent = LocalAccentColor.current
    val screenHeightDp = LocalConfiguration.current.screenHeightDp
    val maxDialogHeight = (screenHeightDp * 0.78f).dp.coerceAtLeast(360.dp)
    val remote by androidx.compose.runtime.produceState<List<HomeItem.Collection>?>(emptyList(), tracks) {
        if (tracks.isNotEmpty() && tracks.all { it.providerId == "youtube_music" }) value = viewModel.destinations()
    }
    var creating by remember { mutableStateOf(false) }
    var newName by remember { mutableStateOf("") }
    val shape = RoundedCornerShape(4.dp)

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth(0.92f)
                    .heightIn(max = maxDialogHeight)
                    .clip(shape)
                    .background(CliBeatsSurface)
                    .border(1.dp, accent, shape)
                    .padding(16.dp),
        ) {
            Text(
                text = "> add --to-playlist",
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                color = accent,
            )
            Text(
                text = tracks.singleOrNull()?.let { "${it.title} — ${it.artist}" } ?: "${tracks.size} songs",
                style = MaterialTheme.typography.bodySmall,
                color = CliBeatsTextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 2.dp, bottom = 10.dp),
            )
            HorizontalDivider(color = CliBeatsDivider)

            if (creating) {
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = newName,
                    onValueChange = { newName = it },
                    singleLine = true,
                    label = { Text("Playlist name") },
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(12.dp))
            } else {
                Text(
                    text = "[ + NEW PLAYLIST ]",
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                    color = CliBeatsAccent,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .clickable(role = Role.Button) { creating = true }
                            .padding(vertical = 12.dp),
                )
                HorizontalDivider(color = CliBeatsDivider)
                if (remote == null) {
                    Text(
                        text = stringResource(R.string.cloud_unavailable),
                        style = MaterialTheme.typography.bodySmall,
                        color = CliBeatsTextSecondary,
                        modifier = Modifier.padding(vertical = 8.dp),
                    )
                }
                if (playlists.isEmpty() && remote.isNullOrEmpty()) {
                    Text(
                        text = "No playlists yet.",
                        color = CliBeatsTextSecondary,
                        modifier = Modifier.padding(vertical = 16.dp),
                    )
                } else {
                    val ytLists = remote.orEmpty()
                    LazyColumn(modifier = Modifier.fillMaxWidth().weight(1f, fill = false)) {
                        if (ytLists.isNotEmpty()) {
                            item(key = "header_yt") {
                                Text(
                                    text = "> YOUTUBE MUSIC (${ytLists.size})",
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                    color = accent,
                                    modifier = Modifier.padding(top = 10.dp, bottom = 4.dp),
                                )
                            }
                            items(ytLists, key = { "yt/${it.browseId}" }, contentType = { "cloud" }) { list ->
                                Text(
                                    text = list.title,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = CliBeatsTextPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier =
                                        Modifier
                                            .fillMaxWidth()
                                            .clickable(role = Role.Button) {
                                                viewModel.append(
                                                    tracks,
                                                    list,
                                                    context.getString(R.string.cloud_added, list.title),
                                                    context.getString(R.string.cloud_denied),
                                                )
                                                onDismiss()
                                            }
                                            .padding(vertical = 11.dp),
                                )
                                HorizontalDivider(color = CliBeatsDivider.copy(alpha = 0.35f))
                            }
                        }
                        if (playlists.isNotEmpty()) {
                            item(key = "header_app") {
                                Text(
                                    text = "> APP PLAYLISTS (${playlists.size})",
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                    color = accent,
                                    modifier = Modifier.padding(top = 10.dp, bottom = 4.dp),
                                )
                            }
                            items(playlists, key = { it.id }, contentType = { "local" }) { playlist ->
                                Row(
                                    modifier =
                                        Modifier
                                            .fillMaxWidth()
                                            .clickable(role = Role.Button) {
                                                viewModel.add(tracks, playlist.id)
                                                onDismiss()
                                            }
                                            .padding(vertical = 11.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = playlist.name,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = CliBeatsTextPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f).padding(end = 8.dp),
                                    )
                                    Text(
                                        text = "${playlist.trackCount}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = CliBeatsTextSecondary,
                                    )
                                }
                                HorizontalDivider(color = CliBeatsDivider.copy(alpha = 0.35f))
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "[ CANCEL ]",
                    style = MaterialTheme.typography.labelMedium,
                    color = CliBeatsTextSecondary,
                    maxLines = 1,
                    softWrap = false,
                    modifier =
                        Modifier
                            .border(1.dp, CliBeatsDivider, RoundedCornerShape(2.dp))
                            .clickable(role = Role.Button, onClick = onDismiss)
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                )
                if (creating && newName.isNotBlank()) {
                    Text(
                        text = "[ CREATE & ADD ]",
                        style = MaterialTheme.typography.labelMedium,
                        color = accent,
                        maxLines = 1,
                        softWrap = false,
                        modifier =
                            Modifier
                                .border(1.dp, accent, RoundedCornerShape(2.dp))
                                .clickable(role = Role.Button) {
                                    viewModel.createAndAdd(newName, tracks)
                                    onDismiss()
                                }
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                    )
                }
            }
        }
    }
}
