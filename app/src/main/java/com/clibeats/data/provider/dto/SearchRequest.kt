@file:Suppress("ForbiddenImport")

package com.clibeats.data.provider.dto

import kotlinx.serialization.Serializable

@Serializable
data class SearchRequest(
    val context: InnerTubeContext,
    val query: String,
    val params: String? = null,
) {
    companion object {
        // Base64-encoded protobuf param that filters to "songs" type
        private const val SONGS_FILTER_PARAM = "EgWKAQIIAWoMEA4QChADEAQQCRAF"

        // Same, filtering to music videos. Unlike an unfiltered search, these rows include the length.
        private const val VIDEOS_FILTER_PARAM = "EgWKAQIQAWoMEA4QChADEAQQCRAF"

        // Same, filtering to albums, singles and EPs.
        private const val ALBUMS_FILTER_PARAM = "EgWKAQIYAWoMEA4QChADEAQQCRAF"

        // Same, filtering to playlists (featured and community ones).
        private const val PLAYLISTS_FILTER_PARAM = "EgWKAQIoAWoMEA4QChADEAQQCRAF"

        // Same, filtering to artists.
        private const val ARTISTS_FILTER_PARAM = "EgWKAQIgAWoMEA4QChADEAQQCRAF"

        fun forArtists(
            query: String,
            visitorData: String? = null,
        ): SearchRequest = forQuery(query, visitorData = visitorData).copy(params = ARTISTS_FILTER_PARAM)

        fun forAlbums(
            query: String,
            visitorData: String? = null,
        ): SearchRequest = forQuery(query, visitorData = visitorData).copy(params = ALBUMS_FILTER_PARAM)

        fun forPlaylists(
            query: String,
            visitorData: String? = null,
        ): SearchRequest = forQuery(query, visitorData = visitorData).copy(params = PLAYLISTS_FILTER_PARAM)

        fun forQuery(
            query: String,
            filterSongs: Boolean = true,
            visitorData: String? = null,
            clientVersion: String = com.clibeats.data.provider.api.InnerTubeSessionManager.WEB_REMIX_CLIENT_VERSION,
        ): SearchRequest =
            SearchRequest(
                context = InnerTubeContext.default(visitorData = visitorData, clientVersion = clientVersion),
                query = query,
                // false = music videos (songs that only exist as a video, e.g. a label's lyrical upload).
                params = if (filterSongs) SONGS_FILTER_PARAM else VIDEOS_FILTER_PARAM,
            )

        fun forUnfiltered(
            query: String,
            visitorData: String? = null,
            clientVersion: String = com.clibeats.data.provider.api.InnerTubeSessionManager.WEB_REMIX_CLIENT_VERSION,
        ): SearchRequest =
            SearchRequest(
                context = InnerTubeContext.default(visitorData = visitorData, clientVersion = clientVersion),
                query = query,
                params = null,
            )
    }
}
