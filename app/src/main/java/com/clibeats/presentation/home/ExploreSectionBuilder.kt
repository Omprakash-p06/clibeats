@file:Suppress("ForbiddenImport", "LongParameterList", "MagicNumber", "LongMethod")

package com.clibeats.presentation.home

import com.clibeats.data.home.ExploreDiscovery
import com.clibeats.data.home.HomeFeedRepository
import com.clibeats.data.home.HomeLanguage
import com.clibeats.data.home.LocalHome
import com.clibeats.domain.model.CollectionKind
import com.clibeats.domain.model.ExploreArtist
import com.clibeats.domain.model.ExploreMix
import com.clibeats.domain.model.ExploreSection
import com.clibeats.domain.model.HomeFeed
import com.clibeats.domain.model.HomeItem
import com.clibeats.domain.model.Track
import com.clibeats.domain.repository.HistoryRepository
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first

internal data class BuiltExplore(
    val section: ExploreSection,
    val collections: Map<String, List<Track>>,
)

/**
 * Assembles the Explore section for the online Home screen:
 * - Lean anonymous path: 1 single-page relatedMix, YouTube-only chart shortcut (0 search bursts),
 *   and lazy New Releases loading on tap.
 * - Signed-in path: richer Explore discovery (primary + secondary seed mixes, live New Releases,
 *   YouTube charts first + daily-cached Spotify Top 50).
 */
internal object ExploreSectionBuilder {
    const val DAILY_MIX_ID = "explore:daily_mix"
    private const val SEED_HISTORY_LIMIT = 24
    private const val RECENT_EXCLUDE_COUNT = 4
    private const val MAX_SEEDS = 6
    private const val HOT_ARTISTS_COUNT = 3
    private const val MAX_ARTISTS = 10
    private const val MIN_LOCAL_ARTIST_SONGS = 4
    private const val MIX_DISPLAY_LIMIT = 18
    private const val DAILY_MIX_LIMIT = 30
    private const val DAILY_MIX_SLICE = 10

    suspend fun build(
        homeFeedRepository: HomeFeedRepository,
        historyRepository: HistoryRepository?,
        loadedFeed: HomeFeed,
        onlineHome: LocalHome?,
        languages: Set<HomeLanguage>,
        reshuffle: Int,
        forceRefresh: Boolean,
    ): BuiltExplore =
        coroutineScope {
            val signedIn = homeFeedRepository.isSignedIn
            val recentOnline =
                runCatching {
                    historyRepository?.getRecentlyPlayedTracksSince(0L, SEED_HISTORY_LIMIT)?.first()
                        .orEmpty()
                        .filter { it.providerId != "local" }
                }.getOrDefault(emptyList())

            val onRepeat =
                onlineHome?.shelves
                    ?.firstOrNull { it.title.equals("On repeat", ignoreCase = true) }
                    ?.songs
                    .orEmpty()
            // Put the most recently played online tracks first so "Because you listen to…" updates
            // dynamically as the user plays new songs, rotating through seeds on pull-to-refresh.
            val candidateSeeds = (recentOnline + onRepeat).distinctBy { it.id }.take(MAX_SEEDS)
            val recentExclude = recentOnline.take(RECENT_EXCLUDE_COUNT).mapTo(HashSet()) { it.id }

            val primarySeed =
                candidateSeeds.takeIf { it.isNotEmpty() }?.let { seeds ->
                    seeds[Math.floorMod(reshuffle, seeds.size)]
                }
            val secondarySeed =
                if (signedIn) {
                    candidateSeeds.firstOrNull { seed ->
                        primarySeed != null &&
                            seed.id != primarySeed.id &&
                            !seed.artist.equals(primarySeed.artist, ignoreCase = true)
                    } ?: candidateSeeds.firstOrNull { primarySeed != null && it.id != primarySeed.id }
                } else {
                    null
                }

            val becauseJob =
                primarySeed?.let { seed ->
                    async {
                        runCatching {
                            homeFeedRepository.relatedMix(seed, recentExclude, languages, forceRefresh)
                        }.getOrDefault(emptyList())
                    }
                }
            val freshRelatedJob =
                secondarySeed?.let { seed ->
                    async {
                        runCatching {
                            homeFeedRepository.relatedMix(seed, recentExclude, languages, forceRefresh)
                        }.getOrDefault(emptyList())
                    }
                }
            val discoveryJob =
                if (signedIn) {
                    async {
                        runCatching { homeFeedRepository.exploreDiscovery(languages) }
                            .getOrNull() ?: ExploreDiscovery()
                    }
                } else {
                    null
                }

            val becauseTracks = becauseJob?.await().orEmpty()
            val freshRelated = freshRelatedJob?.await().orEmpty()
            val discovery = discoveryJob?.await() ?: ExploreDiscovery()

            assemble(
                signedIn = signedIn,
                primarySeed = primarySeed,
                secondarySeed = secondarySeed,
                becauseTracks = becauseTracks,
                freshRelated = freshRelated,
                discovery = discovery,
                loadedFeed = loadedFeed,
                onlineHome = onlineHome,
                onRepeat = onRepeat,
                recentExclude = recentExclude,
            )
        }

    private fun assemble(
        signedIn: Boolean,
        primarySeed: Track?,
        secondarySeed: Track?,
        becauseTracks: List<Track>,
        freshRelated: List<Track>,
        discovery: ExploreDiscovery,
        loadedFeed: HomeFeed,
        onlineHome: LocalHome?,
        onRepeat: List<Track>,
        recentExclude: Set<String>,
    ): BuiltExplore {
        val collections = LinkedHashMap<String, List<Track>>()

        val artistsForYou = buildArtists(onlineHome, discovery)
        val becauseMix =
            if (primarySeed != null && becauseTracks.isNotEmpty()) {
                val seedLabel = primarySeed.artist.ifBlank { primarySeed.title }
                ExploreMix(
                    title = "Because you listen to ${primarySeed.title}",
                    subtitle = "A mix inspired by $seedLabel",
                    tracks = becauseTracks.take(MIX_DISPLAY_LIMIT),
                )
            } else {
                null
            }

        val becauseIds = becauseTracks.mapTo(HashSet()) { it.id }
        val freshTracks =
            (freshRelated + discovery.newReleaseTracks)
                .filterNot { it.id in becauseIds || it.id in recentExclude }
                .distinctBy { it.id }
                .take(MIX_DISPLAY_LIMIT)
        val freshMix =
            freshTracks.takeIf { it.isNotEmpty() }?.let { tracks ->
                ExploreMix(
                    title = "Fresh finds",
                    subtitle =
                        if (secondarySeed != null) {
                            "New tracks matched to your listening vibe"
                        } else {
                            "Fresh releases & trending discoveries"
                        },
                    tracks = tracks,
                    badge = "NEW",
                )
            }

        val feedFallbackSongs = loadedFeed.shelves.firstOrNull { it.songs.isNotEmpty() }?.songs.orEmpty()
        val dailyMix =
            (
                becauseTracks.take(DAILY_MIX_SLICE) +
                    freshTracks.take(DAILY_MIX_SLICE) +
                    onRepeat.take(DAILY_MIX_SLICE) +
                    feedFallbackSongs.take(DAILY_MIX_SLICE)
            ).distinctBy { it.id }.take(DAILY_MIX_LIMIT)
        if (dailyMix.isNotEmpty()) collections[DAILY_MIX_ID] = dailyMix

        if (discovery.newReleaseTracks.isNotEmpty()) {
            collections[HomeFeedRepository.EXPLORE_NEW_RELEASES_ID] = discovery.newReleaseTracks
        }
        val newReleasesCollection =
            HomeItem.Collection(
                browseId = HomeFeedRepository.EXPLORE_NEW_RELEASES_ID,
                title = "New releases",
                subtitle = "Latest singles & albums",
                artworkUrl = discovery.newReleaseTracks.firstOrNull { it.artworkUrl != null }?.artworkUrl,
                kind = CollectionKind.PLAYLIST,
            )

        val chartsShelf =
            loadedFeed.shelves.firstOrNull { it.title.contains("Charts", ignoreCase = true) }
        val chartItems = chartsShelf?.items?.filterIsInstance<HomeItem.Collection>().orEmpty()
        val ytCharts = chartItems.filterNot { it.browseId.startsWith(HomeFeedRepository.SPOTIFY_PREFIX) }
        val spotifyCharts =
            if (signedIn) {
                chartItems.filter { it.browseId.startsWith(HomeFeedRepository.SPOTIFY_PREFIX) }
                    .ifEmpty {
                        listOf(
                            HomeItem.Collection(
                                browseId = HomeFeedRepository.SPOTIFY_PREFIX + HomeLanguage.globalChart.id,
                                title = HomeLanguage.globalChart.name,
                                subtitle = "Spotify · 50 songs",
                                artworkUrl = null,
                                kind = CollectionKind.PLAYLIST,
                            ),
                        )
                    }
            } else {
                emptyList()
            }
        val chartsCollections = (ytCharts + spotifyCharts).distinctBy { it.browseId }
        val topChartCollection = chartsCollections.firstOrNull()

        return BuiltExplore(
            section =
                ExploreSection(
                    artistsForYou = artistsForYou,
                    becauseYouListenTo = becauseMix,
                    freshFinds = freshMix,
                    dailyMix = dailyMix,
                    newReleasesCollection = newReleasesCollection,
                    topChartCollection = topChartCollection,
                    chartsCollections = chartsCollections,
                ),
            collections = collections,
        )
    }

    private fun buildArtists(
        onlineHome: LocalHome?,
        discovery: ExploreDiscovery,
    ): List<ExploreArtist> {
        val playedArtists =
            onlineHome?.shelves
                ?.firstOrNull { it.title.equals("Your top artists", ignoreCase = true) }
                ?.items
                ?.filterIsInstance<HomeItem.Collection>()
                .orEmpty()
                .mapIndexed { index, card ->
                    val localCount = onlineHome?.collections?.get(card.browseId)?.size ?: 0
                    val targetCard =
                        if (localCount < MIN_LOCAL_ARTIST_SONGS) {
                            card.copy(browseId = HomeFeedRepository.EXPLORE_ARTIST_PREFIX + card.title)
                        } else {
                            card
                        }
                    ExploreArtist(collection = targetCard, isHot = index < HOT_ARTISTS_COUNT)
                }

        val seenNames = playedArtists.mapTo(HashSet()) { it.collection.title.lowercase() }
        val extraArtists =
            discovery.exploreArtists
                .filterNot { it.title.lowercase() in seenNames }
                .map { ExploreArtist(collection = it, isHot = false) }
        return (playedArtists + extraArtists).take(MAX_ARTISTS)
    }
}
