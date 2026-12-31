package com.clibeats.theme

import com.clibeats.R
import com.clibeats.presentation.recap.Activity
import com.clibeats.presentation.recap.Ranking
import com.clibeats.presentation.recap.Recap
import com.clibeats.presentation.recap.computeActivity
import com.clibeats.presentation.recap.listenerMood
import com.clibeats.presentation.recap.listeningStyle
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

    @Test
    fun moodAndStyleReflectListeningPattern() {
        val nightActivity = Activity(20, 5, 8, 7, 23, List(24) { 0 }, List(12) { 0 })
        assertEquals(R.string.recap_mood_night, listenerMood(nightActivity))

        val explorer =
            Recap(
                2026,
                120,
                List(60) { Ranking("Song $it", 2) },
                List(45) { Ranking("Artist $it", 2) },
                nightActivity,
            )
        assertEquals(R.string.recap_style_explorer, listeningStyle(explorer))

        val repeat =
            Recap(
                2026,
                100,
                List(5) { Ranking("Song $it", 20) },
                List(3) { Ranking("Artist $it", 33) },
                nightActivity,
            )
        assertEquals(R.string.recap_style_repeat, listeningStyle(repeat))
    }
}
