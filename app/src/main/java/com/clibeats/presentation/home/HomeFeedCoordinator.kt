@file:Suppress("ForbiddenImport", "LargeClass", "TooManyFunctions")

package com.clibeats.presentation.home

import com.clibeats.data.home.HomeFeedRepository
import com.clibeats.data.home.HomeLanguage
import com.clibeats.data.home.LocalHome
import com.clibeats.data.home.LocalHomeRepository
import com.clibeats.data.network.NetworkMonitor
import com.clibeats.domain.model.ExploreSection
import com.clibeats.domain.model.HomeFeed
import com.clibeats.domain.model.HomeItem
import com.clibeats.domain.model.HomeMood
import com.clibeats.domain.model.HomeShelf
import com.clibeats.domain.model.Track
import com.clibeats.domain.provider.MusicProvider
import com.clibeats.domain.provider.ProviderRegistry
import com.clibeats.domain.provider.ProviderResult
import com.clibeats.domain.repository.HistoryRepository
import com.clibeats.playback.StreamResolver
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Coordinates home feed loading, caching, retry, local fallback, Explore recommendations, and collection preview state.
 */
@Suppress("LongParameterList")
internal class HomeFeedCoordinator(
    private val providerRegistry: ProviderRegistry,
    private val networkMonitor: NetworkMonitor,
    @Suppress("UnusedPrivateProperty") private val streamResolver: StreamResolver? = null,
    private val homeFeedRepository: HomeFeedRepository? = null,
    private val localHomeRepository: LocalHomeRepository? = null,
    private val historyRepository: HistoryRepository? = null,
) {
    private val trendingCache = mutableMapOf<String, List<Track>>()
    private val feedCache = mutableMapOf<String, HomeFeed>()
    private var yourCollections: Map<String, List<Track>> = emptyMap()
    private var yourShelves: List<HomeShelf> = emptyList()
    private var exploreCollections: Map<String, List<Track>> = emptyMap()
    private var lastOnlineHome: LocalHome? = null
    private var lastLanguages: Set<HomeLanguage> = emptySet()
    private var yourReshuffles = 0
    private var localReshuffles = 0
    private var loadJob: Job? = null
    private var feedJob: Job? = null
    private var exploreJob: Job? = null
    private var localJob: Job? = null
    private var libraryWatch: Job? = null
    private var openJob: Job? = null

    private val _uiState = MutableStateFlow<HomeUiState>(HomeUiState.Loading)
    val uiState: StateFlow<HomeUiState> = _uiState.asStateFlow()
    private val _isRefreshing = MutableStateFlow(false)
    val isRefreshing: StateFlow<Boolean> = _isRefreshing.asStateFlow()
    private val _feed = MutableStateFlow<FeedState?>(null)
    val feed: StateFlow<FeedState?> = _feed.asStateFlow()
    private val _explore = MutableStateFlow(ExploreSection())
    val explore: StateFlow<ExploreSection> = _explore.asStateFlow()
    private val _selectedMood = MutableStateFlow<HomeMood?>(null)
    val selectedMood: StateFlow<HomeMood?> = _selectedMood.asStateFlow()
    private val _moods = MutableStateFlow<List<HomeMood>>(emptyList())
    val moods: StateFlow<List<HomeMood>> = _moods.asStateFlow()
    private val _local = MutableStateFlow<LocalHome?>(null)
    val local: StateFlow<LocalHome?> = _local.asStateFlow()
    private val _opened = MutableStateFlow<OpenedCollection?>(null)
    val opened: StateFlow<OpenedCollection?> = _opened.asStateFlow()

    fun clearLocal() {
        _local.value = null
    }

    fun clearFeed() {
        exploreJob?.cancel()
        _explore.value = ExploreSection()
        _feed.value = null
    }

    /** Recovers a failed or stalled Home feed / mood on validated network handoff without reloading loaded feeds. */
    fun recoverIfIncomplete(
        scope: CoroutineScope,
        languages: Set<HomeLanguage>,
    ) {
        val failedOrStuck =
            _feed.value is FeedState.MoodFailed ||
                _uiState.value is HomeUiState.Error ||
                (_feed.value == null && _uiState.value is HomeUiState.Loading)
        if (!failedOrStuck) return
        if (homeFeedRepository != null) {
            showFeed(scope, languages, force = false)
        } else {
            showTrending(scope, YOUTUBE_ID, force = false)
        }
    }

    fun toggleMood(
        scope: CoroutineScope,
        mood: HomeMood,
        languages: Set<HomeLanguage>,
    ) {
        _selectedMood.value = if (_selectedMood.value == mood) null else mood
        showFeed(scope, languages, force = false)
    }

    fun showFeed(
        scope: CoroutineScope,
        languages: Set<HomeLanguage>,
        force: Boolean,
    ) {
        if (homeFeedRepository == null) return
        localJob?.cancel()
        lastLanguages = languages
        val params = _selectedMood.value?.params
        val key = "${params.orEmpty()}|${languages.map { it.name }.sorted().joinToString(",")}"
        feedJob?.cancel()
        val cached = feedCache[key]
        if (cached != null && !force) {
            _isRefreshing.value = false
            _feed.value = FeedState.Loaded(cached)
            if (params == null && _explore.value.isEmpty) {
                refreshExploreSection(scope, cached, languages, forceRefresh = false)
            }
            return
        }
        val keepShown = force && _feed.value is FeedState.Loaded
        feedJob =
            scope.launch {
                if (keepShown) _isRefreshing.value = true else _feed.value = FeedState.Loading
                val result = loadOnlineFeed(params, languages, force)
                _isRefreshing.value = false
                applyOnlineFeedResult(scope, result, key, params, keepShown, languages, force)
            }
    }

    fun showLocal(
        scope: CoroutineScope,
        reshuffle: Boolean,
        isShowingLocal: () -> Boolean,
    ) {
        val repo = localHomeRepository ?: return
        feedJob?.cancel()
        exploreJob?.cancel()
        _explore.value = ExploreSection()
        loadJob?.cancel()
        localJob?.cancel()
        val keepShown = _feed.value is FeedState.Loaded && _local.value != null
        localJob =
            scope.launch {
                if (keepShown) _isRefreshing.value = true else _feed.value = FeedState.Loading
                if (reshuffle) localReshuffles++
                val page = runCatching { repo.build(localReshuffles) }.getOrNull()
                _isRefreshing.value = false
                if (page == null) {
                    _feed.value = null
                    _local.value = null
                    showTrending(scope, LOCAL_ID, force = true)
                } else {
                    _local.value = page
                    _feed.value = FeedState.Loaded(HomeFeed(moods = emptyList(), shelves = page.shelves))
                }
            }
        if (libraryWatch == null) {
            libraryWatch =
                scope.launch {
                    repo.libraryChanges().drop(1).collect {
                        if (isShowingLocal()) showLocal(scope, reshuffle = false, isShowingLocal)
                    }
                }
        }
    }

    fun showTrending(
        scope: CoroutineScope,
        providerId: String,
        force: Boolean,
    ) {
        val cached = trendingCache[providerId]
        loadJob?.cancel()
        if (cached != null && !force) {
            _isRefreshing.value = false
            _uiState.value = HomeUiState.Success(cached)
            return
        }
        val keepShown = force && _uiState.value is HomeUiState.Success
        loadJob =
            scope.launch {
                if (keepShown) _isRefreshing.value = true else _uiState.value = HomeUiState.Loading
                val provider = providerRegistry.getProvider(providerId) ?: providerRegistry.defaultProvider()
                when (val result = loadTrendingWithRetry(provider, networkMonitor)) {
                    is ProviderResult.Success -> {
                        if (providerId != LOCAL_ID) trendingCache[providerId] = result.data
                        _uiState.value = HomeUiState.Success(result.data)
                    }
                    is ProviderResult.Error -> if (!keepShown) _uiState.value = HomeUiState.Error(result.message)
                    is ProviderResult.Loading -> Unit
                }
                _isRefreshing.value = false
            }
    }

    fun invalidateCacheForAuthChange() {
        feedCache.clear()
        trendingCache.clear()
        exploreCollections = emptyMap()
        _explore.value = ExploreSection()
    }

    /** Recomputes dynamic Explore mixes when the user plays a new online song. */
    fun refreshExploreForLatestPlay(
        scope: CoroutineScope,
        languages: Set<HomeLanguage>,
    ) {
        val loaded = _feed.value as? FeedState.Loaded ?: return
        if (_selectedMood.value != null) return
        refreshExploreSection(scope, loaded.feed, languages, forceRefresh = false)
    }

    fun openCollection(
        scope: CoroutineScope,
        item: HomeItem.Collection,
    ) {
        val localTracks =
            _local.value?.collections?.get(item.browseId)
                ?: exploreCollections[item.browseId]
                ?: yourCollections[item.browseId]
        val repo = homeFeedRepository
        openJob?.cancel()
        if (localTracks != null) {
            _opened.value = OpenedCollection(item, tracks = localTracks)
        } else if (repo != null) {
            openJob =
                _opened.loadCollection(scope, repo, networkMonitor, item) {
                    // Avoid speculative multi-track /player warmups to prevent carrier-IP rate limits.
                }
        }
    }

    fun closeCollection() {
        openJob?.cancel()
        _opened.value = null
    }

    suspend fun rebuildYourRows(
        scope: CoroutineScope,
        applyToVisible: Boolean,
    ) {
        val repo = localHomeRepository
        val page = if (repo != null) runCatching { repo.buildOnline(yourReshuffles) }.getOrNull() else null
        page?.let { updated ->
            lastOnlineHome = updated
            val old = yourShelves.toSet()

            fun swap(feed: HomeFeed) = feed.copy(shelves = feed.shelves.filterNot { it in old } + updated.shelves)
            yourCollections = updated.collections
            yourShelves = updated.shelves
            feedCache.replaceAll { key, feed -> if (key.startsWith("|")) swap(feed) else feed }
            val loaded = _feed.value as? FeedState.Loaded
            if (applyToVisible && _selectedMood.value == null && loaded != null) {
                val swapped = swap(loaded.feed)
                _feed.value = FeedState.Loaded(swapped)
                refreshExploreSection(scope, swapped, lastLanguages, forceRefresh = false)
            }
        }
    }

    private fun refreshExploreSection(
        scope: CoroutineScope,
        loadedFeed: HomeFeed,
        languages: Set<HomeLanguage>,
        forceRefresh: Boolean,
    ) {
        val repo = homeFeedRepository ?: return
        exploreJob?.cancel()
        exploreJob =
            scope.launch {
                val built =
                    runCatching {
                        ExploreSectionBuilder.build(
                            homeFeedRepository = repo,
                            historyRepository = historyRepository,
                            loadedFeed = loadedFeed,
                            onlineHome = lastOnlineHome,
                            languages = languages,
                            reshuffle = yourReshuffles,
                            forceRefresh = forceRefresh,
                        )
                    }.getOrNull() ?: return@launch
                exploreCollections = built.collections
                _explore.value = built.section
            }
    }

    private suspend fun applyOnlineFeedResult(
        scope: CoroutineScope,
        result: HomeFeed?,
        key: String,
        params: String?,
        keepShown: Boolean,
        languages: Set<HomeLanguage>,
        force: Boolean,
    ) {
        when {
            result != null -> {
                if (params == null && result.moods.isNotEmpty()) _moods.value = result.moods
                feedCache[key] = result
                _feed.value = FeedState.Loaded(result)
                if (params == null) {
                    refreshExploreSection(scope, result, languages, forceRefresh = force)
                }
            }
            keepShown -> Unit
            params != null -> _feed.value = FeedState.MoodFailed
            else -> {
                _feed.value = null
                showTrending(scope, YOUTUBE_ID, force = false)
            }
        }
    }

    private suspend fun loadOnlineFeed(
        params: String?,
        languages: Set<HomeLanguage>,
        force: Boolean,
    ): HomeFeed? {
        val repo = homeFeedRepository
        val localRepo = localHomeRepository
        var feed = repo?.feed(params, languages, refresh = force)
        if (repo != null && feed == null && !networkMonitor.isOnline.value) {
            withTimeoutOrNull(NETWORK_WAIT_MS) { networkMonitor.isOnline.first { it } }
            feed = repo.feed(params, languages)
        }
        return if (feed != null && params == null && localRepo != null) {
            if (force) yourReshuffles++
            val page = runCatching { localRepo.buildOnline(yourReshuffles) }.getOrNull()
            if (page != null) {
                lastOnlineHome = page
                yourCollections = page.collections
                yourShelves = page.shelves
                feed.copy(shelves = feed.shelves + page.shelves)
            } else {
                feed
            }
        } else {
            feed
        }
    }

    companion object {
        internal const val TRENDING_LIMIT = 25
        internal const val TRENDING_RETRIES = 2
        internal const val RETRY_DELAY_MS = 1_500L
        internal const val NETWORK_WAIT_MS = 15_000L
        private const val LOCAL_ID = "local"
        private const val YOUTUBE_ID = "youtube_music"
    }
}

private suspend fun loadTrendingWithRetry(
    provider: MusicProvider,
    networkMonitor: NetworkMonitor,
): ProviderResult<List<Track>> {
    var result = provider.trending(HomeFeedCoordinator.TRENDING_LIMIT)
    var attempt = 0
    while (result is ProviderResult.Error && attempt < HomeFeedCoordinator.TRENDING_RETRIES) {
        attempt++
        if (!networkMonitor.isOnline.value) {
            withTimeoutOrNull(HomeFeedCoordinator.NETWORK_WAIT_MS) { networkMonitor.isOnline.first { it } }
        } else {
            delay(HomeFeedCoordinator.RETRY_DELAY_MS * attempt)
        }
        result = provider.trending(HomeFeedCoordinator.TRENDING_LIMIT)
    }
    return result
}
