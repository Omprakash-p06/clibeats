package com.clibeats.presentation.component

import android.content.Context
import android.content.Intent
import com.clibeats.domain.model.Track
import com.clibeats.util.TrackLinks

/**
 * Opens Android's share sheet for [track], sharing the accurate YouTube Music URL for online
 * songs or the song title & artist for local tracks.
 */
fun shareTrack(
    context: Context,
    track: Track,
) {
    val send =
        Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, TrackLinks.shareSubject(track))
            putExtra(Intent.EXTRA_TEXT, TrackLinks.shareText(track))
        }
    runCatching {
        context.startActivity(Intent.createChooser(send, "Share song"))
    }
}
