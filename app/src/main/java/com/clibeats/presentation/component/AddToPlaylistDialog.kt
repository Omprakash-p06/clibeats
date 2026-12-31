@file:Suppress("ktlint:standard:function-naming", "MatchingDeclarationName", "ForbiddenImport")

package com.clibeats.presentation.component

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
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
import com.clibeats.presentation.theme.CliBeatsTextSecondary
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

/** The same picker for several songs at once (a selection in a playlist). */
@Suppress("FunctionNaming", "LongMethod")
@Composable
fun AddToPlaylistDialog(
    tracks: List<Track>,
    onDismiss: () -> Unit,
    viewModel: AddToPlaylistViewModel = hiltViewModel(),
) {
    val playlists by viewModel.appPlaylists.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val remote by androidx.compose.runtime.produceState<List<HomeItem.Collection>?>(emptyList(), tracks) {
        if (tracks.isNotEmpty() && tracks.all { it.providerId == "youtube_music" }) value = viewModel.destinations()
    }
    var creating by remember { mutableStateOf(false) }
    var newName by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.border(1.dp, CliBeatsAccent),
        title = {
            Column {
                Text("> add --to-playlist", style = MaterialTheme.typography.titleSmall)
                Text(
                    text =
                        tracks.singleOrNull()?.let { "${it.title} — ${it.artist}" } ?: "${tracks.size} songs",
                    style = MaterialTheme.typography.bodySmall,
                    color = CliBeatsTextSecondary,
                    maxLines = 1,
                )
            }
        },
        text = {
            Column {
                if (creating) {
                    OutlinedTextField(
                        value = newName,
                        onValueChange = { newName = it },
                        singleLine = true,
                        label = { Text("Playlist name") },
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    Text(
                        text = "[ + NEW PLAYLIST ]",
                        style = MaterialTheme.typography.bodyLarge,
                        color = CliBeatsAccent,
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .clickable { creating = true }
                                .padding(vertical = 12.dp),
                    )
                    HorizontalDivider(color = CliBeatsDivider)
                    if (remote == null) Text(stringResource(R.string.cloud_unavailable))
                    if (playlists.isEmpty() && remote.isNullOrEmpty()) {
                        Text(
                            text = "No playlists yet.",
                            color = CliBeatsTextSecondary,
                            modifier = Modifier.padding(vertical = 12.dp),
                        )
                    } else {
                        LazyColumn(modifier = Modifier.heightIn(max = 320.dp)) {
                            items(remote.orEmpty(), key = { "yt/${it.browseId}" }, contentType = { "cloud" }) { list ->
                                Text(
                                    text = stringResource(R.string.cloud_list, list.title),
                                    color = CliBeatsAccent,
                                    modifier =
                                        Modifier.fillMaxWidth().clickable {
                                            viewModel.append(
                                                tracks,
                                                list,
                                                context.getString(R.string.cloud_added, list.title),
                                                context.getString(R.string.cloud_denied),
                                            )
                                            onDismiss()
                                        }.padding(vertical = 14.dp),
                                )
                            }
                            items(playlists, key = { it.id }, contentType = { "local" }) { playlist ->
                                Text(
                                    text = "[ ${playlist.name} ]  ${playlist.trackCount}",
                                    style = MaterialTheme.typography.bodyLarge,
                                    modifier =
                                        Modifier
                                            .fillMaxWidth()
                                            .clickable {
                                                viewModel.add(tracks, playlist.id)
                                                onDismiss()
                                            }
                                            .padding(vertical = 12.dp),
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (creating) {
                TextButton(
                    onClick = {
                        viewModel.createAndAdd(newName, tracks)
                        onDismiss()
                    },
                    enabled = newName.isNotBlank(),
                ) { Text("Create & add") }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
