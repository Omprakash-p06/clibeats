@file:Suppress("ForbiddenImport", "ReturnCount", "TooManyFunctions", "LargeClass")

package com.clibeats.data.home

import android.content.Context
import com.clibeats.data.auth.YouTubeAuthStore
import com.clibeats.data.importer.PlaylistImporter
import com.clibeats.data.importer.SpotifyPlaylist
import com.clibeats.data.link.LinkResolver
import com.clibeats.data.provider.YouTubeMusicProvider
import com.clibeats.data.provider.api.InnerTubeApi
import com.clibeats.data.provider.dto.BrowseRequest
import com.clibeats.data.provider.dto.UserLocale
import com.clibeats.data.provider.mapper.feedContinuation
import com.clibeats.data.provider.mapper.genreButtons
import com.clibeats.data.provider.mapper.homeMoods
import com.clibeats.data.provider.mapper.homeShelves
import com.clibeats.domain.model.CollectionKind
import com.clibeats.domain.model.HomeFeed
import com.clibeats.domain.model.HomeItem
import com.clibeats.domain.model.HomeShelf
import com.clibeats.domain.model.Track
import com.clibeats.domain.provider.ProviderResult
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.jsonArray
import java.io.File
import java.time.LocalDate
import javax.inject.Inject
import javax.inject.Singleton

/** Songs of a Spotify chart found on YouTube Music so far, in chart order; [done] once every song was tried. */
data class ChartProgress(
    val tracks: List<Track>,
    val tried: Int,
    val total: Int,
    val done: Boolean,
)

/** Live discovery pieces pulled from YouTube Music's Explore and New Releases hubs. */
data class ExploreDiscovery(
    val newReleaseTracks: List<Track> = emptyList(),
    val newReleaseCollections: List<HomeItem.Collection> = emptyList(),
    val exploreArtists: List<HomeItem.Collection> = emptyList(),
)

/**
 * The online Home / Explore feed:
 * - Lean anonymous mode (when not signed in): minimizes YouTube API bursts on shared mobile carrier
 *   IPs by limiting continuations/languages, serving YouTube charts only (zero 50-song Spotify search
 *   storms), and loading New Releases lazily on tap.
 * - Signed-in mode: full personalized YouTube Music Home, YouTube charts first followed by gently
 *   paced daily-cached Spotify Top 50 charts, and richer Explore discovery.
 */
@Singleton
class HomeFeedRepository
    @Inject
    constructor(
        @Suppress("UnusedPrivateProperty") private val api: InnerTubeApi,
        private val youTube: YouTubeMusicProvider,
        private val linkResolver: LinkResolver,
        private val importer: PlaylistImporter,
        @ApplicationContext private val context: Context,
        private val authStore: YouTubeAuthStore? = null,
    ) {
        private val json = Json { ignoreUnknownKeys = true }
        private val cacheFile: File get() = File(context.filesDir, CACHE_FILE)

        val isSignedIn: Boolean get() = authStore?.isSignedIn == true

        /** The playlists on the Home page shown last (Search puts matching ones first). */
        @Volatile private var lastHomePlaylists: List<HomeItem.Collection> = emptyList()

        /** Genre name -> (browseId, params), read once per app run. */
        @Volatile private var genres: Map<String, Pair<String, String>>? = null

        /** Durable per-calendar-day store in noBackupFilesDir so Android never evicts today's resolved charts. */
        private val daily by lazy { DailyCollections(File(context.noBackupFilesDir, "home_collections")) }

        /** Clears the cached Home page snapshot (e.g. when signing in or signing out of YouTube Music). */
        fun clearDayCache() {
            runCatching { pageFile.delete() }
            runCatching { cacheFile.delete() }
        }

        /**
         * The page, filtered to a mood when [moodParams] is set (then only the mood's rows, filtered by
         * language). Falls back to the copy on disk when YouTube Music can't be reached; null when there's
         * nothing to show.
         */
        @Suppress("CyclomaticComplexMethod")
        suspend fun feed(
            moodParams: String? = null,
            languages: Set<HomeLanguage> = emptySet(),
            /** Refresh: reloads shelves and Trending fresh while keeping daily-resolved charts cached. */
            refresh: Boolean = false,
        ): HomeFeed? =
            withContext(Dispatchers.IO) {
                val signedIn = isSignedIn
                val authScope = if (signedIn) "auth" else "anon"
                val pageKey = "$PAGE_CACHE_VERSION|$authScope|" + languages.map { it.name }.sorted().joinToString(",")
                if (moodParams == null && !refresh) {
                    savedPage(pageKey)?.let { saved ->
                        lastHomePlaylists = homePlaylists(saved.shelves)
                        return@withContext saved
                    }
                }
                coroutineScope {
                    val extras = if (moodParams == null) async { extraRows(languages, refresh, signedIn) } else null
                    val pages = runCatching { fetchPages(moodParams, signedIn) }.getOrNull()
                    val main =
                        when {
                            !pages.isNullOrEmpty() -> parse(pages).also { if (moodParams == null) save(pages) }
                            moodParams == null -> readSaved()?.let(::parse)
                            else -> null
                        }
                    val extra = extras?.await() ?: ExtraRows()
                    val shelves = HomeLanguageFilter.filter(main?.shelves.orEmpty(), languages)
                    val trending = extra.trending?.let { HomeLanguageFilter.filter(listOf(it), languages) }.orEmpty()
                    val ordered = trending + listOfNotNull(extra.charts) + extra.languages + shelves
                    if (moodParams == null && ordered.isNotEmpty()) lastHomePlaylists = homePlaylists(ordered)
                    val page = ordered.takeIf { it.isNotEmpty() }?.let { HomeFeed(main?.moods.orEmpty(), it) }
                    if (moodParams == null && page != null && !pages.isNullOrEmpty()) savePage(pageKey, page)
                    page
                }
            }

        /** Playlists on YouTube Music matching [query], for Search; null when it can't be reached. */
        suspend fun searchPlaylists(query: String): List<HomeItem.Collection>? =
            withContext(Dispatchers.IO) {
                val found = youTube.searchPlaylists(query)
                val home = lastHomePlaylists.ifEmpty { readSaved()?.let { homePlaylists(parse(it).shelves) }.orEmpty() }
                val ranked = rankPlaylistsWithHome(query, found.orEmpty(), home)
                if (found == null && ranked.isEmpty()) null else ranked
            }

        /** A playlist, album, artist, or virtual Explore page: its name and songs. Null when offline. */
        suspend fun collection(
            browseId: String,
            forceRefresh: Boolean = false,
        ): Pair<String, List<Track>>? =
            withContext(Dispatchers.IO) {
                when {
                    browseId == EXPLORE_NEW_RELEASES_ID -> newReleasesCollectionPage(forceRefresh = forceRefresh)
                    browseId.startsWith(EXPLORE_ARTIST_PREFIX) -> {
                        val artistName = browseId.removePrefix(EXPLORE_ARTIST_PREFIX)
                        daily.page(browseId, forceRefresh = forceRefresh) {
                            youTube.artistSongs(artistName)?.takeIf { it.isNotEmpty() }?.let { artistName to it }
                        }
                    }
                    else -> daily.page(browseId, forceRefresh = forceRefresh) { youTube.page(browseId) }
                }
            }

        /** Clears today's cached track lists for [browseIds] so user-triggered Sync fetches live updates. */
        suspend fun invalidateCollections(browseIds: Collection<String>) {
            withContext(Dispatchers.IO) {
                browseIds.distinct().forEach { browseId -> daily.invalidatePage(browseId) }
            }
        }

        /**
         * Dynamic track recommendations seeded from [seed], cached once per calendar day per seed
         * (single `/next` page to keep request count minimal), excluding recent tracks and filtered
         * by selected [languages].
         */
        suspend fun relatedMix(
            seed: Track,
            excludeIds: Set<String>,
            languages: Set<HomeLanguage>,
            forceRefresh: Boolean = false,
        ): List<Track> =
            withContext(Dispatchers.IO) {
                val page =
                    daily.page("related:${seed.id}", forceRefresh = forceRefresh) {
                        val result = youTube.relatedTracks(seed.id, limit = RELATED_LIMIT, maxPages = 1)
                        (result as? ProviderResult.Success)
                            ?.data
                            ?.takeIf { it.isNotEmpty() }
                            ?.let { seed.title to it }
                    }
                val raw =
                    page?.second.orEmpty()
                        .filterNot { it.id == seed.id || it.id in excludeIds }
                        .distinctBy { it.id }
                if (raw.isEmpty() || languages.isEmpty()) {
                    raw
                } else {
                    val filtered =
                        HomeLanguageFilter.filter(
                            listOf(HomeShelf("Mix", "", raw.map(HomeItem::Song))),
                            languages,
                        ).firstOrNull()?.songs.orEmpty()
                    filtered.ifEmpty { raw }
                }
            }

        /**
         * Fetches live New Releases & Explore discovery shelves from `FEmusic_explore` (single light
         * request when signed in; skipped on anonymous launch so New Releases loads lazily on tap).
         */
        suspend fun exploreDiscovery(languages: Set<HomeLanguage>): ExploreDiscovery =
            withContext(Dispatchers.IO) {
                if (!isSignedIn) return@withContext ExploreDiscovery()
                val exploreShelves =
                    runCatching {
                        youTube.browse(BrowseRequest.explore()).contents?.homeShelves().orEmpty()
                    }.getOrDefault(emptyList())
                val filteredShelves = HomeLanguageFilter.filter(exploreShelves, languages)
                val shelfSongs =
                    filteredShelves
                        .flatMap { it.songs }
                        .distinctBy { it.id }
                val mergedTracks = filterTracksByLanguage(shelfSongs, languages)
                val collections =
                    filteredShelves
                        .flatMap { it.items }
                        .filterIsInstance<HomeItem.Collection>()
                        .filter { it.kind != CollectionKind.ARTIST }
                        .distinctBy { it.browseId }
                        .take(DISCOVERY_LIMIT)
                val artists =
                    filteredShelves
                        .flatMap { it.items }
                        .filterIsInstance<HomeItem.Collection>()
                        .filter { it.kind == CollectionKind.ARTIST }
                        .distinctBy { it.browseId }
                        .take(DISCOVERY_LIMIT)
                ExploreDiscovery(
                    newReleaseTracks = mergedTracks.take(EXPLORE_TRACKS_LIMIT),
                    newReleaseCollections = collections,
                    exploreArtists = artists,
                )
            }

        /**
         * Resolves a Spotify chart to YouTube Music tracks in chart order, persisting the result for
         * the entire calendar day with gentle pacing so carrier IPs never hit HTTP 429:
         * - First open today: matches tracks (max 2 parallel + gentle spacing) and saves `completed = true`.
         * - Any subsequent open today: emits immediately from disk with ZERO YouTube searches.
         * - Next calendar day: refreshes automatically.
         */
        fun spotifyChart(id: String): Flow<ChartProgress> =
            channelFlow {
                daily.access("chart:$id") { entry ->
                    val saved = entry.read()
                    if (saved != null && saved.completed && saved.tracks.any { it != null }) {
                        val resolved = saved.tracks.filterNotNull()
                        val total = saved.chart?.songs?.size?.coerceAtLeast(resolved.size) ?: resolved.size
                        send(ChartProgress(resolved, total, total, done = true))
                        return@access
                    }
                    val chart = saved?.chart ?: linkResolver.spotify("playlist", id)
                    if (chart == null || chart.songs.isEmpty()) {
                        send(ChartProgress(emptyList(), 0, 0, done = true))
                    } else {
                        matchChart(chart, saved, entry) { send(it) }
                    }
                }
            }.flowOn(Dispatchers.IO)

        private suspend fun matchChart(
            chart: SpotifyPlaylist,
            saved: DailyCollection?,
            entry: DailyCollections.Entry,
            emit: suspend (ChartProgress) -> Unit,
        ) {
            val total = chart.songs.size
            val previous = saved?.tracks?.takeIf { it.size == total }
            val found = previous?.toMutableList() ?: MutableList<Track?>(total) { null }
            var tried = found.count { it != null }
            if (tried in 1 until total) emit(ChartProgress(found.filterNotNull(), tried, total, done = false))
            val lock = Mutex()
            val slots = Semaphore(MATCH_PARALLEL)
            val missing = found.indices.filter { found[it] == null }
            var finished = false
            try {
                coroutineScope {
                    missing.forEach { index ->
                        launch {
                            val song = chart.songs[index]
                            val track =
                                slots.withPermit {
                                    delay(CHART_MATCH_PACING_MS)
                                    runCatching { importer.findSongForChart(song) }.getOrNull()
                                }
                            currentCoroutineContext().ensureActive()
                            lock.withLock {
                                found[index] = track
                                tried++
                                if (tried < total) {
                                    emit(ChartProgress(found.filterNotNull(), tried, total, done = false))
                                }
                            }
                        }
                    }
                }
                finished = true
            } finally {
                val hasMatches = found.any { it != null }
                if (missing.isNotEmpty() || (finished && hasMatches)) {
                    entry.save(DailyCollection(chart.name, found, chart, completed = finished && hasMatches))
                }
            }
            emit(ChartProgress(found.filterNotNull(), total, total, done = true))
        }

        // ── Extra rows ──

        /** Home's own rows: trending where you are, charts, and your languages. */
        private data class ExtraRows(
            val trending: HomeShelf? = null,
            val charts: HomeShelf? = null,
            val languages: List<HomeShelf> = emptyList(),
        )

        private suspend fun extraRows(
            languages: Set<HomeLanguage>,
            refresh: Boolean,
            signedIn: Boolean,
        ): ExtraRows =
            coroutineScope {
                val charts = async { runCatching { chartsRows(languages, refresh, signedIn) }.getOrNull() }
                val langCap = if (signedIn) MAX_LANGUAGE_ROWS_AUTH else MAX_LANGUAGE_ROWS_ANON
                val rows =
                    languages.take(langCap).map { language ->
                        async { runCatching { languageRows(language) }.getOrNull().orEmpty() }
                    }
                val (trending, chartsRow) = charts.await() ?: (null to null)
                ExtraRows(trending, chartsRow, rows.awaitAll().flatten())
            }

        /** A language's popular songs and featured playlists, from its YouTube Music genre page. */
        private suspend fun languageRows(language: HomeLanguage): List<HomeShelf> {
            val genre = language.genre ?: return emptyList()
            val all =
                genres ?: youTube.browse(BrowseRequest.page(GENRES_ID)).contents?.genreButtons()?.also { genres = it }
            val (browseId, params) = all?.get(genre) ?: return emptyList()
            val shelves =
                youTube.browse(BrowseRequest.category(browseId, params)).contents?.homeShelves().orEmpty()
            val songs = shelves.firstOrNull { it.title == GENRE_SONGS && it.songs.isNotEmpty() }
            val playlists = shelves.firstOrNull { it.title == GENRE_PLAYLISTS }
            return listOfNotNull(
                songs?.copy(title = "${language.label} songs", strapline = "", items = songs.items.take(ROW_SONGS)),
                playlists?.copy(title = "${language.label} playlists", strapline = ""),
            )
        }

        /**
         * Live "Trending in <country>" and "Charts & Top 50":
         * - YouTube Music charts ALWAYS come FIRST (1 single browse request, 0 YouTube searches).
         * - Spotify Top 50 charts are ONLY included when signed in (placed AFTER YouTube charts),
         *   eliminating anonymous mobile-data search bursts completely.
         */
        @Suppress("LongMethod")
        private suspend fun chartsRows(
            languages: Set<HomeLanguage>,
            refresh: Boolean,
            signedIn: Boolean,
        ): Pair<HomeShelf?, HomeShelf?> =
            coroutineScope {
                val home = UserLocale.gl
                val countries =
                    if (signedIn) {
                        (listOf(home, GLOBAL_COUNTRY) + languages.map { it.chartCountry }).distinct()
                    } else {
                        listOf(home, GLOBAL_COUNTRY).distinct()
                    }
                val youtube = countries.map { country -> async { country to youTubeCharts(country, languages) } }

                val spotifyDeferred =
                    if (signedIn) {
                        val spotifyCharts =
                            (
                                listOf(HomeLanguage.globalChart) + listOfNotNull(HomeLanguage.countryChart(home)) +
                                    languages.flatMap { it.spotifyCharts }
                            ).distinct()
                        val cardsById = if (refresh) emptyMap() else previousCards()
                        spotifyCharts.map { chart ->
                            async { cardsById[SPOTIFY_PREFIX + chart.id] ?: spotifyCard(chart) }
                        }
                    } else {
                        emptyList()
                    }

                val byCountry = youtube.awaitAll().toMap()
                val homeCards = byCountry[home].orEmpty()
                val trendingCard =
                    TOP_ROW_CHARTS.firstNotNullOfOrNull { prefix ->
                        homeCards.firstOrNull { it.title.contains(prefix, ignoreCase = true) }
                    } ?: homeCards.firstOrNull()
                val place = UserLocale.countryName.ifBlank { UserLocale.gl }
                val trendingSongs =
                    trendingCard?.let { card ->
                        daily.page(card.browseId, forceRefresh = refresh) { youTube.page(card.browseId) }
                            ?.second
                            .orEmpty()
                    }.orEmpty().ifEmpty { fetchExploreTrendingSongs(refresh) }
                val trending =
                    trendingSongs.take(TOP_ROW_SONGS).map(HomeItem::Song)
                        .takeIf { it.isNotEmpty() }
                        ?.let { HomeShelf("Trending in $place", TRENDING_STRAP, it) }

                // Keep all YouTube charts (including the top country chart) so the Charts & Top 50 hub
                // always presents a complete catalog of charts to drill into.
                val youTubeCards =
                    countries.flatMap { byCountry[it].orEmpty() }
                        .distinctBy { it.browseId }
                        .ifEmpty { homeCards }
                val filteredYouTubeCards =
                    filterChartCards(
                        cards = youTubeCards,
                        languages = languages,
                        homeCountryName = place,
                    )
                val spotifyCards =
                    filterChartCards(
                        cards = spotifyDeferred.awaitAll().filterNotNull(),
                        languages = languages,
                        homeCountryName = place,
                    )
                // YouTube Music charts first, then Spotify Top 50 charts (signed-in only).
                val cards = (filteredYouTubeCards + spotifyCards).distinctBy { it.browseId }
                val chartsTitle = if (signedIn) CHARTS_TITLE_AUTH else CHARTS_TITLE_ANON
                val chartsStrap = if (signedIn) CHARTS_STRAP_AUTH else CHARTS_STRAP_ANON
                val chartsRow = cards.takeIf { it.isNotEmpty() }?.let { HomeShelf(chartsTitle, chartsStrap, it) }
                trending to chartsRow
            }

        private suspend fun fetchExploreTrendingSongs(forceRefresh: Boolean): List<Track> =
            daily.page(EXPLORE_TRENDING_KEY, forceRefresh = forceRefresh) {
                val shelves =
                    runCatching { youTube.browse(BrowseRequest.explore()).contents?.homeShelves().orEmpty() }
                        .getOrDefault(emptyList())
                val trending =
                    shelves.firstOrNull {
                        it.title.contains("trending", ignoreCase = true) && it.songs.isNotEmpty()
                    } ?: shelves.firstOrNull { it.songs.isNotEmpty() }
                val songs = trending?.songs.orEmpty()
                if (songs.isNotEmpty()) "Trending" to songs else null
            }?.second.orEmpty()

        private suspend fun newReleasesCollectionPage(forceRefresh: Boolean = false): Pair<String, List<Track>>? =
            daily.page(EXPLORE_NEW_RELEASES_ID, forceRefresh = forceRefresh) {
                val shelves =
                    runCatching { youTube.browse(BrowseRequest.newReleases()).contents?.homeShelves().orEmpty() }
                        .getOrDefault(emptyList())
                        .ifEmpty {
                            runCatching { youTube.browse(BrowseRequest.explore()).contents?.homeShelves().orEmpty() }
                                .getOrDefault(emptyList())
                        }
                val directSongs = shelves.flatMap { it.songs }.distinctBy { it.id }
                val tracks =
                    if (directSongs.size >= MIN_NEW_RELEASE_TRACKS) {
                        directSongs
                    } else {
                        val collections =
                            shelves.flatMap { it.items }
                                .filterIsInstance<HomeItem.Collection>()
                                .filter { it.kind == CollectionKind.ALBUM || it.kind == CollectionKind.PLAYLIST }
                                .take(NEW_RELEASE_ALBUM_EXPAND)
                        val expanded =
                            coroutineScope {
                                collections.map { col ->
                                    async {
                                        runCatching { youTube.page(col.browseId)?.second.orEmpty() }
                                            .getOrDefault(emptyList())
                                            .take(TRACKS_PER_NEW_RELEASE)
                                    }
                                }.awaitAll().flatten()
                            }
                        (directSongs + expanded).distinctBy { it.id }
                    }
                tracks.takeIf { it.isNotEmpty() }?.let { "New releases" to it.take(EXPLORE_TRACKS_LIMIT) }
            }

        private fun filterTracksByLanguage(
            tracks: List<Track>,
            languages: Set<HomeLanguage>,
        ): List<Track> {
            if (languages.isEmpty() || tracks.isEmpty()) return tracks
            val filtered =
                HomeLanguageFilter.filter(
                    listOf(HomeShelf("Tracks", "", tracks.map(HomeItem::Song))),
                    languages,
                ).firstOrNull()?.songs.orEmpty()
            return filtered.ifEmpty { tracks }
        }

        // Reuse today's card art without requesting Spotify just to draw Home.
        private fun previousCards(): Map<String, HomeItem.Collection> =
            runCatching {
                val saved = json.decodeFromString(SavedPage.serializer(), pageFile.readText())
                if (saved.day != LocalDate.now().toString()) return emptyMap()
                homePlaylists(saved.feed.shelves).associateBy { it.browseId }
            }.getOrDefault(emptyMap())

        private suspend fun spotifyCard(chart: SpotifyChart): HomeItem.Collection? {
            val list =
                daily.access("chart:${chart.id}") { entry ->
                    entry.read()?.chart ?: linkResolver.spotify("playlist", chart.id)?.also {
                        entry.save(DailyCollection(it.name, emptyList(), it, completed = false))
                    }
                } ?: return null
            return HomeItem.Collection(
                browseId = SPOTIFY_PREFIX + chart.id,
                title = list.name.ifBlank { chart.name },
                subtitle = "Spotify · ${list.songs.size} songs",
                artworkUrl = list.coverUrl,
                kind = CollectionKind.PLAYLIST,
            )
        }

        private suspend fun youTubeCharts(
            country: String,
            languages: Set<HomeLanguage>,
        ): List<HomeItem.Collection> {
            val rawCards =
                youTube.browse(BrowseRequest.charts(country)).contents?.homeShelves().orEmpty()
                    .flatMap { it.items }
                    .filterIsInstance<HomeItem.Collection>()
                    .filter { it.kind == CollectionKind.PLAYLIST }
            val homeCountryName = UserLocale.countryName.ifBlank { UserLocale.gl }
            val cards = filterChartCards(rawCards, languages, homeCountryName)
            val general =
                cards.filter { card -> GENERAL_CHARTS.any { card.title.contains(it, ignoreCase = true) } }
            val perLanguage =
                cards.filter { card ->
                    card.title.contains(WEEKLY_CHART, ignoreCase = true) &&
                        languages.any { card.title.contains(it.label, ignoreCase = true) }
                }
            val combined = (general + perLanguage).distinctBy { it.browseId }
            val extras = cards.filterNot { c -> combined.any { it.browseId == c.browseId } }
            return (combined + extras).take(MAX_CHARTS_PER_COUNTRY)
        }

        // ── Feed pages ──

        /** The first part of the feed plus continuations (capped to 1 anonymously to avoid carrier rate limits). */
        private suspend fun fetchPages(
            moodParams: String?,
            signedIn: Boolean,
        ): List<JsonElement> {
            val first = youTube.browse(BrowseRequest.home(moodParams))
            val visitor = first.responseContext?.visitorData
            val pages = mutableListOf(first.contents ?: return emptyList())
            var token = pages.first().feedContinuation()
            val maxContinuations = if (signedIn) MAX_CONTINUATIONS_AUTH else MAX_CONTINUATIONS_ANON
            repeat(maxContinuations) {
                val current = token ?: return pages
                val next =
                    runCatching {
                        youTube.browseContinuation(current, visitor)
                    }.getOrNull()?.continuationContents ?: return pages
                pages += next
                token = next.feedContinuation()
            }
            return pages
        }

        private fun parse(pages: List<JsonElement>): HomeFeed =
            HomeFeed(
                moods = pages.first().homeMoods(),
                shelves = pages.flatMap { it.homeShelves() }.distinctBy { it.title },
            )

        @kotlinx.serialization.Serializable
        private data class SavedPage(
            val key: String,
            val savedAt: Long,
            val feed: HomeFeed,
            val day: String = "",
        )

        private val pageFile: File get() = File(context.filesDir, PAGE_FILE)

        /** Today's saved page for these languages (refreshes automatically at local midnight). */
        private fun savedPage(key: String): HomeFeed? =
            runCatching {
                val saved = json.decodeFromString(SavedPage.serializer(), pageFile.readText())
                val today = LocalDate.now().toString()
                val sameDay =
                    if (saved.day.isNotBlank()) {
                        saved.day == today
                    } else {
                        val age = System.currentTimeMillis() - saved.savedAt
                        age in 0 until PAGE_MAX_AGE_MS
                    }
                saved.feed.takeIf { saved.key == key && sameDay && it.shelves.isNotEmpty() }
            }.getOrNull()

        private fun savePage(
            key: String,
            feed: HomeFeed,
        ) {
            runCatching {
                pageFile.writeText(
                    json.encodeToString(
                        SavedPage.serializer(),
                        SavedPage(key, System.currentTimeMillis(), feed, day = LocalDate.now().toString()),
                    ),
                )
            }
        }

        private fun save(pages: List<JsonElement>) {
            runCatching { cacheFile.writeText(json.encodeToString(JsonElement.serializer(), JsonArray(pages))) }
        }

        private fun readSaved(): List<JsonElement>? =
            runCatching {
                json.parseToJsonElement(cacheFile.readText()).jsonArray.toList()
            }.getOrNull()?.takeIf { it.isNotEmpty() }

        companion object {
            /** Card ids of Spotify charts start with this (the rest is the Spotify playlist id). */
            const val SPOTIFY_PREFIX = "spotify:"
            const val EXPLORE_NEW_RELEASES_ID = "explore:new_releases"
            const val EXPLORE_ARTIST_PREFIX = "explore:artist:"
            private const val EXPLORE_TRENDING_KEY = "explore:trending_songs"
            private const val CACHE_FILE = "home_feed.json"
            private const val PAGE_FILE = "home_page_day.json"
            private const val PAGE_CACHE_VERSION = "v2"
            private const val PAGE_MAX_AGE_MS = 24L * 60 * 60 * 1000
            private const val MAX_CONTINUATIONS_AUTH = 4
            private const val MAX_CONTINUATIONS_ANON = 1
            private const val GENRES_ID = "FEmusic_moods_and_genres"
            private const val GENRE_SONGS = "Songs"
            private const val GENRE_PLAYLISTS = "Featured playlists"
            private const val CHARTS_TITLE_AUTH = "Charts & Top 50"
            private const val CHARTS_TITLE_ANON = "YouTube Charts"
            private const val WEEKLY_CHART = "Top Weekly Videos"
            private const val TRENDING = "Trending"
            private const val DAILY_TOP = "Daily Top"
            private const val TOP_SONGS = "Top Songs"
            private const val TOP_100 = "Top 100"

            /** Charts for the "Trending in <country>" row, best first. */
            private val TOP_ROW_CHARTS = listOf(DAILY_TOP, TOP_SONGS, TOP_100, TRENDING)
            private const val TRENDING_STRAP = "UPDATED DAILY · WHAT EVERYONE'S PLAYING"
            private const val CHARTS_STRAP_AUTH = "YOUTUBE CHARTS FIRST · SPOTIFY TOP 50 DAILY CACHED"
            private const val CHARTS_STRAP_ANON = "YOUTUBE MUSIC CHARTS · SIGN IN FOR SPOTIFY TOP 50"
            private val GENERAL_CHARTS = listOf(DAILY_TOP, TOP_SONGS, TOP_100, TRENDING)
            private const val GLOBAL_COUNTRY = "ZZ"
            private const val MAX_CHARTS_PER_COUNTRY = 6
            private const val MAX_LANGUAGE_ROWS_AUTH = 6
            private const val MAX_LANGUAGE_ROWS_ANON = 2
            private const val ROW_SONGS = 20
            private const val TOP_ROW_SONGS = 24
            private const val RELATED_LIMIT = 18
            private const val DISCOVERY_LIMIT = 12
            private const val EXPLORE_TRACKS_LIMIT = 25
            private const val MIN_NEW_RELEASE_TRACKS = 8
            private const val NEW_RELEASE_ALBUM_EXPAND = 3
            private const val TRACKS_PER_NEW_RELEASE = 4
            private const val MATCH_PARALLEL = 2
            private const val CHART_MATCH_PACING_MS = 250L

            /**
             * Filters chart cards so global and country-specific charts always appear, while any
             * language-specific chart (such as "Top Weekly Videos - Haryanvi", "Punjabi", or "Tamil")
             * is shown ONLY when the user has explicitly selected that language.
             */
            internal fun filterChartCards(
                cards: List<HomeItem.Collection>,
                languages: Set<HomeLanguage>,
                homeCountryName: String = "",
            ): List<HomeItem.Collection> {
                val allowedCodes = languages.flatMapTo(HashSet()) { it.codes }
                return cards.filter { card ->
                    val detected = HomeLanguageFilter.languageOf(card.title, card.subtitle)
                    val isWeeklyLanguageChart = card.title.contains(WEEKLY_CHART, ignoreCase = true)
                    when {
                        isWeeklyLanguageChart ->
                            languages.isNotEmpty() && (
                                languages.any { card.title.contains(it.label, ignoreCase = true) } ||
                                    (detected.isNotEmpty() && detected.any { it in allowedCodes })
                            )
                        detected.isEmpty() -> true
                        languages.isNotEmpty() -> detected.any { it in allowedCodes }
                        homeCountryName.isNotBlank() &&
                            card.title.contains(homeCountryName, ignoreCase = true) -> true
                        else -> false
                    }
                }
            }
        }
    }
