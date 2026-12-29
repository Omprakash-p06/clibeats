@file:Suppress("MagicNumber", "ReturnCount")

package com.clibeats.presentation.search

import com.clibeats.domain.model.CollectionKind
import com.clibeats.domain.model.HomeItem
import com.clibeats.domain.model.Playlist
import com.clibeats.domain.model.Track
import com.clibeats.domain.search.LocalTrackMatcher

/**
 * Pure presentation-layer relevance ranking and merging for Unified Search.
 * - Local matches always appear first, ranked by relevance within local results.
 * - Online matches appear immediately underneath in their provider relevance order.
 * - Cross-provider duplicates are NEVER suppressed: identical recordings available locally and online
 *   both appear so the user can choose either source directly.
 * - Only genuinely repeated entries within the same provider are deduplicated using stable source keys.
 */
internal object UnifiedSearchMerger {
    const val LOCAL_PROVIDER_ID = "local"
    const val LOCAL_PLAYLIST_PREFIX = "local_playlist:"

    /** Stable provider-scoped key preventing Compose key collisions across providers. */
    fun stableTrackKey(track: Track): String = "${track.providerId}:${track.id}"

    /** Ranks local tracks by normalized query relevance (exact/prefix/token/compact title, then artist/album). */
    fun rankLocalTracks(
        query: String,
        tracks: List<Track>,
    ): List<Track> {
        val needle = LocalTrackMatcher.normalize(query)
        if (needle.isEmpty() || tracks.size <= 1) return tracks
        val compactNeedle = LocalTrackMatcher.compact(needle)
        val tokens = needle.split(' ').filter { it.isNotEmpty() }
        return tracks.sortedWith(
            compareBy<Track> { trackRelevanceBucket(needle, compactNeedle, tokens, it) }
                .thenBy { it.title.lowercase() }
                .thenBy { it.artist.lowercase() },
        )
    }

    /**
     * Merges local tracks first and online tracks immediately underneath as one continuous list.
     * Deduplicates only repeated entries within the same provider via [stableTrackKey]; never
     * suppresses an online track because a matching local track exists.
     */
    fun mergeTracks(
        query: String,
        localTracks: List<Track>,
        onlineTracks: List<Track>,
    ): List<Track> {
        val rankedLocal = rankLocalTracks(query, localTracks).distinctBy(::stableTrackKey)
        val dedupedOnline = onlineTracks.distinctBy(::stableTrackKey)
        return rankedLocal + dedupedOnline
    }

    /** Filters and ranks matching local user playlists as search collection cards. */
    fun filterLocalPlaylists(
        query: String,
        playlists: List<Playlist>,
        covers: Map<String, String?>,
    ): List<HomeItem.Collection> {
        val needle = LocalTrackMatcher.normalize(query)
        val compactNeedle = LocalTrackMatcher.compact(needle)
        if (needle.length < 2) return emptyList()
        val tokens = needle.split(' ').filter { it.isNotEmpty() }
        return playlists
            .mapNotNull { playlist ->
                val norm = LocalTrackMatcher.normalize(playlist.name)
                val compact = LocalTrackMatcher.compact(norm)
                val bucket =
                    LocalTrackMatcher.fieldMatchBucket(needle, compactNeedle, tokens, norm, compact)
                        ?: return@mapNotNull null
                bucket to playlist
            }
            .sortedWith(compareBy<Pair<Int, Playlist>> { it.first }.thenBy { it.second.name.lowercase() })
            .map { (_, playlist) ->
                val countLabel = if (playlist.trackCount == 1) "1 song" else "${playlist.trackCount} songs"
                HomeItem.Collection(
                    browseId = LOCAL_PLAYLIST_PREFIX + playlist.id,
                    title = playlist.name,
                    subtitle = "Local · $countLabel",
                    artworkUrl = playlist.artworkUrl ?: covers[playlist.id],
                    kind = CollectionKind.PLAYLIST,
                )
            }
    }

    /** Merges local playlists first and online playlists underneath, deduplicating only by browseId per source. */
    fun mergePlaylists(
        localPlaylists: List<HomeItem.Collection>,
        onlinePlaylists: List<HomeItem.Collection>,
    ): List<HomeItem.Collection> {
        return localPlaylists.distinctBy { it.browseId } + onlinePlaylists.distinctBy { it.browseId }
    }

    private fun trackRelevanceBucket(
        needle: String,
        compactNeedle: String,
        tokens: List<String>,
        track: Track,
    ): Int {
        val nt = LocalTrackMatcher.normalize(track.title)
        val na = LocalTrackMatcher.normalize(track.artist)
        val nb = LocalTrackMatcher.normalize(track.album)
        val titleBucket =
            LocalTrackMatcher.fieldMatchBucket(needle, compactNeedle, tokens, nt, LocalTrackMatcher.compact(nt))
        if (titleBucket != null) return titleBucket
        val artistBucket =
            LocalTrackMatcher.fieldMatchBucket(needle, compactNeedle, tokens, na, LocalTrackMatcher.compact(na))
        if (artistBucket != null) return 10 + artistBucket
        val albumBucket =
            LocalTrackMatcher.fieldMatchBucket(needle, compactNeedle, tokens, nb, LocalTrackMatcher.compact(nb))
        if (albumBucket != null) return 20 + albumBucket
        return 30
    }
}
