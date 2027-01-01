@file:Suppress("ktlint:standard:function-naming", "MagicNumber")

package com.clibeats.presentation.player

import android.graphics.drawable.Drawable
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.clibeats.domain.model.Track
import com.clibeats.presentation.theme.LocalAccentColor
import com.clibeats.util.ARTWORK_FULL_PX
import com.clibeats.util.ARTWORK_THUMB_PX
import com.clibeats.util.artworkUrlFor

private const val ART_CROSSFADE_MS = 450
private const val FALLBACK_ART_PX = 480
private const val WIDE_THUMBNAIL_RATIO = 1.25f

/**
 * One cover in the queue pager: cached thumbnail underneath, high-res image crossfading in above it.
 * Music-video / widescreen YouTube thumbnails display cleanly cropped as a square cover by default;
 * double-tapping toggles full uncropped landscape framing without interfering with left/right swipes.
 */
@Suppress("FunctionNaming", "LongMethod")
@Composable
internal fun ArtworkPage(track: Track) {
    var fallback by remember(track.artworkUrl) { mutableStateOf(false) }
    var detectedWide by remember(track.id, track.artworkUrl) {
        mutableStateOf(isLikelyVideoThumbnailUrl(track.artworkUrl))
    }
    var landscapeMode by remember(track.id, track.artworkUrl) { mutableStateOf(false) }
    val context = LocalContext.current
    val artSize = if (fallback) FALLBACK_ART_PX else ARTWORK_FULL_PX
    val artUrl = artworkUrlFor(track.artworkUrl, artSize)
    val thumbUrl = artworkUrlFor(track.artworkUrl, ARTWORK_THUMB_PX)
    val hiResRequest =
        remember(artUrl) {
            ImageRequest.Builder(context).data(artUrl).crossfade(ART_CROSSFADE_MS).build()
        }
    val showLandscape = detectedWide && landscapeMode
    val contentScale = if (showLandscape) ContentScale.Fit else ContentScale.Crop
    val accent = LocalAccentColor.current
    val tapModifier =
        if (detectedWide) {
            Modifier.pointerInput(track.id, track.artworkUrl) {
                detectTapGestures(onDoubleTap = { landscapeMode = !landscapeMode })
            }
        } else {
            Modifier
        }

    Box(
        modifier =
            Modifier
                .fillMaxSize()
                .background(if (showLandscape) Color.Black else Color.Transparent)
                .then(tapModifier),
        contentAlignment = Alignment.Center,
    ) {
        if (thumbUrl != null && !showLandscape) {
            AsyncImage(
                model = thumbUrl,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
        val primaryUrl = artUrl ?: thumbUrl
        if (primaryUrl != null) {
            val model: Any = if (primaryUrl == artUrl) hiResRequest else primaryUrl
            AsyncImage(
                model = model,
                onSuccess = { success ->
                    if (isWideDrawable(success.result.drawable)) detectedWide = true
                },
                onError = { if (!fallback) fallback = true },
                contentDescription = null,
                contentScale = contentScale,
                modifier = Modifier.fillMaxSize(),
            )
        }
        if (detectedWide) {
            ArtworkAspectBadge(
                landscapeMode = landscapeMode,
                accent = accent,
                modifier = Modifier.align(Alignment.BottomEnd),
            )
        }
    }
}

private fun isWideDrawable(drawable: Drawable): Boolean {
    val w = drawable.intrinsicWidth
    val h = drawable.intrinsicHeight
    return w > 0 && h > 0 && (w.toFloat() / h.toFloat()) > WIDE_THUMBNAIL_RATIO
}

private fun isLikelyVideoThumbnailUrl(url: String?): Boolean {
    if (url.isNullOrBlank()) return false
    val lower = url.lowercase()
    return "ytimg.com" in lower || "img.youtube.com" in lower
}

@Suppress("FunctionNaming")
@Composable
private fun ArtworkAspectBadge(
    landscapeMode: Boolean,
    accent: Color,
    modifier: Modifier = Modifier,
) {
    Text(
        text = if (landscapeMode) "[ 16:9 ]" else "[ 1:1 ]",
        style = MaterialTheme.typography.labelSmall,
        color = accent,
        modifier =
            modifier
                .padding(8.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(Color.Black.copy(alpha = 0.65f))
                .border(1.dp, accent.copy(alpha = 0.6f), RoundedCornerShape(4.dp))
                .padding(horizontal = 6.dp, vertical = 2.dp),
    )
}
