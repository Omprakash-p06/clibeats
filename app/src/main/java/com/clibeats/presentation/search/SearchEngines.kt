@file:Suppress("ForbiddenImport")

package com.clibeats.presentation.search

import com.clibeats.data.home.HomeFeedRepository
import com.clibeats.domain.model.HomeItem
import com.clibeats.domain.model.Track
import com.clibeats.domain.provider.MusicProvider
import com.clibeats.domain.provider.ProviderResult
import com.clibeats.playback.StreamResolver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

internal const val SEARCH_MIN_QUERY_LENGTH = 2
internal const val ONLINE_SEARCH_DEBOUNCE_MS = 300L
internal const val ONLINE_PLAYLIST_DEBOUNCE_MS = 380L
private const val ONLINE_SEARCH_TIMEOUT_MS = 20_000L
private const val WARMUP_SETTLE_MS = 900L
private const val WARM_TRACKS_COUNT = 3
private const val WARM_PREBUFFER_COUNT = 1

internal data class LocalTrackSnapshot(
    val query: String = "",
    val tracks: List<Track> = emptyList(),
    val done: Boolean = true,
    val error: String? = null,
)

internal data class OnlineTrackSnapshot(
    val query: String = "",
    val tracks: List<Track> = emptyList(),
    val loading: Boolean = false,
    val completed: Boolean = false,
    val error: String? = null,
)

internal data class OnlinePlaylistSnapshot(
    val query: String = "",
    val playlists: List<HomeItem.Collection> = emptyList(),
    val failed: Boolean = false,
    val completed: Boolean = false,
)

/** Independent local search engine: runs immediately, offline-capable, isolated from online failures/retries. */
internal class LocalSearchEngine(
    private val scope: CoroutineScope,
    private val localProvider: MusicProvider?,
) {
    private val _state = MutableStateFlow(LocalTrackSnapshot())
    val state: StateFlow<LocalTrackSnapshot> = _state.asStateFlow()
    private var activeQuery: String = ""
    private var job: Job? = null

    fun search(query: String) {
        activeQuery = query
        job?.cancel()
        val provider = localProvider
        if (query.length < SEARCH_MIN_QUERY_LENGTH || provider == null) {
            _state.value = LocalTrackSnapshot(query = query, tracks = emptyList(), done = true)
            return
        }
        _state.value = LocalTrackSnapshot(query = query, tracks = emptyList(), done = false)
        job =
            scope.launch {
                val outcome =
                    runCatching { provider.search(query) }
                        .onFailure { if (it is CancellationException) throw it }
                        .getOrElse { e -> ProviderResult.Error(e.message ?: "Local search failed", e) }
                if (activeQuery != query) return@launch
                _state.value =
                    when (outcome) {
                        is ProviderResult.Success ->
                            LocalTrackSnapshot(query = query, tracks = outcome.data, done = true)
                        is ProviderResult.Error ->
                            LocalTrackSnapshot(
                                query = query,
                                tracks = emptyList(),
                                done = true,
                                error = outcome.message,
                            )
                        is ProviderResult.Loading ->
                            LocalTrackSnapshot(query = query, tracks = emptyList(), done = false)
                    }
            }
    }

    fun clear() {
        activeQuery = ""
        job?.cancel()
        _state.value = LocalTrackSnapshot()
    }
}

/**
 * Independent online song search engine: debounced, HTTP-cancellable on query change, genuinely
 * retried on explicit Retry even with unchanged query, and automatically recovered on validated
 * network handoffs without interfering with local results.
 */
internal class OnlineSearchEngine(
    private val scope: CoroutineScope,
    private val onlineProvider: MusicProvider?,
    private val streamResolver: StreamResolver?,
) {
    private val _state = MutableStateFlow(OnlineTrackSnapshot())
    val state: StateFlow<OnlineTrackSnapshot> = _state.asStateFlow()
    val hasProvider: Boolean get() = onlineProvider != null

    private var activeQuery: String = ""
    private var searchJob: Job? = null
    private var warmupJob: Job? = null

    fun search(
        query: String,
        debounceMs: Long = ONLINE_SEARCH_DEBOUNCE_MS,
        isManualRetry: Boolean = false,
    ) {
        activeQuery = query
        searchJob?.cancel()
        warmupJob?.cancel()
        val provider = onlineProvider
        if (query.length < SEARCH_MIN_QUERY_LENGTH || provider == null) {
            _state.value = OnlineTrackSnapshot(query = query, completed = true)
            return
        }
        _state.value = OnlineTrackSnapshot(query = query, loading = true, completed = false)
        searchJob =
            scope.launch {
                if (debounceMs > 0L) delay(debounceMs)
                if (activeQuery != query) return@launch
                val result =
                    runCatching { withTimeoutOrNull(ONLINE_SEARCH_TIMEOUT_MS) { provider.search(query) } }
                        .onFailure { if (it is CancellationException) throw it }
                        .getOrElse { e -> ProviderResult.Error(e.message ?: "Online search failed", e) }
                if (activeQuery != query) return@launch
                applyResult(query, result, isManualRetry)
            }
    }

    fun retry() {
        val q = activeQuery
        if (q.length < SEARCH_MIN_QUERY_LENGTH) return
        // The provider coordinates session refresh on rejection. Retrying a 429/5xx needs no reset.
        search(q, debounceMs = 0L, isManualRetry = true)
    }

    fun recoverIfIncomplete() {
        val q = activeQuery
        if (q.length < SEARCH_MIN_QUERY_LENGTH || onlineProvider == null) return
        val current = _state.value
        if (current.query != q || !current.completed) {
            search(q, debounceMs = 0L, isManualRetry = false)
        }
    }

    fun cancelWarmup() {
        warmupJob?.cancel()
    }

    fun clear() {
        activeQuery = ""
        searchJob?.cancel()
        warmupJob?.cancel()
        _state.value = OnlineTrackSnapshot()
    }

    private fun applyResult(
        query: String,
        result: ProviderResult<List<Track>>?,
        isManualRetry: Boolean,
    ) {
        when (result) {
            is ProviderResult.Success -> {
                _state.value =
                    OnlineTrackSnapshot(
                        query = query,
                        tracks = result.data,
                        loading = false,
                        completed = true,
                        error = null,
                    )
                scheduleSettledWarmup(query, result.data)
            }
            is ProviderResult.Error -> {
                _state.value =
                    OnlineTrackSnapshot(
                        query = query,
                        tracks = emptyList(),
                        loading = false,
                        completed = false,
                        error = result.message.ifBlank { "Online search unavailable" },
                    )
            }
            null -> {
                _state.value =
                    OnlineTrackSnapshot(
                        query = query,
                        tracks = emptyList(),
                        loading = false,
                        completed = false,
                        error = if (isManualRetry) "Online search timed out" else "Search timed out",
                    )
            }
            is ProviderResult.Loading -> Unit
        }
    }

    private fun scheduleSettledWarmup(
        query: String,
        tracks: List<Track>,
    ) {
        val resolver = streamResolver ?: return
        if (tracks.isEmpty()) return
        warmupJob?.cancel()
        warmupJob =
            scope.launch {
                delay(WARMUP_SETTLE_MS)
                if (activeQuery != query) return@launch
                resolver.warmTracks(tracks, count = WARM_TRACKS_COUNT, prebufferCount = WARM_PREBUFFER_COUNT)
            }
    }
}

/** Independent online playlist search engine: started on expansion, never blocks or cancels song search. */
internal class OnlinePlaylistSearchEngine(
    private val scope: CoroutineScope,
    private val homeFeedRepository: HomeFeedRepository?,
) {
    private val _state = MutableStateFlow(OnlinePlaylistSnapshot())
    val state: StateFlow<OnlinePlaylistSnapshot> = _state.asStateFlow()

    private var activeQuery: String = ""
    private var job: Job? = null

    fun search(
        query: String,
        debounceMs: Long = ONLINE_PLAYLIST_DEBOUNCE_MS,
    ) {
        activeQuery = query
        job?.cancel()
        val repo = homeFeedRepository
        if (query.length < SEARCH_MIN_QUERY_LENGTH || repo == null) {
            _state.value = OnlinePlaylistSnapshot(query = query, completed = true)
            return
        }
        _state.value = OnlinePlaylistSnapshot(query = query, completed = false)
        job =
            scope.launch {
                if (debounceMs > 0L) delay(debounceMs)
                if (activeQuery != query) return@launch
                val found =
                    runCatching { withTimeoutOrNull(ONLINE_SEARCH_TIMEOUT_MS) { repo.searchPlaylists(query) } }
                        .onFailure { if (it is CancellationException) throw it }
                        .getOrNull()
                if (activeQuery != query) return@launch
                if (found != null) {
                    _state.value = OnlinePlaylistSnapshot(query = query, playlists = found, completed = true)
                } else {
                    _state.value = OnlinePlaylistSnapshot(query = query, failed = true)
                }
            }
    }

    fun recoverIfIncomplete() {
        val q = activeQuery
        if (q.length < SEARCH_MIN_QUERY_LENGTH || homeFeedRepository == null) return
        val current = _state.value
        if (current.query != q || !current.completed) {
            search(q, debounceMs = 0L)
        }
    }

    fun clear() {
        activeQuery = ""
        job?.cancel()
        _state.value = OnlinePlaylistSnapshot()
    }
}
