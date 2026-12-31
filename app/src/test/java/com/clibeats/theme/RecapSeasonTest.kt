package com.clibeats.theme

import com.clibeats.presentation.recap.isRecapSeason
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class RecapSeasonTest {
    @Test
    fun bannerRunsThroughFirstWeekOfJanuary() {
        assertFalse(isRecapSeason(LocalDate.parse("2026-11-30")))
        assertTrue(isRecapSeason(LocalDate.parse("2026-12-01")))
        assertTrue(isRecapSeason(LocalDate.parse("2027-01-07")))
        assertFalse(isRecapSeason(LocalDate.parse("2027-01-08")))
    }
}
