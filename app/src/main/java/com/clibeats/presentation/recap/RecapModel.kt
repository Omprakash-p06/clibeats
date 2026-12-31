package com.clibeats.presentation.recap

import androidx.annotation.StringRes
import androidx.compose.runtime.Immutable
import com.clibeats.R
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * The yearly recap is released automatically around New Year and withdrawn a little over a week later.
 *
 * It opens on December 15, so listeners see it as the year winds down, and closes after January 8.
 * The recap always covers the calendar year that is ending (or just ended).
 */
internal data class RecapSeason(
    val year: Int,
)

private const val DECEMBER = 12
private const val JANUARY = 1
private const val SEASON_START_DAY = 15
private const val SEASON_END_DAY = 8

internal fun recapSeasonFor(date: LocalDate): RecapSeason? =
    when {
        date.monthValue == DECEMBER && date.dayOfMonth >= SEASON_START_DAY -> RecapSeason(date.year)
        date.monthValue == JANUARY && date.dayOfMonth <= SEASON_END_DAY -> RecapSeason(date.year - 1)
        else -> null
    }

@Immutable
internal data class Ranking(
    val name: String,
    val plays: Int,
)

/** Listening rhythm derived from play timestamps. Month, day and hour fields are 0 or -1 when unknown. */
@Immutable
internal data class Activity(
    val activeDays: Int,
    val longestStreak: Int,
    /** 1 (January) to 12, or 0. */
    val bestMonth: Int,
    /** 1 (Monday) to 7 (Sunday), or 0. */
    val bestDay: Int,
    /** 0 to 23, or -1. */
    val busiestHour: Int,
    val hours: List<Int>,
    val months: List<Int>,
) {
    companion object {
        val EMPTY = Activity(0, 0, 0, 0, -1, List(HOURS) { 0 }, List(MONTHS) { 0 })
    }
}

@Immutable
internal data class Recap(
    val year: Int,
    val plays: Int,
    val songs: List<Ranking>,
    val artists: List<Ranking>,
    val activity: Activity = Activity.EMPTY,
)

private const val HOURS = 24
private const val MONTHS = 12
private const val DAYS = 7

internal fun computeActivity(
    timestamps: List<Long>,
    zone: ZoneId,
): Activity {
    if (timestamps.isEmpty()) return Activity.EMPTY
    val hours = IntArray(HOURS)
    val months = IntArray(MONTHS)
    val weekdays = IntArray(DAYS)
    val days = sortedSetOf<Long>()
    timestamps.forEach {
        val time = Instant.ofEpochMilli(it).atZone(zone)
        hours[time.hour]++
        months[time.monthValue - 1]++
        weekdays[time.dayOfWeek.value - 1]++
        days += time.toLocalDate().toEpochDay()
    }
    var longest = 0
    var run = 0
    var previous = Long.MIN_VALUE
    days.forEach { day ->
        run = if (day == previous + 1) run + 1 else 1
        longest = maxOf(longest, run)
        previous = day
    }
    return Activity(
        activeDays = days.size,
        longestStreak = longest,
        bestMonth = months.peak() + 1,
        bestDay = weekdays.peak() + 1,
        busiestHour = hours.peak(),
        hours = hours.toList(),
        months = months.toList(),
    )
}

private fun IntArray.peak(): Int = indexOf(max())

@StringRes
internal fun listenerType(activity: Activity): Int =
    when {
        activity.longestStreak >= LONG_STREAK -> R.string.recap_type_streak
        activity.busiestHour in EARLY_HOURS -> R.string.recap_type_early
        activity.busiestHour in DAY_HOURS -> R.string.recap_type_day
        activity.busiestHour in EVENING_HOURS -> R.string.recap_type_golden
        else -> R.string.recap_type_night
    }

@StringRes
internal fun listenerMood(activity: Activity): Int =
    when (activity.busiestHour) {
        in EARLY_HOURS -> R.string.recap_mood_early
        in DAY_HOURS -> R.string.recap_mood_day
        in EVENING_HOURS -> R.string.recap_mood_golden
        else -> R.string.recap_mood_night
    }

@StringRes
internal fun listeningStyle(recap: Recap): Int {
    val tracks = recap.songs.size.coerceAtLeast(1)
    return when {
        recap.plays >= STYLE_MIN_PLAYS && recap.plays / tracks >= REPEAT_THRESHOLD -> R.string.recap_style_repeat
        recap.artists.size >= EXPLORER_ARTISTS -> R.string.recap_style_explorer
        else -> R.string.recap_style_curator
    }
}

private const val LONG_STREAK = 14
private const val STYLE_MIN_PLAYS = 20
private const val REPEAT_THRESHOLD = 6
private const val EXPLORER_ARTISTS = 40
private val EARLY_HOURS = 5..10
private val DAY_HOURS = 11..16
private val EVENING_HOURS = 17..21
