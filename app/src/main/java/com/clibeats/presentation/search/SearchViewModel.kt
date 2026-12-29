@file:Suppress("ForbiddenImport", "ktlint:standard:function-naming", "TooManyFunctions")

package com.clibeats.presentation.search

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.clibeats.data.home.HomeFeedRepository
import com.clibeats.data.network.NetworkMonitor
import com.clibeats.data.preferences.AppPreferences
import com.clibeats.domain.model.HomeItem
import com.clibeats.domain.model.Track
import com.clibeats.domain.provider.MusicProvider
import com.clibeats.domain.provider.ProviderRegistry
import com.clibeats.domain.repository.PlaybackRepository
import com.clibeats.domain.repository.PlaylistRepository
import com.clibeats.playback.StreamResolver
import com.clibeats.presentation.component.Notices
import com.clibeats.presentation.component.addSongs
import com.clibeats.presentation.home.OpenedCollection
import com.clibeats.presentation.home.loadCollection
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Unified Search backed by independent engines ([LocalSearchEngine], [OnlineSearchEngine],
 * [OnlinePlaylistSearchEngine]) combined only at the presentation layer into one continuous list.
 */
@Suppress("LongParameterList")
@HiltViewModel
class SearchViewModel
    @Inject
    constructor(
        private val providerRegistry: ProviderRegistry,
        private val appPreferences: AppPreferences,
        private val playbackRepository: PlaybackRepository,
        private val streamResolver: StreamResolver? = null,
        private val homeFeedRepository: HomeFeedRepository? = null,
        private val playlistRepository: PlaylistRepository? = null,
        private val notices: Notices = Notices(),
        private val network: NetworkMonitor? = null,
    ) : ViewModel() {
        private val _query = MutableStateFlow("")
        val query: StateFlow<String> = _query.asStateFlow()

        private val _playlistsExpanded = MutableStateFlow(false)

        /** Collapsed by default for each new search query; preserved when returning from an opened playlist. */
        val playlistsExpanded: StateFlow<Boolean> = _playlistsExpanded.asStateFlow()

        fun togglePlaylistsExpanded() {
            if (lastTrimmedQuery.length < SEARCH_MIN_QUERY_LENGTH) return
            _playlistsExpanded.value = !_playlistsExpanded.value
            if (!_playlistsExpanded.value) {
                if (!playlistEngine.state.value.completed) playlistEngine.clear()
            } else if (playlistEngine.state.value.query != lastTrimmedQuery) {
                playlistEngine.search(lastTrimmedQuery, debounceMs = 0L)
            }
        }

        fun retryPlaylists() {
            if (_playlistsExpanded.value) playlistEngine.recoverIfIncomplete()
        }

        private val localProvider: MusicProvider? =
            providerRegistry.providers.firstOrNull { it.providerId == UnifiedSearchMerger.LOCAL_PROVIDER_ID }

        private val onlineProvider: MusicProvider? =
            providerRegistry.providers.firstOrNull { it.providerId == ProviderRegistry.DEFAULT_PROVIDER_ID }
                ?: providerRegistry.providers.firstOrNull { it.providerId != UnifiedSearchMerger.LOCAL_PROVIDER_ID }
                ?: providerRegistry.defaultProvider()
                    .takeUnless { it.providerId == UnifiedSearchMerger.LOCAL_PROVIDER_ID }

        private val localEngine = LocalSearchEngine(viewModelScope, localProvider)
        private val onlineEngine = OnlineSearchEngine(viewModelScope, onlineProvider, streamResolver)
        private val playlistEngine = OnlinePlaylistSearchEngine(viewModelScope, homeFeedRepository)

        private val autoplayEnabled: StateFlow<Boolean> =
            appPreferences.autoplayEnabled
                .stateIn(viewModelScope, SharingStarted.Eagerly, true)

        internal val playlistStatus = playlistEngine.state
        private var lastTrimmedQuery: String = ""

        val searchResults: StateFlow<SearchUiState> =
            combine(_query, localEngine.state, onlineEngine.state) { raw, local, online ->
                buildUnifiedState(raw.trim(), local, online)
            }.stateIn(
                scope = viewModelScope,
                started = SharingStarted.Eagerly,
                initialValue = SearchUiState.Idle,
            )

        private val trimmedQueryFlow: Flow<String> =
            _query.map { it.trim() }.distinctUntilChanged()

        @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
        private val localPlaylistMatches: Flow<Pair<String, List<HomeItem.Collection>>> =
            _playlistsExpanded.flatMapLatest { expanded ->
                if (!expanded) return@flatMapLatest flowOf("" to emptyList())
                combine(
                    trimmedQueryFlow,
                    playlistRepository?.getAllPlaylistsAsFlow() ?: flowOf(emptyList()),
                    playlistRepository?.getPlaylistCoversAsFlow() ?: flowOf(emptyMap()),
                ) { q, playlists, covers ->
                    q to UnifiedSearchMerger.filterLocalPlaylists(q, playlists, covers)
                }
            }

        /** Combined matching local and online playlists (collapsed by default in the UI). */
        val playlistResults: StateFlow<List<HomeItem.Collection>> =
            combine(trimmedQueryFlow, localPlaylistMatches, playlistEngine.state) { q, local, online ->
                if (q.length < SEARCH_MIN_QUERY_LENGTH) {
                    emptyList()
                } else {
                    val localList = if (local.first == q) local.second else emptyList()
                    val onlineList = if (online.query == q) online.playlists else emptyList()
                    UnifiedSearchMerger.mergePlaylists(localList, onlineList)
                }
            }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), emptyList())

        val recentSearches: StateFlow<List<Track>> =
            appPreferences.recentSearchTracks
                .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), emptyList())

        private val _opened = MutableStateFlow<OpenedCollection?>(null)
        val opened: StateFlow<OpenedCollection?> = _opened.asStateFlow()
        private var openJob: Job? = null

        init {
            if (streamResolver != null) {
                viewModelScope.launch {
                    recentSearches.collect { recent ->
                        if (recent.isNotEmpty()) {
                            streamResolver.warmTracks(recent, WARM_RECENT_COUNT)
                        }
                    }
                }
            }
            network?.connections?.let { connections ->
                viewModelScope.launch {
                    connections.drop(1).collect {
                        onlineEngine.recoverIfIncomplete()
                        retryPlaylists()
                    }
                }
            }
        }

        fun onQueryChange(query: String) {
            val trimmed = query.trim()
            val queryChanged = trimmed != lastTrimmedQuery
            _query.value = query
            if (!queryChanged) return
            lastTrimmedQuery = trimmed
            _playlistsExpanded.value = false
            localEngine.search(trimmed)
            onlineEngine.search(trimmed)
            playlistEngine.clear()
        }

        fun clearQuery() {
            lastTrimmedQuery = ""
            _playlistsExpanded.value = false
            _query.value = ""
            localEngine.clear()
            onlineEngine.clear()
            playlistEngine.clear()
        }

        /** Retries ONLY online search (and incomplete online playlists) — never touches local results. */
        fun retrySearch() {
            if (lastTrimmedQuery.length < SEARCH_MIN_QUERY_LENGTH) return
            onlineEngine.retry()
            retryPlaylists()
        }

        /** Plays the tapped result from the unified list with the rest queued after it when autoplay is off. */
        fun onPlay(
            tracks: List<Track>,
            index: Int,
        ) {
            if (index !in tracks.indices) return
            onlineEngine.cancelWarmup()
            val picked = tracks[index]
            if (autoplayEnabled.value) {
                playbackRepository.playFrom(listOf(picked), 0, SOURCE)
            } else {
                playbackRepository.playFrom(tracks, index, SOURCE)
            }
            viewModelScope.launch { appPreferences.addRecentSearchTrack(picked) }
        }

        fun rememberPick(track: Track) {
            viewModelScope.launch { appPreferences.addRecentSearchTrack(track) }
        }

        fun clearRecentSearches() {
            viewModelScope.launch {
                notices.confirm("Search history cleared") { appPreferences.clearRecentSearchTracks() }
            }
        }

        fun onPlayRecent(
            tracks: List<Track>,
            index: Int,
        ) = onPlay(tracks, index)

        fun openPlaylist(item: HomeItem.Collection) {
            openJob?.cancel()
            if (item.browseId.startsWith(UnifiedSearchMerger.LOCAL_PLAYLIST_PREFIX)) {
                val id = item.browseId.removePrefix(UnifiedSearchMerger.LOCAL_PLAYLIST_PREFIX)
                playlistRepository?.let { repo ->
                    openJob =
                        viewModelScope.launch {
                            val tracks =
                                runCatching { repo.getSongsForPlaylistAsFlow(id).first() }.getOrDefault(emptyList())
                            _opened.value = OpenedCollection(item, tracks = tracks, title = item.title)
                        }
                }
            } else {
                homeFeedRepository?.let { repo ->
                    openJob =
                        _opened.loadCollection(viewModelScope, repo, network, item) {
                            streamResolver?.warmTracks(it, WARM_RECENT_COUNT)
                        }
                }
            }
        }

        fun closePlaylist() {
            openJob?.cancel()
            _opened.value = null
        }

        fun playCollection(
            tracks: List<Track>,
            index: Int,
            source: String,
        ) {
            if (tracks.isNotEmpty()) playbackRepository.playFrom(tracks, index, source)
        }

        fun saveCollection(
            name: String,
            tracks: List<Track>,
        ) {
            val repo = playlistRepository ?: return
            viewModelScope.launch { notices.addSongs(repo, tracks, newName = name) }
        }

        private fun buildUnifiedState(
            query: String,
            local: LocalTrackSnapshot,
            online: OnlineTrackSnapshot,
        ): SearchUiState {
            if (query.length < SEARCH_MIN_QUERY_LENGTH) return SearchUiState.Idle
            val localMatches = if (local.query == query) local.tracks else emptyList()
            val localReady = local.query == query && local.done
            val onlineMatchesQuery = online.query == query
            val onlineTracks = if (onlineMatchesQuery) online.tracks else emptyList()
            val onlineLoading = onlineEngine.hasProvider && (!onlineMatchesQuery || online.loading)
            val onlineError = if (onlineMatchesQuery) online.error else null

            val merged = UnifiedSearchMerger.mergeTracks(query, localMatches, onlineTracks)
            return when {
                merged.isNotEmpty() ->
                    SearchUiState.Success(
                        tracks = merged,
                        onlineLoading = onlineLoading,
                        onlineError = onlineError,
                    )
                onlineLoading || !localReady -> SearchUiState.Loading
                onlineError != null -> SearchUiState.Error(onlineError)
                else -> SearchUiState.Success(emptyList())
            }
        }

        private companion object {
            const val SOURCE = "Search"
            const val WARM_RECENT_COUNT = 5
        }
    }
