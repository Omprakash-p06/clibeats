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
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Separate Online and Local search backed by independent engines ([LocalSearchEngine],
 * [OnlineSearchEngine], [OnlinePlaylistSearchEngine]). Only the active source runs requests,
 * keeping Local searches 100% offline and avoiding unnecessary online API calls.
 */
@Suppress("LongParameterList")
@HiltViewModel
class SearchViewModel
    @Inject
    constructor(
        private val providerRegistry: ProviderRegistry,
        private val appPreferences: AppPreferences,
        private val playbackRepository: PlaybackRepository,
        @Suppress("UnusedPrivateProperty") private val streamResolver: StreamResolver? = null,
        private val homeFeedRepository: HomeFeedRepository? = null,
        private val playlistRepository: PlaylistRepository? = null,
        private val notices: Notices = Notices(),
        private val network: NetworkMonitor? = null,
    ) : ViewModel() {
        private val _query = MutableStateFlow("")
        val query: StateFlow<String> = _query.asStateFlow()

        val providers: List<MusicProvider> = providerRegistry.providers

        private val _activeProviderId = MutableStateFlow(ProviderRegistry.DEFAULT_PROVIDER_ID)
        val activeProviderId: StateFlow<String> = _activeProviderId.asStateFlow()

        /** Online provider to return to when toggling back from Local. */
        private var lastOnlineProviderId = ProviderRegistry.DEFAULT_PROVIDER_ID

        val activeProviderName: StateFlow<String> =
            activeProviderId
                .map { id -> providerRegistry.getProvider(id)?.displayName ?: id }
                .stateIn(
                    scope = viewModelScope,
                    started = SharingStarted.Eagerly,
                    initialValue =
                        providerRegistry.getProvider(ProviderRegistry.DEFAULT_PROVIDER_ID)?.displayName
                            ?: ProviderRegistry.DEFAULT_PROVIDER_ID,
                )

        private val _playlistsExpanded = MutableStateFlow(false)

        /** Collapsed by default for each new online query; preserved when returning from an opened playlist. */
        val playlistsExpanded: StateFlow<Boolean> = _playlistsExpanded.asStateFlow()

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
            combine(_query, activeProviderId, localEngine.state, onlineEngine.state) { raw, providerId, local, online ->
                buildSourceState(raw.trim(), providerId, local, online)
            }.stateIn(
                scope = viewModelScope,
                started = SharingStarted.Eagerly,
                initialValue = SearchUiState.Idle,
            )

        private val trimmedQueryFlow: Flow<String> =
            _query.map { it.trim() }.distinctUntilChanged()

        /** Matching online playlists (Online mode only, collapsed by default). */
        val playlistResults: StateFlow<List<HomeItem.Collection>> =
            combine(trimmedQueryFlow, activeProviderId, playlistEngine.state) { q, providerId, online ->
                if (q.length < SEARCH_MIN_QUERY_LENGTH || providerId == UnifiedSearchMerger.LOCAL_PROVIDER_ID) {
                    emptyList()
                } else if (online.query == q) {
                    online.playlists.distinctBy { it.browseId }
                } else {
                    emptyList()
                }
            }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), emptyList())

        val recentSearches: StateFlow<List<Track>> =
            appPreferences.recentSearchTracks
                .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), emptyList())

        private val _opened = MutableStateFlow<OpenedCollection?>(null)
        val opened: StateFlow<OpenedCollection?> = _opened.asStateFlow()
        private var openJob: Job? = null

        init {
            @Suppress("UNNECESSARY_SAFE_CALL")
            appPreferences.activeProviderId?.let { savedFlow ->
                viewModelScope.launch {
                    savedFlow.filterNotNull().distinctUntilChanged().collect { saved ->
                        if (saved != _activeProviderId.value) {
                            applyProvider(saved, persist = false)
                        }
                    }
                }
            }
            network?.connections?.let { connections ->
                viewModelScope.launch {
                    connections.drop(1).collect {
                        if (!isLocalActive()) {
                            onlineEngine.recoverIfIncomplete()
                            retryPlaylists()
                        }
                    }
                }
            }
        }

        fun setActiveProvider(id: String) {
            if (id == _activeProviderId.value) return
            applyProvider(id, persist = true)
        }

        /** Tapping the Search tab again toggles Online <-> Local. */
        fun toggleSource() {
            val current = _activeProviderId.value
            if (current == UnifiedSearchMerger.LOCAL_PROVIDER_ID) {
                setActiveProvider(lastOnlineProviderId)
            } else {
                lastOnlineProviderId = current
                setActiveProvider(UnifiedSearchMerger.LOCAL_PROVIDER_ID)
            }
        }

        fun togglePlaylistsExpanded() {
            if (isLocalActive() || lastTrimmedQuery.length < SEARCH_MIN_QUERY_LENGTH) return
            _playlistsExpanded.value = !_playlistsExpanded.value
            if (!_playlistsExpanded.value) {
                if (!playlistEngine.state.value.completed) playlistEngine.clear()
            } else if (playlistEngine.state.value.query != lastTrimmedQuery) {
                playlistEngine.search(lastTrimmedQuery, debounceMs = 0L)
            }
        }

        fun retryPlaylists() {
            if (!isLocalActive() && _playlistsExpanded.value) playlistEngine.recoverIfIncomplete()
        }

        fun onQueryChange(query: String) {
            val trimmed = query.trim()
            val queryChanged = trimmed != lastTrimmedQuery
            _query.value = query
            if (!queryChanged) return
            lastTrimmedQuery = trimmed
            _playlistsExpanded.value = false
            playlistEngine.clear()
            dispatchActiveSearch(trimmed, debounceOnlineMs = ONLINE_SEARCH_DEBOUNCE_MS)
        }

        fun clearQuery() {
            lastTrimmedQuery = ""
            _playlistsExpanded.value = false
            _query.value = ""
            localEngine.clear()
            onlineEngine.clear()
            playlistEngine.clear()
        }

        /** Immediately dispatches the current query without waiting for the online debounce timer. */
        fun submitSearch() {
            if (lastTrimmedQuery.length < SEARCH_MIN_QUERY_LENGTH) return
            if (isLocalActive()) {
                localEngine.search(lastTrimmedQuery)
            } else {
                val current = onlineEngine.state.value
                if (current.query != lastTrimmedQuery || !current.completed) {
                    onlineEngine.search(lastTrimmedQuery, debounceMs = 0L)
                }
            }
        }

        /** Retries the currently active source with the current query. */
        fun retrySearch() {
            if (lastTrimmedQuery.length < SEARCH_MIN_QUERY_LENGTH) return
            if (isLocalActive()) {
                localEngine.search(lastTrimmedQuery)
            } else {
                onlineEngine.retry()
                retryPlaylists()
            }
        }

        /** Plays the tapped result with the rest queued after it when autoplay is off. */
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

        fun removeRecentSearch(trackId: String) {
            viewModelScope.launch {
                notices.confirm("Removed from recent searches") {
                    appPreferences.removeRecentSearchTrack(trackId)
                }
            }
        }

        fun onPlayRecent(
            tracks: List<Track>,
            index: Int,
        ) = onPlay(tracks, index)

        fun openPlaylist(item: HomeItem.Collection) {
            openJob?.cancel()
            homeFeedRepository?.let { repo ->
                openJob =
                    _opened.loadCollection(viewModelScope, repo, network, item) {
                        // Avoid speculative multi-track /player warmups to prevent carrier-IP rate limits.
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

        private fun isLocalActive(): Boolean = _activeProviderId.value == UnifiedSearchMerger.LOCAL_PROVIDER_ID

        private fun applyProvider(
            id: String,
            persist: Boolean,
        ) {
            if (id != UnifiedSearchMerger.LOCAL_PROVIDER_ID) lastOnlineProviderId = id
            _activeProviderId.value = id
            if (persist) {
                viewModelScope.launch { appPreferences.setActiveProviderId(id) }
            }
            _playlistsExpanded.value = false
            playlistEngine.clear()
            if (lastTrimmedQuery.length >= SEARCH_MIN_QUERY_LENGTH) {
                dispatchActiveSearch(lastTrimmedQuery, debounceOnlineMs = 0L)
            } else {
                localEngine.clear()
                onlineEngine.clear()
            }
        }

        private fun dispatchActiveSearch(
            trimmed: String,
            debounceOnlineMs: Long,
        ) {
            if (isLocalActive()) {
                onlineEngine.clear()
                localEngine.search(trimmed)
            } else {
                localEngine.clear()
                onlineEngine.search(trimmed, debounceMs = debounceOnlineMs)
            }
        }

        private fun buildSourceState(
            query: String,
            providerId: String,
            local: LocalTrackSnapshot,
            online: OnlineTrackSnapshot,
        ): SearchUiState {
            if (query.length < SEARCH_MIN_QUERY_LENGTH) return SearchUiState.Idle
            return if (providerId == UnifiedSearchMerger.LOCAL_PROVIDER_ID) {
                when {
                    local.query != query || !local.done -> SearchUiState.Loading
                    local.error != null -> SearchUiState.Error(local.error)
                    else ->
                        SearchUiState.Success(
                            UnifiedSearchMerger.rankLocalTracks(query, local.tracks)
                                .distinctBy(UnifiedSearchMerger::stableTrackKey),
                        )
                }
            } else {
                when {
                    !onlineEngine.hasProvider -> SearchUiState.Success(emptyList())
                    online.query != query || online.loading -> SearchUiState.Loading
                    online.error != null -> SearchUiState.Error(online.error)
                    else ->
                        SearchUiState.Success(
                            online.tracks.distinctBy(UnifiedSearchMerger::stableTrackKey),
                        )
                }
            }
        }

        private companion object {
            const val SOURCE = "Search"
        }
    }
