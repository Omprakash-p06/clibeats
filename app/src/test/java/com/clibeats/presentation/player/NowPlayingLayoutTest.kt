package com.clibeats.presentation.player

import androidx.compose.ui.unit.dp
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class NowPlayingLayoutTest {
    private fun estimatedArtworkWidthFill(
        widthDp: Float,
        heightDp: Float,
        fontScale: Float = 1f,
    ): Float {
        val layout = nowPlayingLayout(widthDp.dp, heightDp.dp, fontScale)
        val contentWidth = widthDp - layout.horizontalPadding.value * 2
        val header =
            layout.headerVerticalPadding.value * 2 + 4f + layout.playingFromTopPadding.value + (16f + 22f) * fontScale
        val titleBlock =
            (60f * layout.titleScaleFactor + 22f) * fontScale + layout.qualityPillTopGap.value + 24f
        val bottomActions = 48f + layout.bottomRowBottomPadding.value
        val chrome =
            header +
                layout.afterHeaderGap.value +
                layout.afterArtworkGap.value +
                titleBlock +
                layout.afterInfoGap.value +
                layout.waveformFullHeight.value +
                layout.afterWaveformGap.value +
                layout.volumeRowHeight.value +
                bottomActions
        val artworkSide = (heightDp - chrome).coerceAtMost(contentWidth).coerceAtLeast(0f)
        return artworkSide / contentWidth
    }

    @Test
    fun `Nothing Phone 1 keeps spacious layout and nearly full-width album art`() {
        val layout = nowPlayingLayout(411.dp, 852.dp)
        assertThat(layout.horizontalPadding).isEqualTo(24.dp)
        assertThat(layout.waveformFullHeight.value).isGreaterThan(165f)
        assertThat(estimatedArtworkWidthFill(411f, 852f)).isAtLeast(0.92f)
    }

    @Test
    fun `Realme 15 5G with 3-button nav bar keeps album art large and proportional`() {
        val layout = nowPlayingLayout(360.dp, 698.dp)
        assertThat(layout.horizontalPadding).isEqualTo(20.dp)
        assertThat(layout.waveformFullHeight.value).isAtLeast(118f)
        assertThat(layout.playButtonSize.value).isAtLeast(64f)
        // Previously shrunk to ~61% of content width; now stays > 92% even with a 2-line title.
        assertThat(estimatedArtworkWidthFill(360f, 698f)).isAtLeast(0.92f)
    }

    @Test
    fun `Realme 15 5G with gesture nav bar fills full artwork width`() {
        assertThat(estimatedArtworkWidthFill(360f, 726.dp.value)).isAtLeast(0.96f)
    }

    @Test
    fun `large system font scale still preserves large album art on compact screens`() {
        assertThat(estimatedArtworkWidthFill(360f, 698f, fontScale = 1.15f)).isAtLeast(0.88f)
    }
}
