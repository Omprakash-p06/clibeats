package com.clibeats.theme

import com.clibeats.presentation.recap.computeActivity
import com.clibeats.presentation.recap.recapSeasonFor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

class RecapSeasonTest {
    @Test
    fun recapOpensNearNewYearAndClosesAfterEightDays() {
        assertNull(recapSeasonFor(LocalDate.parse("2026-12-14")))
        assertEquals(2026, recapSeasonFor(LocalDate.parse("2026-12-15"))?.year)
        assertEquals(2026, recapSeasonFor(LocalDate.parse("2026-12-31"))?.year)
        assertEquals(2026, recapSeasonFor(LocalDate.parse("2027-01-01"))?.year)
        assertEquals(2026, recapSeasonFor(LocalDate.parse("2027-01-08"))?.year)
        assertNull(recapSeasonFor(LocalDate.parse("2027-01-09")))
        assertNull(recapSeasonFor(LocalDate.parse("2027-07-01")))
    }

    @Test
    fun activityFindsStreakPeaksAndActiveDays() {
        val plays =
            listOf(
                "2026-08-03T20:10:00Z",
                "2026-08-04T20:40:00Z",
                "2026-08-05T20:05:00Z",
                "2026-08-05T09:00:00Z",
                "2026-10-01T22:00:00Z",
            ).map { Instant.parse(it).toEpochMilli() }
        val activity = computeActivity(plays, ZoneOffset.UTC)
        assertEquals(4, activity.activeDays)
        assertEquals(3, activity.longestStreak)
        assertEquals(8, activity.bestMonth)
        assertEquals(20, activity.busiestHour)
        assertEquals(3, activity.hours[20])
        assertEquals(4, activity.months[7])
    }

    @Test
    fun emptyHistoryHasNoActivity() {
        val activity = computeActivity(emptyList(), ZoneOffset.UTC)
        assertEquals(0, activity.activeDays)
        assertEquals(-1, activity.busiestHour)
    }
}
