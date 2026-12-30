@file:Suppress("ForbiddenImport")

package com.clibeats.data.provider.dto

import kotlinx.serialization.Serializable

@Serializable
data class NextRequest(
    val context: InnerTubeContext,
    val videoId: String? = null,
    val playlistId: String? = null,
    /** The next page of a radio already started (from the previous response). */
    val continuation: String? = null,
    /** Requests pure audio-only music radio instead of mixed YouTube video recommendations. */
    val isAudioOnly: Boolean? = null,
    val enablePersistentPlaylistPanel: Boolean? = null,
    val tunerSettingValue: String? = null,
    val params: String? = null,
) {
    companion object {
        private const val AUTOMIX_NORMAL = "AUTOMIX_SETTING_NORMAL"
        private const val PERSONALIZED_RADIO_PARAMS = "wAEB"

        fun radio(
            videoId: String,
            personalized: Boolean = false,
        ): NextRequest =
            NextRequest(
                context = InnerTubeContext.default(),
                videoId = videoId,
                playlistId = "RDAMVM$videoId",
                isAudioOnly = true,
                enablePersistentPlaylistPanel = true,
                tunerSettingValue = AUTOMIX_NORMAL,
                params = if (personalized) PERSONALIZED_RADIO_PARAMS else null,
            )

        fun radioPage(continuation: String): NextRequest =
            NextRequest(
                context = InnerTubeContext.default(),
                videoId = null,
                playlistId = null,
                continuation = continuation,
                isAudioOnly = true,
                enablePersistentPlaylistPanel = true,
            )
    }
}
