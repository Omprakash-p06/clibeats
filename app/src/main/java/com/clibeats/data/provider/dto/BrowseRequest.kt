@file:Suppress("ForbiddenImport")

package com.clibeats.data.provider.dto

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

/** InnerTube `browse` request: a page by id (charts, a playlist as `VL<id>`, ...). */
@Serializable
data class BrowseRequest(
    val context: InnerTubeContext,
    val browseId: String? = null,
    val formData: BrowseFormData? = null,
    /** A filter on the page, e.g. a mood chip ("Relax") on the home feed. */
    val params: String? = null,
    /** Continuation token for modern InnerTube pagination (`continuationCommand.token`). */
    val continuation: String? = null,
) {
    companion object {
        private const val CHARTS_BROWSE_ID = "FEmusic_charts"
        private const val EXPLORE_BROWSE_ID = "FEmusic_explore"
        private const val NEW_RELEASES_BROWSE_ID = "FEmusic_new_releases"

        /** YouTube Music's Charts page for [countryCode] (ISO 3166 alpha-2, e.g. "IN"). */
        fun charts(countryCode: String): BrowseRequest =
            BrowseRequest(
                context = InnerTubeContext.default(),
                browseId = CHARTS_BROWSE_ID,
                formData = BrowseFormData(selectedValues = listOf(countryCode)),
            )

        /** YouTube Music's Explore hub (new albums/singles, trending songs, moods). */
        fun explore(): BrowseRequest = page(EXPLORE_BROWSE_ID)

        /** YouTube Music's New Releases page. */
        fun newReleases(): BrowseRequest = page(NEW_RELEASES_BROWSE_ID)

        fun page(browseId: String): BrowseRequest = BrowseRequest(InnerTubeContext.default(), browseId)

        private const val HOME_BROWSE_ID = "FEmusic_home"

        /** A page reached from a button with [params], e.g. a genre on the Moods & genres page. */
        fun category(
            browseId: String,
            params: String,
        ): BrowseRequest = BrowseRequest(InnerTubeContext.default(), browseId, params = params)

        /** YouTube Music's home feed (for the phone's country), optionally filtered by a mood chip's [params]. */
        fun home(params: String? = null): BrowseRequest {
            val context = InnerTubeContext.default()
            return BrowseRequest(context, HOME_BROWSE_ID, params = params)
        }

        /**
         * The next part of a page (sent via JSON body [continuation] and/or query params). [visitorData] comes
         * from the first part's response: YouTube only serves the rest of a feed to the same visitor.
         */
        fun continuation(
            visitorData: String?,
            continuation: String? = null,
        ): BrowseRequest {
            val context = InnerTubeContext.default()
            return BrowseRequest(
                context = context.copy(client = context.client.copy(visitorData = visitorData)),
                continuation = continuation,
            )
        }
    }
}

@Serializable
data class BrowseFormData(
    val selectedValues: List<String>,
)

@Serializable
data class BrowseResponse(
    val contents: JsonElement? = null,
    /** The rest of a feed, in a legacy continuation response. */
    val continuationContents: JsonElement? = null,
    /** Modern YouTube Music continuation items (`appendContinuationItemsAction.continuationItems`). */
    val onResponseReceivedActions: JsonElement? = null,
    val responseContext: BrowseResponseContext? = null,
)

@Serializable
data class BrowseResponseContext(
    val visitorData: String? = null,
)
