@file:Suppress("MagicNumber")

package com.clibeats.presentation.player

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp

/**
 * Responsive vertical and horizontal metrics for Now Playing, computed from the safe-area container size
 * (after status bar, cutout, and gesture/3-button navigation bar insets) and font scale.
 *
 * Reserve space for the waveform and controls. The square cover can shrink below its 42% cap.
 */
internal data class NowPlayingLayout(
    val artworkLimit: Dp,
    val horizontalPadding: Dp,
    val headerVerticalPadding: Dp,
    val playingFromTopPadding: Dp,
    val headerSourceHeight: Dp,
    val afterHeaderGap: Dp,
    val afterArtworkGap: Dp,
    val maxInfoGap: Dp,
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

internal data class NowPlayingMiddlePlacement(
    val artTopPx: Int,
    val artSidePx: Int,
    val lyricsHeightPx: Int,
    val infoTopPx: Int,
)

/**
 * Places the square cover and the title/artist/quality block inside the safe vertical span between
 * the header and the waveform so the info block always sits at the exact vertical midpoint between
 * the cover's bottom edge and the waveform's top edge on every device and font scale.
 */
@Suppress("LongParameterList")
internal fun computeNowPlayingMiddlePlacement(
    containerWidthPx: Int,
    containerHeightPx: Int,
    infoHeightPx: Int,
    artworkLimitPx: Int,
    minInfoGapPx: Int,
    maxInfoGapPx: Int,
    lyricsProgress: Float,
    lyricsTopGapPx: Int,
    lyricsBottomGapPx: Int,
): NowPlayingMiddlePlacement {
    val t = lyricsProgress.coerceIn(0f, 1f)
    val clampedInfoH = infoHeightPx.coerceAtLeast(0)
    val artSide =
        minOf(
            containerWidthPx.coerceAtLeast(0),
            artworkLimitPx.coerceAtLeast(0),
            (containerHeightPx - clampedInfoH - minInfoGapPx * 2).coerceAtLeast(0),
        )
    val spareAfterArtAndInfo = (containerHeightPx - artSide - clampedInfoH).coerceAtLeast(0)
    val excessAboveMaxGap = (spareAfterArtAndInfo - maxInfoGapPx * 2).coerceAtLeast(0)
    val artTop = excessAboveMaxGap / 2
    val artBottom = artTop + artSide
    val betweenArtAndWaveform = (containerHeightPx - artBottom).coerceAtLeast(clampedInfoH)
    val normalInfoTop = artBottom + (betweenArtAndWaveform - clampedInfoH) / 2

    val lyricsInfoTop = (containerHeightPx - lyricsBottomGapPx - clampedInfoH).coerceAtLeast(0)
    val infoTop = (normalInfoTop + (lyricsInfoTop - normalInfoTop) * t).toInt()
    val currentTopGap = (minInfoGapPx + (lyricsTopGapPx - minInfoGapPx) * t).toInt()
    val lyricsHeight = (infoTop - currentTopGap).coerceAtLeast(0)

    return NowPlayingMiddlePlacement(
        artTopPx = artTop,
        artSidePx = artSide,
        lyricsHeightPx = lyricsHeight,
        infoTopPx = infoTop,
    )
}

internal fun nowPlayingLayout(
    availableWidth: Dp,
    availableHeight: Dp,
    fontScale: Float = 1f,
): NowPlayingLayout {
    val widthT = ((availableWidth.value - NARROW_WIDTH_DP) / (WIDE_WIDTH_DP - NARROW_WIDTH_DP)).coerceIn(0f, 1f)
    val horizontalPadding = lerp(20.dp, 24.dp, widthT)
    val contentWidth = (availableWidth - horizontalPadding * 2).coerceAtLeast(0.dp)
    val fontExtraDp = ((fontScale - 1f).coerceAtLeast(0f) * FONT_SCALE_EXTRA_DP).dp
    val artworkLimit = minOf(contentWidth, availableHeight * 0.42f)
    val chromeBudget = availableHeight - artworkLimit - fontExtraDp
    val compact =
        ((SPACIOUS_CHROME_BUDGET_DP - chromeBudget.value) / (SPACIOUS_CHROME_BUDGET_DP - COMPACT_CHROME_BUDGET_DP))
            .coerceIn(0f, 1f)
    return NowPlayingLayout(
        artworkLimit = artworkLimit,
        horizontalPadding = horizontalPadding,
        headerVerticalPadding = lerp(8.dp, 2.dp, compact),
        playingFromTopPadding = lerp(10.dp, 4.dp, compact),
        headerSourceHeight = lerp(64.dp, 50.dp, compact),
        afterHeaderGap = lerp(4.dp, 2.dp, compact),
        afterArtworkGap = lerp(12.dp, 8.dp, compact),
        maxInfoGap = 36.dp,
        qualityPillTopGap = lerp(8.dp, 4.dp, compact),
        afterInfoGap = lerp(12.dp, 8.dp, compact),
        waveformFullHeight = (availableHeight * 0.20f).coerceIn(116.dp, 192.dp),
        waveformLyricsHeight = (availableHeight * 0.145f).coerceIn(100.dp, 138.dp),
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
private const val SPACIOUS_CHROME_BUDGET_DP = 535f
private const val COMPACT_CHROME_BUDGET_DP = 425f
private const val FONT_SCALE_EXTRA_DP = 80f
