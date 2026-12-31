package com.clibeats.presentation.component

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class SongSwipeTest {
    @Test
    fun `drag for two actions is default and drag applies only to song rows`() {
        val defaults = com.clibeats.domain.model.GestureSettings()
        assertThat(defaults.dragSongs).isTrue()
        assertThat(songMode(defaults.dragSongs, true, false)).isEqualTo(SwipeMode.DISTANCE)
        assertThat(songMode(false, true, false)).isEqualTo(SwipeMode.STANDARD)
        assertThat(songMode(true, true, true)).isEqualTo(SwipeMode.STANDARD)
        assertThat(songMode(true, false, false)).isEqualTo(SwipeMode.STANDARD)
    }

    @Test
    fun `distance mode changes stage at 18 percent and 45 percent of the row`() {
        fun stage(px: Int) = swipeStage(px.toFloat(), 400, 72f, SwipeMode.DISTANCE)
        assertThat(stage(71)).isEqualTo(Stage.NONE)
        assertThat(stage(72)).isEqualTo(Stage.FIRST)
        assertThat(stage(179)).isEqualTo(Stage.FIRST)
        assertThat(stage(180)).isEqualTo(Stage.SECOND)
        assertThat(swipeStage(300f, 400, 72f, SwipeMode.DISTANCE, false)).isEqualTo(Stage.FIRST)
        assertThat(swipeStage(300f, 400, 72f, SwipeMode.STANDARD)).isEqualTo(Stage.FIRST)
    }
}
