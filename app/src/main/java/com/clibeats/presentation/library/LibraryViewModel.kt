@file:Suppress("ForbiddenImport", "TooManyFunctions")

package com.clibeats.presentation.library

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.clibeats.data.preferences.AppPreferences
import com.clibeats.domain.model.Playlist
import com.clibeats.domain.model.Track
import com.clibeats.domain.repository.HistoryRepository
import com.clibeats.domain.repository.PlaybackRepository
import com.clibeats.domain.repository.PlaylistRepository
import com.clibeats.domain.repository.SongRepository
import com.clibeats.presentation.component.Notices
import com.clibeats.presentation.component.isLocalFilePlaylist
import com.clibeats.presentation.playlist.PlaylistViewMode
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Library sections, in the order of the switch at the top:
 * Playlists, Tracks, Artists, Albums, and local Folders (with embedded .m3u/.m3u8 playlists).
 */
enum class LibraryMode { PLAYLISTS, TRACKS, ARTISTS, ALBUMS, FOLDERS }

/** Source filter applied across Tracks, Artists, and Albums. */
enum class LibrarySourceFilter(val label: String) {
    ALL("ALL"),
    ONLINE("ONLINE"),
    LOCAL("LOCAL"),
}

@Suppress("LongParameterList")
@HiltViewModel
class LibraryViewModel
    @Inject
    constructor(
        private val songRepository: SongRepository,
        private val playbackRepository: PlaybackRepository,
        private val appPreferences: AppPreferences? = null,
        private val historyRepository: HistoryRepository? = null,
        private val notices: Notices = Notices(),
        private val playlistRepository: PlaylistRepository? = null,
    ) : ViewModel() {
        private val _mode = MutableStateFlow(LibraryMode.TRACKS)
        val mode: StateFlow<LibraryMode> = _mode.asStateFlow()

        private val _sourceFilter = MutableStateFlow(LibrarySourceFilter.ALL)
        val sourceFilter: StateFlow<LibrarySourceFilter> = _sourceFilter.asStateFlow()

        init {
            viewModelScope.launch {
                appPreferences?.librarySection?.first()
                    ?.let { saved ->
                        when (saved) {
                            "ONLINE", "LOCAL", "OFFLINE" -> LibraryMode.TRACKS
                            else -> LibraryMode.entries.firstOrNull { it.name == saved }
                        }
                    }
                    ?.let { _mode.value = it }
            }
        }

        val localFolderChosen: StateFlow<Boolean> =
            (appPreferences?.localMusicTreeUris ?: flowOf(emptyList()))
                .map { it.isNotEmpty() }
                .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), true)

        private fun sortFlow(
            saved: Flow<String?>?,
            default: GroupSort = GroupSort.RECENT,
        ): StateFlow<GroupSort> =
            (saved ?: flowOf(null))
                .map { name -> GroupSort.entries.firstOrNull { it.name == name } ?: default }
                .stateIn(viewModelScope, SharingStarted.Eagerly, default)

        /** How Tracks (and folder tracks) are ordered: Recent by default, then A–Z, Artist, Most Played. */
        val trackSort: StateFlow<TrackSort> =
            (appPreferences?.libraryTrackSort ?: flowOf(null))
                .map { name -> TrackSort.entries.firstOrNull { it.name == name } ?: TrackSort.RECENT }
                .stateIn(viewModelScope, SharingStarted.Eagerly, TrackSort.RECENT)

        /** How Artists are ordered (recently played first unless changed; remembered). */
        val artistSort: StateFlow<GroupSort> = sortFlow(appPreferences?.libraryArtistSort)

        /** How Albums are ordered (recently played first unless changed; remembered separately). */
        val albumSort: StateFlow<GroupSort> = sortFlow(appPreferences?.libraryAlbumSort)

        /** How Folders are ordered (A–Z ascending by default; supports Z–A descending and more). */
        val folderSort: StateFlow<GroupSort> = sortFlow(appPreferences?.libraryFolderSort, default = GroupSort.A_TO_Z)

        fun setTrackSort(sort: TrackSort) {
            viewModelScope.launch { appPreferences?.setLibraryTrackSort(sort.name) }
        }

        fun setArtistSort(sort: GroupSort) {
            viewModelScope.launch { appPreferences?.setLibrarySort(albums = false, sort.name) }
        }

        fun setAlbumSort(sort: GroupSort) {
            viewModelScope.launch { appPreferences?.setLibrarySort(albums = true, sort.name) }
        }

        fun setFolderSort(sort: GroupSort) {
            viewModelScope.launch { appPreferences?.setLibraryFolderSort(sort.name) }
        }

        /** Artists / Albums layout (grids, list, details); remembered across launches. */
        val groupView: StateFlow<PlaylistViewMode> =
            (appPreferences?.libraryGroupView ?: flowOf(null))
                .map { name -> name?.let(PlaylistViewMode::fromName) ?: PlaylistViewMode.GRID_LARGE }
                .stateIn(viewModelScope, SharingStarted.Eagerly, PlaylistViewMode.GRID_LARGE)

        fun setGroupView(mode: PlaylistViewMode) {
            viewModelScope.launch { appPreferences?.setLibraryGroupView(mode.name) }
        }

        /** Tracks layout (list, details, small/large grid); remembered across launches. */
        val trackView: StateFlow<PlaylistViewMode> =
            (appPreferences?.libraryTrackView ?: flowOf(null))
                .map { name -> name?.let(PlaylistViewMode::fromName) ?: PlaylistViewMode.LIST }
                .stateIn(viewModelScope, SharingStarted.Eagerly, PlaylistViewMode.LIST)

        fun setTrackView(mode: PlaylistViewMode) {
            viewModelScope.launch { appPreferences?.setLibraryTrackView(mode.name) }
        }

        fun setSourceFilter(filter: LibrarySourceFilter) {
            _sourceFilter.value = filter
            _opened.value = null
        }

        private val _opened = MutableStateFlow<OpenedGroup?>(null)

        /** The artist, album, folder, or folder playlist open over the list; null when none is. */
        val opened: StateFlow<OpenedGroup?> = _opened.asStateFlow()

        fun open(group: OpenedGroup?) {
            _opened.value = group
        }

        private val playCounts = historyRepository?.getPlayCounts() ?: flowOf(emptyMap())
        private val lastPlayed = historyRepository?.getLastPlayed() ?: flowOf(emptyMap())

        @OptIn(ExperimentalCoroutinesApi::class)
        private val onlineTracksFlow =
            (appPreferences?.libraryHistoryClearedAt ?: flowOf(0L)).flatMapLatest { since ->
                songRepository.getPlayedOnlineTracksAsFlow(since)
            }

        private val localTracksFlow = songRepository.getLocalTracksAsFlow()

        private val localPlaylistsFlow: Flow<List<Playlist>> =
            (playlistRepository?.getAllPlaylistsAsFlow() ?: flowOf(emptyList()))
                .map { list -> list.filter { it.isLocalFilePlaylist() } }

        /** Live tracks for an `.m3u` / `.m3u8` / `.pls` playlist opened inside a Folder. */
        @OptIn(ExperimentalCoroutinesApi::class)
        val openedFolderPlaylist: StateFlow<OpenedFolderPlaylist?> =
            _opened.flatMapLatest { group ->
                val target = group as? OpenedGroup.FolderPlaylist ?: return@flatMapLatest flowOf(null)
                val repo = playlistRepository ?: return@flatMapLatest flowOf(null)
                combine(
                    localPlaylistsFlow,
                    repo.getSongsForPlaylistAsFlow(target.playlistId),
                ) { playlists, tracks ->
                    val meta = playlists.firstOrNull { it.id == target.playlistId } ?: return@combine null
                    OpenedFolderPlaylist(meta, target.folderPath, tracks)
                }
            }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), null)

        private data class SortBundle(
            val trackSort: TrackSort,
            val artistSort: GroupSort,
            val albumSort: GroupSort,
            val folderSort: GroupSort,
        )

        private data class LibrarySources(
            val mode: LibraryMode,
            val filteredTracks: List<Track>,
            val localTracks: List<Track>,
            val localPlaylists: List<Playlist>,
        )

        private val sortsFlow: Flow<SortBundle> =
            combine(trackSort, artistSort, albumSort, folderSort, ::SortBundle)

        @OptIn(ExperimentalCoroutinesApi::class)
        private val sourcesFlow: Flow<LibrarySources> =
            combine(_mode, _sourceFilter, ::Pair)
                .flatMapLatest { (mode, filter) ->
                    val tracksForMode =
                        when {
                            mode == LibraryMode.PLAYLISTS -> flowOf(emptyList())
                            mode == LibraryMode.FOLDERS -> localTracksFlow
                            filter == LibrarySourceFilter.ONLINE -> onlineTracksFlow
                            filter == LibrarySourceFilter.LOCAL -> localTracksFlow
                            else ->
                                combine(onlineTracksFlow, localTracksFlow) { online, local ->
                                    (online + local).distinctBy { it.id }
                                }
                        }
                    combine(tracksForMode, localTracksFlow, localPlaylistsFlow) { tracks, local, playlists ->
                        LibrarySources(mode, tracks, local, playlists)
                    }
                }

        val uiState: StateFlow<LibraryUiState> =
            combine(sourcesFlow, playCounts, lastPlayed, sortsFlow) { sources, counts, last, sorts ->
                val folders =
                    buildFolders(
                        localTracks = sources.localTracks,
                        localPlaylists = sources.localPlaylists,
                        playCounts = counts,
                        lastPlayed = last,
                        folderSort = sorts.folderSort,
                        trackSort = sorts.trackSort,
                    )
                val localFolderPlaylists = buildLocalFolderPlaylists(sources.localPlaylists)
                val emptyForMode =
                    when (sources.mode) {
                        LibraryMode.FOLDERS -> folders.isEmpty() && localFolderPlaylists.isEmpty()
                        else -> sources.filteredTracks.isEmpty()
                    }
                if (emptyForMode) {
                    LibraryUiState.Empty
                } else {
                    val sortedTracks = sortTracks(sources.filteredTracks, sorts.trackSort, counts, last)
                    LibraryUiState.Success(
                        tracks = sortedTracks,
                        artists = buildArtists(sources.filteredTracks, counts, sorts.artistSort, last),
                        albums = buildAlbums(sources.filteredTracks, counts, sorts.albumSort, last),
                        folders = folders,
                        localFolderPlaylists = localFolderPlaylists,
                    )
                }
            }.stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(5_000L),
                initialValue = LibraryUiState.Loading,
            )

        /** Copies an `.m3u8` / `.m3u` folder playlist into an editable app playlist. */
        fun saveFolderPlaylistAsAppPlaylist(
            source: Playlist,
            tracks: List<Track>,
        ) {
            val repo = playlistRepository ?: return
            viewModelScope.launch {
                repo.createAppPlaylist(source.name, tracks.map { it.id })
                notices.show("Saved \"${source.name}\" to your playlists")
            }
        }

        /** Clears the Library's played online list only; Home "Recently played" keeps its own. */
        fun clearPlayedHistory() {
            viewModelScope.launch {
                notices.confirm(
                    "Play history cleared",
                ) { appPreferences?.setLibraryHistoryClearedAt(System.currentTimeMillis()) }
            }
        }

        fun setMode(mode: LibraryMode) {
            _mode.value = mode
            _opened.value = null
            viewModelScope.launch { appPreferences?.setLibrarySection(mode.name) }
        }

        /** Re-tapping the Library tab: the next section along (Playlists → Tracks → Artists → Albums → Folders). */
        fun nextMode() {
            val all = LibraryMode.entries
            setMode(all[(all.indexOf(_mode.value) + 1) % all.size])
        }

        /** Plays an artist's, album's, or folder's songs from [index]; "Playing from" shows its name. */
        fun playGroup(
            tracks: List<Track>,
            index: Int,
            source: String,
        ) {
            if (tracks.isNotEmpty()) playbackRepository.playFrom(tracks, index, source)
        }

        /**
         * Back (or tapping the Library tab again): closes an opened folder playlist back to its folder,
         * or an artist / album / folder back to its list. Returns false when at root.
         */
        fun stepBack(): Boolean =
            when (val current = _opened.value) {
                is OpenedGroup.FolderPlaylist -> {
                    _opened.value =
                        if (current.fromHub) {
                            OpenedGroup.LocalPlaylistsHub
                        } else {
                            OpenedGroup.Folder(current.folderPath)
                        }
                    true
                }
                null -> false
                else -> {
                    _opened.value = null
                    true
                }
            }

        @Suppress("UnusedParameter")
        fun onTrackClick(
            track: Track,
            tracks: List<Track>,
            index: Int,
        ) {
            viewModelScope.launch {
                val radio = appPreferences?.autoplayEnabled?.first() ?: true
                if (radio) {
                    playbackRepository.playFrom(listOf(track), 0, "Library")
                } else {
                    playbackRepository.playFrom(tracks, index, "Library")
                }
            }
        }
    }
