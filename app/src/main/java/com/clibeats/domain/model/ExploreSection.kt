package com.clibeats.domain.model

/**
 * Dynamic Explore section displayed below Recently Played on the online Home screen,
 * combining personalized listener recommendations with live YouTube Music Explore discovery.
 */
data class ExploreSection(
    val artistsForYou: List<ExploreArtist> = emptyList(),
    val becauseYouListenTo: ExploreMix? = null,
    val freshFinds: ExploreMix? = null,
    val dailyMix: List<Track> = emptyList(),
    val newReleasesCollection: HomeItem.Collection? = null,
    val topChartCollection: HomeItem.Collection? = null,
    val chartsCollections: List<HomeItem.Collection> = emptyList(),
) {
    val isEmpty: Boolean
        get() =
            artistsForYou.isEmpty() &&
                becauseYouListenTo == null &&
                freshFinds == null &&
                dailyMix.isEmpty() &&
                newReleasesCollection == null &&
                topChartCollection == null &&
                chartsCollections.isEmpty()
}

data class ExploreArtist(
    val collection: HomeItem.Collection,
    val isHot: Boolean = false,
)

data class ExploreMix(
    val title: String,
    val subtitle: String,
    val tracks: List<Track>,
    val badge: String? = null,
)
