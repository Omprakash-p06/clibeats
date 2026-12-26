@file:Suppress("MagicNumber")

package com.clibeats.presentation.player

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp

/**
 * Responsive vertical and horizontal metrics for Now Playing, computed from the safe-area container size
 * (after status bar, cutout, and gesture/3-button navigation bar insets) and font scale.
 *
 * Tall screens with gesture navigation keep the spacious layout (`compact ≈ 0`); shorter, higher-density, or
 * 3-button-nav screens smoothly tighten non-artwork chrome so the square album art stays full-width and
 * consistent across devices instead of shrinking into a small centered box.
 */
internal data class NowPlayingLayout(
    val horizontalPadding: Dp,
    val headerVerticalPadding: Dp,
    val playingFromTopPadding: Dp,
    val headerSourceHeight: Dp,
    val afterHeaderGap: Dp,
    val afterArtworkGap: Dp,
    val qualityPillTopGap: Dp,
    val afterInfoGap: Dp,
    val waveformFullHeight: Dp,
    val waveformLyricsHeight: Dp,
    val afterWaveformGap: Dp,
    val volumeRowHeight: Dp,
    val bottomRowBottomPadding: Dp,
    val playButtonSize: Dp,
    val skipButtonSize: Dp,
    val playIconSize: Dp,
    val skipIconSize: Dp,
    val titleScaleFactor: Float,
)

internal fun nowPlayingLayout(
    availableWidth: Dp,
    availableHeight: Dp,
    fontScale: Float = 1f,
): NowPlayingLayout {
    val widthT = ((availableWidth.value - NARROW_WIDTH_DP) / (WIDE_WIDTH_DP - NARROW_WIDTH_DP)).coerceIn(0f, 1f)
    val horizontalPadding = lerp(20.dp, 24.dp, widthT)
    val contentWidth = (availableWidth - horizontalPadding * 2).coerceAtLeast(0.dp)
    val fontExtraDp = ((fontScale - 1f).coerceAtLeast(0f) * FONT_SCALE_EXTRA_DP).dp
    // Vertical budget left for header, metadata, waveform, volume, and bottom actions around a full-width square cover.
    val chromeBudget = availableHeight - contentWidth - fontExtraDp
    val compact =
        ((SPACIOUS_CHROME_BUDGET_DP - chromeBudget.value) / (SPACIOUS_CHROME_BUDGET_DP - COMPACT_CHROME_BUDGET_DP))
            .coerceIn(0f, 1f)
    return NowPlayingLayout(
        horizontalPadding = horizontalPadding,
        headerVerticalPadding = lerp(8.dp, 2.dp, compact),
        playingFromTopPadding = lerp(10.dp, 4.dp, compact),
        headerSourceHeight = lerp(64.dp, 50.dp, compact),
        afterHeaderGap = lerp(4.dp, 2.dp, compact),
        afterArtworkGap = lerp(20.dp, 10.dp, compact),
        qualityPillTopGap = lerp(8.dp, 4.dp, compact),
        afterInfoGap = lerp(16.dp, 6.dp, compact),
        waveformFullHeight = lerp(176.dp, 118.dp, compact),
        waveformLyricsHeight = lerp(124.dp, 104.dp, compact),
        afterWaveformGap = lerp(24.dp, 6.dp, compact),
        volumeRowHeight = lerp(48.dp, 38.dp, compact),
        bottomRowBottomPadding = lerp(4.dp, 0.dp, compact),
        playButtonSize = lerp(72.dp, 64.dp, compact),
        skipButtonSize = lerp(56.dp, 50.dp, compact),
        playIconSize = lerp(40.dp, 36.dp, compact),
        skipIconSize = lerp(32.dp, 28.dp, compact),
        titleScaleFactor = 1f - 0.08f * compact,
    )
}

private const val NARROW_WIDTH_DP = 360f
private const val WIDE_WIDTH_DP = 400f
private const val SPACIOUS_CHROME_BUDGET_DP = 500f
private const val COMPACT_CHROME_BUDGET_DP = 375f
private const val FONT_SCALE_EXTRA_DP = 80f
