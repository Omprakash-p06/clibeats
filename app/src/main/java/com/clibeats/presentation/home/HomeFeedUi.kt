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
            if (showExploreRecs) {
                exploreRecommendations(
                    explore = explore,
                    playingTrackId = playingTrackId,
                    actions = exploreActions!!,
                )
            }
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
            visibleShelves.forEachIndexed { index, shelf ->
                item(key = "shelf_${index}_${shelf.title}") {
                    ShelfTitle(shelf)
                    if (shelf.items.all { it is HomeItem.Song }) {
                        QuickResumeSection(shelf.title, shelf.songs, playingTrackId, actions)
                    } else {
                        ChartsSection(shelf, playingTrackId, actions)
                    }
                    Spacer(modifier = Modifier.height(12.dp))
                }
            }
        }
    }
}
