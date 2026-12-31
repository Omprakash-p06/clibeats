package com.clibeats.util

import com.clibeats.domain.model.Track
import com.clibeats.domain.provider.ProviderId

/**
 * Resolves canonical external share/playback URLs for tracks.
 */
object TrackLinks {
    const val YOUTUBE_MUSIC_PROVIDER_ID = "youtube_music"
    const val LOCAL_PROVIDER_ID = "local"
    const val YOUTUBE_MUSIC_WATCH_BASE = "https://music.youtube.com/watch?v="

    /** Returns the clean YouTube video ID for an online YouTube Music track, or null for local/invalid tracks. */
    fun youtubeVideoId(track: Track): String? {
        val isYouTube =
            track.providerId != LOCAL_PROVIDER_ID &&
                (
                    track.providerId == YOUTUBE_MUSIC_PROVIDER_ID ||
                        track.id.startsWith("$YOUTUBE_MUSIC_PROVIDER_ID${ProviderId.SEPARATOR}")
                )
        return if (!isYouTube) {
            null
        } else {
            ProviderId.rawSourceId(YOUTUBE_MUSIC_PROVIDER_ID, track.id).trim().takeIf { id ->
                id.isNotEmpty() && id.all { ch -> ch.isLetterOrDigit() || ch == '_' || ch == '-' }
            }
        }
    }

    /** Returns the accurate YouTube Music watch URL for [track], or null if it is not a YouTube Music track. */
    fun youtubeMusicUrl(track: Track): String? = youtubeVideoId(track)?.let { "$YOUTUBE_MUSIC_WATCH_BASE$it" }

    /** Subject line used when sharing [track] via Android's share sheet. */
    fun shareSubject(track: Track): String {
        return if (track.artist.isNotBlank()) "${track.title} — ${track.artist}" else track.title
    }

    /**
     * Text body shared via `Intent.ACTION_SEND`: accurate YouTube Music link for online songs,
     * title & artist for local tracks.
     */
    fun shareText(track: Track): String = youtubeMusicUrl(track) ?: shareSubject(track)
}
