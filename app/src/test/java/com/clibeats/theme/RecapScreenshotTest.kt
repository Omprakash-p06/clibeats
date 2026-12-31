@file:Suppress("MagicNumber")

package com.clibeats.theme

import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import com.clibeats.presentation.recap.Ranking
import com.clibeats.presentation.recap.Recap
import com.clibeats.presentation.recap.RecapPage
import com.clibeats.presentation.theme.CliBeatsTheme
import org.junit.Rule
import org.junit.Test

class RecapScreenshotTest {
    @get:Rule
    val paparazzi = Paparazzi(deviceConfig = DeviceConfig.PIXEL_5)

    @Test
    fun year() {
        val songs = listOf("Night Bus", "Copper Sky", "Static Bloom", "Half Light", "Long Way Home")
        val artists = listOf("Radio Arcade", "Mira Vale", "Palm Theory", "North Window", "Cobalt Sun")
        val data =
            Recap(
                2026,
                2136,
                List(312) { Ranking(songs.getOrNull(it).orEmpty(), 114 - it.coerceAtMost(5) * 13) },
                List(86) { Ranking(artists.getOrNull(it).orEmpty(), 218 - it.coerceAtMost(5) * 29) },
            )
        repeat(3) { page ->
            paparazzi.snapshot(name = "page$page") {
                CliBeatsTheme { RecapPage(data, page, {}, {}) }
            }
        }
    }
}
