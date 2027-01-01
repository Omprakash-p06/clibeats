@file:Suppress("ForbiddenImport")

package com.clibeats.data.provider.dto

import com.clibeats.domain.model.Track
import com.clibeats.domain.provider.ProviderId
import kotlinx.serialization.Serializable

@Serializable
data class PlaylistEdit(
    val context: InnerTubeContext,
    val playlistId: String,
    val actions: List<Addition>,
) {
    @Serializable
    data class Addition(
        val action: String,
        val addedVideoId: String,
    )

    companion object {
        fun create(
            browseId: String,
            tracks: List<Track>,
            context: InnerTubeContext = InnerTubeContext.default(),
        ): PlaylistEdit {
            val id = browseId.removePrefix("VL")
            require(id.startsWith("PL") && tracks.isNotEmpty())
            val actions =
                tracks.map {
                    require(it.providerId == "youtube_music")
                    val video = ProviderId.rawSourceId(it.providerId, it.id)
                    require(video.isNotBlank())
                    Addition("ACTION_ADD_VIDEO", video)
                }.distinct()
            return PlaylistEdit(context, id, actions)
        }
    }
}

@Serializable
data class PlaylistRemoveEdit(
    val context: InnerTubeContext,
    val playlistId: String,
    val actions: List<Removal>,
) {
    @Serializable
    data class Removal(
        val action: String,
        val removedVideoId: String,
        val setVideoId: String,
    )

    companion object {
        fun create(
            browseId: String,
            track: Track,
            setVideoId: String,
            context: InnerTubeContext = InnerTubeContext.default(),
        ): PlaylistRemoveEdit {
            val id = browseId.removePrefix("VL")
            require(id.startsWith("PL") && track.providerId == "youtube_music" && setVideoId.isNotBlank())
            val video = ProviderId.rawSourceId(track.providerId, track.id)
            require(video.isNotBlank())
            return PlaylistRemoveEdit(
                context = context,
                playlistId = id,
                actions = listOf(Removal("ACTION_REMOVE_VIDEO", video, setVideoId)),
            )
        }
    }
}
