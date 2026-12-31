@file:Suppress("ktlint:standard:function-naming", "FunctionNaming", "ForbiddenImport", "CyclomaticComplexMethod")

package com.clibeats.presentation.home

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.clibeats.domain.model.ExploreSection
import com.clibeats.domain.model.HomeItem
import com.clibeats.domain.model.HomeMood
import com.clibeats.domain.model.Track

internal class LanguageActions(
    val edit: () -> Unit = {},
    val skip: () -> Unit = {},
)

internal class FeedActions(
    val playSong: (String, List<Track>, Int) -> Unit,
    val songMenu: (Track) -> Unit,
    val open: (HomeItem.Collection) -> Unit,
    val selectMood: (HomeMood) -> Unit,
    val language: LanguageActions = LanguageActions(),
    val rowState: ((String) -> LazyListState)? = null,
)

@Suppress("LongParameterList")
internal fun LazyListScope.homeFeed(
    state: FeedState,
    moods: List<HomeMood>,
    selectedMood: HomeMood?,
    playingTrackId: String?,
    actions: FeedActions,
    emptyText: String? = "Nothing to show yet.",
    languagesLabel: String? = null,
    suggestLanguages: Boolean = false,
    explore: ExploreSection = ExploreSection(),
    exploreActions: ExploreActions? = null,
) {
    val showQuickBoxes = exploreActions != null && languagesLabel != null
    if (suggestLanguages) item(key = "languages_hint") { LanguageHintCard(actions) }
    // Show the 4 quick discovery tiles (including Languages) right below Recently Played so Languages isn't repeated.
    if (showQuickBoxes) {
        browseDiscoverBoxes(
            explore = explore,
            languagesLabel = languagesLabel.orEmpty(),
            actions = exploreActions!!,
        )
    }
    val chipLanguagesLabel = if (showQuickBoxes) null else languagesLabel
    if (moods.isNotEmpty() || chipLanguagesLabel != null) {
        item(key = "moods") { LanguageChipsRow(moods, selectedMood, actions, chipLanguagesLabel) }
    }
    when (state) {
        FeedState.Loading -> item(key = "feed_loading") { FeedMessage("Loading your Explore feed…", busy = true) }
        FeedState.MoodFailed ->
            item(key = "feed_mood_failed") {
                val mood = selectedMood?.title ?: "this mood"
                FeedMessage("Couldn't load $mood. Check the connection or pick another.")
            }
        is FeedState.Loaded -> {
            val showExploreRecs = selectedMood == null && exploreActions != null && !explore.isEmpty
            val hideDuplicateArtists = showExploreRecs && explore.artistsForYou.isNotEmpty()
            val visibleShelves =
                if (hideDuplicateArtists) {
                    state.feed.shelves.filterNot { it.title.equals("Your top artists", ignoreCase = true) }
                } else {
                    state.feed.shelves
                }
            if (visibleShelves.isEmpty() && !showExploreRecs && emptyText != null) {
                item(key = "feed_empty") { FeedMessage(emptyText) }
            }
            if (showExploreRecs) {
                orderedExploreFeed(
                    visibleShelves = visibleShelves,
                    explore = explore,
                    playingTrackId = playingTrackId,
                    actions = actions,
                    exploreActions = exploreActions!!,
                )
            } else {
                visibleShelves.forEachIndexed { index, shelf ->
                    feedShelfItem(key = "shelf_${index}_${shelf.title}", shelf, playingTrackId, actions)
                }
            }
        }
    }
}

/**
 * Visual hierarchy for Online Home: Daily Discover / Fresh finds → Trending → New Releases
 * → Because you listen to → Artists for you → Charts, languages & remaining shelves.
 */
@Suppress("LongParameterList")
private fun LazyListScope.orderedExploreFeed(
    visibleShelves: List<com.clibeats.domain.model.HomeShelf>,
    explore: ExploreSection,
    playingTrackId: String?,
    actions: FeedActions,
    exploreActions: ExploreActions,
) {
    val trendingShelves =
        visibleShelves
            .filter { it.title.startsWith("Trending", ignoreCase = true) }
            .sortedBy { if (it.title.startsWith("Trending in", ignoreCase = true)) 0 else 1 }
    val trendingSet = trendingShelves.toSet()
    val newReleasesShelves =
        visibleShelves.filter { shelf ->
            shelf !in trendingSet &&
                (
                    shelf.title.contains("new release", ignoreCase = true) ||
                        shelf.title.contains("new album", ignoreCase = true) ||
                        shelf.title.contains("new music", ignoreCase = true)
                )
        }
    val promoted = (trendingShelves + newReleasesShelves).toSet()
    val remainingShelves = visibleShelves.filterNot { it in promoted }

    exploreFreshFinds(explore, playingTrackId, exploreActions)
    trendingShelves.forEachIndexed { idx, shelf ->
        feedShelfItem(key = "shelf_trending_${idx}_${shelf.title}", shelf, playingTrackId, actions)
    }
    newReleasesShelves.forEachIndexed { idx, shelf ->
        feedShelfItem(key = "shelf_new_${idx}_${shelf.title}", shelf, playingTrackId, actions)
    }
    exploreBecauseYouListen(explore, playingTrackId, exploreActions)
    exploreArtistsForYou(explore, exploreActions)
    remainingShelves.forEachIndexed { index, shelf ->
        feedShelfItem(key = "shelf_${index}_${shelf.title}", shelf, playingTrackId, actions)
    }
}

private fun LazyListScope.feedShelfItem(
    key: String,
    shelf: com.clibeats.domain.model.HomeShelf,
    playingTrackId: String?,
    actions: FeedActions,
) {
    item(key = key) {
        ShelfTitle(shelf)
        if (shelf.items.all { it is HomeItem.Song }) {
            QuickResumeSection(shelf.title, shelf.songs, playingTrackId, actions)
        } else {
            ChartsSection(shelf, playingTrackId, actions)
        }
        Spacer(modifier = Modifier.height(12.dp))
    }
}
