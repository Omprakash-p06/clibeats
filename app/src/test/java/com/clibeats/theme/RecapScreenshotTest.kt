@file:Suppress("MagicNumber")

package com.clibeats.theme

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import com.clibeats.presentation.recap.Activity
import com.clibeats.presentation.recap.Ranking
import com.clibeats.presentation.recap.Recap
import com.clibeats.presentation.recap.RecapBackdrop
import com.clibeats.presentation.recap.RecapCard
import com.clibeats.presentation.recap.RecapColors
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
        val hours = List(24) { if (it in 18..23) 40 + it * 3 else (it * 7) % 23 }
        val months = listOf(120, 90, 80, 140, 160, 110, 150, 310, 220, 190, 170, 200)
        val data =
            Recap(
                2026,
                2136,
                List(312) { Ranking(songs.getOrNull(it).orEmpty(), 114 - it.coerceAtMost(5) * 13) },
                List(86) { Ranking(artists.getOrNull(it).orEmpty(), 218 - it.coerceAtMost(5) * 29) },
                Activity(143, 17, 8, 7, 20, hours, months),
            )
        repeat(4) { page ->
            paparazzi.snapshot(name = "page$page") {
                CliBeatsTheme {
                    Box(Modifier.fillMaxSize().background(RecapColors.Ink)) {
                        RecapBackdrop({ page.toFloat() })
                        RecapCard(data, page)
                    }
                }
            }
        }
    }
}
