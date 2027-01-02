package com.clibeats.presentation.player

import android.graphics.drawable.BitmapDrawable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.palette.graphics.Palette
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.pow

/**
 * Colours taken from the album art: [accent] for controls, [tint] for the background, and [coverColors]
 * (the main colours of the cover itself, which shows blurred behind the screen) to keep text readable.
 */
data class ArtworkColors(
    val accent: Color,
    val tint: Color,
    val coverColors: List<Color> = emptyList(),
)

internal data class SwatchSample(
    val rgb: Int,
    val population: Int,
)

/**
 * Picks colours from [artworkUrl] (the small cached thumbnail is enough). Keeps the previous song's
 * colours until the new ones are ready, so the screen fades between them instead of flashing the theme.
 * Returns null for no artwork, monochrome covers, or covers without a visually prominent color.
 */
@Composable
fun rememberArtworkColors(
    artworkUrl: String?,
    lightTheme: Boolean,
): ArtworkColors? {
    val context = LocalContext.current
    var colors by remember { mutableStateOf<ArtworkColors?>(null) }
    LaunchedEffect(artworkUrl, lightTheme) {
        if (artworkUrl == null) {
            colors = null
            return@LaunchedEffect
        }
        val request =
            ImageRequest
                .Builder(context)
                .data(artworkUrl)
                .size(PALETTE_SOURCE_PX)
                .allowHardware(false)
                .build()
        val bitmap = ((context.imageLoader.execute(request) as? SuccessResult)?.drawable as? BitmapDrawable)?.bitmap
        colors =
            bitmap?.let {
                withContext(Dispatchers.Default) {
                    colorsFrom(Palette.from(it).maximumColorCount(PALETTE_COLORS).generate(), lightTheme)
                }
            }
    }
    return colors
}

@Suppress("ReturnCount")
private fun colorsFrom(
    palette: Palette,
    lightTheme: Boolean,
): ArtworkColors? {
    val samples = palette.swatches.map { SwatchSample(it.rgb, it.population) }
    val picked = pickVisibleHighlightSwatch(samples) ?: return null
    val deep = palette.darkMutedSwatch ?: palette.darkVibrantSwatch ?: palette.dominantSwatch
    val tintRgb = deep?.rgb ?: picked.rgb
    val accent = formatAccentColor(picked.rgb, lightTheme)
    val cover =
        listOfNotNull(
            palette.dominantSwatch?.rgb,
            picked.rgb,
            palette.lightVibrantSwatch?.rgb,
            palette.mutedSwatch?.rgb,
        ).distinct().map(::Color)
    return ArtworkColors(
        accent = accent,
        tint = Color(tintRgb),
        coverColors = cover,
    )
}

/**
 * Picks the most visually prominent highlighting color from [samples], ignoring tiny dark specks
 * (e.g. a 0.5% dark-blue pixel cluster the human eye cannot see) by requiring a minimum visible area
 * share ([MIN_VISIBLE_SHARE]), minimum perceived brightness ([MIN_VISIBLE_VALUE]), saturation, and chroma.
 */
internal fun pickVisibleHighlightSwatch(samples: List<SwatchSample>): SwatchSample? {
    val totalPopulation = samples.sumOf { it.population.coerceAtLeast(0) }
    if (totalPopulation <= 0) return null
    return samples
        .asSequence()
        .filter { sample ->
            val share = sample.population.toFloat() / totalPopulation.toFloat()
            if (share < MIN_VISIBLE_SHARE) return@filter false
            val hsv = rgbToHsv(sample.rgb)
            hsv[1] >= MIN_SATURATION && hsv[2] >= MIN_VISIBLE_VALUE && chromaOf(sample.rgb) >= MIN_CHROMA
        }
        .maxByOrNull { sample ->
            val share = sample.population.toDouble() / totalPopulation.toDouble()
            val hsv = rgbToHsv(sample.rgb)
            val areaWeight = share.pow(AREA_EXPONENT)
            val vibrancyWeight = VIBRANCY_BASE + VIBRANCY_SCALE * hsv[1]
            val brightnessWeight = BRIGHTNESS_BASE + BRIGHTNESS_SCALE * hsv[2]
            areaWeight * vibrancyWeight * brightnessWeight
        }
}

private fun formatAccentColor(
    rgb: Int,
    lightTheme: Boolean,
): Color {
    val hsv = FloatArray(HSV_SIZE)
    android.graphics.Color.colorToHSV(rgb, hsv)
    hsv[1] = hsv[1].coerceAtLeast(ACCENT_MIN_SATURATION)
    hsv[2] = if (lightTheme) hsv[2].coerceIn(LIGHT_MIN_VALUE, LIGHT_MAX_VALUE) else hsv[2].coerceAtLeast(DARK_MIN_VALUE)
    return Color(android.graphics.Color.HSVToColor(hsv))
}

/** Pure-Kotlin RGB → HSV helper (works in JVM unit tests without Android Color mocks). */
private fun rgbToHsv(rgb: Int): FloatArray {
    val r = ((rgb shr RED_SHIFT) and BYTE_MASK) / CHANNEL_MAX
    val g = ((rgb shr GREEN_SHIFT) and BYTE_MASK) / CHANNEL_MAX
    val b = (rgb and BYTE_MASK) / CHANNEL_MAX
    val max = maxOf(r, g, b)
    val min = minOf(r, g, b)
    val delta = max - min
    val sat = if (max == 0f) 0f else delta / max
    return floatArrayOf(0f, sat, max)
}

/** Visible colour, 0 (grey, black or white) to 1: the spread between the strongest and weakest channel. */
private fun chromaOf(rgb: Int): Float {
    val r = (rgb shr RED_SHIFT) and BYTE_MASK
    val g = (rgb shr GREEN_SHIFT) and BYTE_MASK
    val b = rgb and BYTE_MASK
    return (maxOf(r, g, b) - minOf(r, g, b)) / CHANNEL_MAX
}

private const val PALETTE_SOURCE_PX = 128
private const val HSV_SIZE = 3
private const val PALETTE_COLORS = 16
private const val MIN_VISIBLE_SHARE = 0.04f
private const val MIN_VISIBLE_VALUE = 0.24f
private const val MIN_SATURATION = 0.22f
private const val MIN_CHROMA = 0.16f
private const val AREA_EXPONENT = 0.65
private const val VIBRANCY_BASE = 0.35
private const val VIBRANCY_SCALE = 0.65
private const val BRIGHTNESS_BASE = 0.35
private const val BRIGHTNESS_SCALE = 0.65
private const val ACCENT_MIN_SATURATION = 0.45f
private const val DARK_MIN_VALUE = 0.78f
private const val LIGHT_MIN_VALUE = 0.38f
private const val LIGHT_MAX_VALUE = 0.58f
private const val CHANNEL_MAX = 255f
private const val RED_SHIFT = 16
private const val GREEN_SHIFT = 8
private const val BYTE_MASK = 0xFF
