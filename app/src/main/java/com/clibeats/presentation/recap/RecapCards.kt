@file:Suppress("FunctionNaming", "ktlint:standard:function-naming", "MagicNumber", "LongMethod", "TooManyFunctions")

package com.clibeats.presentation.recap

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.clibeats.R
import com.clibeats.presentation.recap.RecapColors.Blue
import com.clibeats.presentation.recap.RecapColors.Cream
import com.clibeats.presentation.recap.RecapColors.Ink
import com.clibeats.presentation.recap.RecapColors.Lavender
import com.clibeats.presentation.recap.RecapColors.Lime
import com.clibeats.presentation.recap.RecapColors.Muted
import com.clibeats.presentation.recap.RecapColors.Orange
import com.clibeats.presentation.recap.RecapColors.Pink
import com.clibeats.presentation.recap.RecapColors.Surface
import java.text.NumberFormat
import java.time.DayOfWeek
import java.time.Month
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.roundToInt

internal const val RECAP_PAGES = 4

private val LocalRecapScale = staticCompositionLocalOf { 1f }
private val TrackPalette = listOf(Lime, Pink, Lavender, Orange, Cream)
private val ArtistPalette = listOf(Pink, Lime, Orange, Lavender, Cream)

/** Layout units are designed against a 360dp wide card and scale with the real width, so nothing overflows. */
@Composable
private fun rdp(value: Float): Dp = (value * LocalRecapScale.current).dp

@Composable
private fun rsp(value: Float): TextUnit = with(LocalDensity.current) { rdp(value).toSp() }

/** One full-screen recap card. It fills its parent exactly and never scrolls. */
@Composable
internal fun RecapCard(
    recap: Recap,
    page: Int,
    modifier: Modifier = Modifier,
) {
    BoxWithConstraints(modifier.fillMaxSize()) {
        val scale = minOf(maxWidth.value / 360f, maxHeight.value / 640f).coerceIn(0.75f, 1.35f)
        CompositionLocalProvider(LocalRecapScale provides scale) {
            Column(
                Modifier.fillMaxSize().padding(horizontal = rdp(16f)).padding(top = rdp(4f), bottom = rdp(8f)),
                verticalArrangement = Arrangement.spacedBy(rdp(10f)),
            ) {
                when (page) {
                    0 -> SummaryPage(recap)
                    1 ->
                        RankingPage(
                            R.string.recap_tracks,
                            stringResource(R.string.recap_tracks_hint, recap.year, recap.songs.size),
                            recap.songs,
                            TrackPalette,
                        )
                    2 ->
                        RankingPage(
                            R.string.recap_artists,
                            stringResource(R.string.recap_artists_hint, recap.year, recap.artists.size),
                            recap.artists,
                            ArtistPalette,
                        )
                    else -> RhythmPage(recap)
                }
                Footer(recap.year, page)
            }
        }
    }
}

@Composable
private fun Tile(
    color: Color,
    index: Int,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier.recapTile(index).clip(RoundedCornerShape(rdp(22f))).background(color).padding(rdp(14f)),
        content = content,
    )
}

@Composable
private fun Label(
    text: String,
    color: Color,
) = Text(
    text.uppercase(),
    color = color,
    fontSize = rsp(10f),
    fontWeight = FontWeight.Bold,
    letterSpacing = 1.sp,
    maxLines = 1,
)

@Composable
private fun Headline(
    text: String,
    color: Color,
    size: Float,
    modifier: Modifier = Modifier,
    maxLines: Int = 1,
) = Text(
    text,
    modifier,
    color = color,
    fontSize = rsp(size),
    lineHeight = rsp(size * 1.05f),
    fontWeight = FontWeight.Black,
    maxLines = maxLines,
    overflow = TextOverflow.Ellipsis,
)

@Composable
private fun Counter(
    value: Int,
    color: Color,
    size: Float,
) {
    val grow = LocalRecapMotion.current.grow
    val format = NumberFormat.getIntegerInstance()
    Headline(format.format((value * grow()).roundToInt()), color, size)
}

@Composable
private fun Header(
    title: String,
    subtitle: String,
) {
    Column(Modifier.recapTile(0)) {
        Text(
            title,
            color = Color.White,
            fontSize = rsp(36f),
            lineHeight = rsp(38f),
            fontWeight = FontWeight.Black,
            maxLines = 1,
        )
        Text(subtitle, color = Muted, fontSize = rsp(12f), maxLines = 1)
    }
}

@Composable
private fun Footer(
    year: Int,
    page: Int,
) {
    Row(Modifier.fillMaxWidth().recapTile(7), Arrangement.SpaceBetween) {
        Text(stringResource(R.string.recap_brand, year), color = Muted, fontSize = rsp(11f))
        Text(stringResource(R.string.recap_position, page + 1, RECAP_PAGES), color = Muted, fontSize = rsp(11f))
    }
}

@Composable
private fun ColumnScope.SummaryPage(recap: Recap) {
    val activity = recap.activity
    val locale = Locale.getDefault()
    val mood = stringResource(listenerMood(activity))
    val style = stringResource(listeningStyle(recap))
    Header(
        stringResource(R.string.recap_my_year, recap.year),
        stringResource(R.string.recap_tagline_detail, mood, style),
    )
    Row(Modifier.fillMaxWidth().weight(1.5f), Arrangement.spacedBy(rdp(10f))) {
        Tile(Lime, 1, Modifier.weight(1.65f).fillMaxHeight()) {
            Label(stringResource(R.string.recap_plays_label), Ink)
            Counter(recap.plays, Ink, 46f)
            Spacer(Modifier.weight(1f))
            Bars(activity.months, Ink, Modifier.fillMaxWidth().height(rdp(44f)), activity.bestMonth - 1)
        }
        Tile(Pink, 2, Modifier.weight(1f).fillMaxHeight()) {
            Label(stringResource(R.string.recap_streak_label), Ink)
            Counter(activity.longestStreak, Ink, 46f)
            Headline(stringResource(R.string.recap_days_in_row), Ink, 13f, maxLines = 2)
            Spacer(Modifier.weight(1f))
            Dots(minOf(activity.longestStreak, 7), Ink)
        }
    }
    Row(Modifier.fillMaxWidth().weight(0.95f), Arrangement.spacedBy(rdp(10f))) {
        val month =
            if (activity.bestMonth == 0) "-" else Month.of(activity.bestMonth).getDisplayName(TextStyle.SHORT, locale)
        val day =
            if (activity.bestDay == 0) "-" else DayOfWeek.of(activity.bestDay).getDisplayName(TextStyle.SHORT, locale)
        Tile(Lavender, 3, Modifier.weight(1f).fillMaxHeight()) {
            Label(stringResource(R.string.recap_best_month), Ink)
            Spacer(Modifier.weight(1f))
            Headline(month, Ink, 27f)
        }
        Tile(Orange, 4, Modifier.weight(1f).fillMaxHeight()) {
            Label(stringResource(R.string.recap_best_day), Ink)
            Spacer(Modifier.weight(1f))
            Headline(day, Ink, 27f)
        }
        Tile(Blue, 5, Modifier.weight(1f).fillMaxHeight()) {
            Label(stringResource(R.string.recap_artists_label), Color.White)
            Spacer(Modifier.weight(1f))
            Counter(recap.artists.size, Color.White, 27f)
        }
    }
    Tile(Surface, 6, Modifier.fillMaxWidth().weight(1.05f)) {
        Label(stringResource(R.string.recap_top_track), Muted)
        Headline(recap.songs.firstOrNull()?.name.orEmpty(), Color.White, 22f, maxLines = 2)
        Spacer(Modifier.weight(1f))
        Label(stringResource(R.string.recap_mood_vibe), Muted)
        Headline("$mood · ${stringResource(listenerType(activity))}", Lime, 16f)
    }
}

@Composable
private fun ColumnScope.RankingPage(
    title: Int,
    subtitle: String,
    list: List<Ranking>,
    palette: List<Color>,
) {
    Header(stringResource(title), subtitle)
    val top = list.firstOrNull()
    Tile(palette[0], 1, Modifier.fillMaxWidth().weight(2.2f)) {
        Label("#1", Ink)
        Spacer(Modifier.weight(1f))
        Headline(top?.name.orEmpty(), Ink, 30f, maxLines = 3)
        Headline(
            top?.let { "%,d".format(it.plays) + " " + stringResource(R.string.recap_plays_unit) }.orEmpty(),
            Ink,
            15f,
        )
    }
    val rest = list.drop(1).take(4)
    val most = (top?.plays ?: 1).coerceAtLeast(1)
    rest.forEachIndexed { i, entry ->
        Tile(palette[(i + 1) % palette.size], i + 2, Modifier.fillMaxWidth().weight(0.9f)) {
            Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
                Headline((i + 2).toString(), Ink, 26f, Modifier.width(rdp(34f)))
                Column(Modifier.weight(1f)) {
                    Headline(entry.name, Ink, 16f, maxLines = 2)
                    Meter(entry.plays / most.toFloat(), Ink)
                }
                Headline(entry.plays.toString(), Ink, 20f, Modifier.padding(start = rdp(10f)))
            }
        }
    }
    repeat(4 - rest.size) { Spacer(Modifier.weight(0.9f)) }
}

@Composable
private fun ColumnScope.RhythmPage(recap: Recap) {
    val activity = recap.activity
    val mood = stringResource(listenerMood(activity))
    val style = stringResource(listeningStyle(recap))
    Header(
        stringResource(R.string.recap_rhythm),
        stringResource(R.string.recap_rhythm_detail, mood, style),
    )
    Tile(Lime, 1, Modifier.fillMaxWidth().weight(1.6f)) {
        Label(stringResource(R.string.recap_busiest_hour), Ink)
        val hour = activity.busiestHour
        val label = if (hour < 0) "-" else "${if (hour % 12 == 0) 12 else hour % 12} ${if (hour < 12) "AM" else "PM"}"
        Headline(label, Ink, 46f)
        Spacer(Modifier.weight(1f))
        Bars(activity.hours, Ink, Modifier.fillMaxWidth().height(rdp(70f)), hour)
    }
    Row(Modifier.fillMaxWidth().weight(1.3f), Arrangement.spacedBy(rdp(10f))) {
        Tile(Cream, 2, Modifier.weight(1.4f).fillMaxHeight()) {
            Label(stringResource(R.string.recap_active_days), Ink)
            Counter(activity.activeDays, Ink, 40f)
            Spacer(Modifier.weight(1f))
            Heat(activity.months, Orange, Modifier.fillMaxWidth().height(rdp(54f)))
        }
        Tile(Blue, 3, Modifier.weight(1f).fillMaxHeight()) {
            Label(stringResource(R.string.recap_streak_label), Color.White)
            Counter(activity.longestStreak, Color.White, 40f)
            Headline(stringResource(R.string.recap_days_in_row), Color.White, 13f, maxLines = 2)
        }
    }
    Row(Modifier.fillMaxWidth().weight(1f), Arrangement.spacedBy(rdp(10f))) {
        val perDay = if (activity.activeDays == 0) 0 else (recap.plays / activity.activeDays.toFloat()).roundToInt()
        Tile(Pink, 4, Modifier.weight(1f).fillMaxHeight()) {
            Label(stringResource(R.string.recap_per_day), Ink)
            Spacer(Modifier.weight(1f))
            Counter(perDay, Ink, 36f)
        }
        Tile(Orange, 5, Modifier.weight(1f).fillMaxHeight()) {
            Label(stringResource(R.string.recap_tracks_label), Ink)
            Spacer(Modifier.weight(1f))
            Counter(recap.songs.size, Ink, 36f)
        }
    }
}

@Composable
private fun Bars(
    values: List<Int>,
    color: Color,
    modifier: Modifier,
    highlight: Int = -1,
) {
    val grow = LocalRecapMotion.current.grow
    Canvas(modifier) {
        val most = (values.maxOrNull() ?: 0).coerceAtLeast(1)
        val gap = size.width * 0.018f
        val width = (size.width - gap * (values.size - 1)) / values.size
        val floor = 2.dp.toPx()
        values.forEachIndexed { i, value ->
            val height = (size.height * value / most * grow()).coerceAtLeast(floor)
            drawRoundRect(
                if (i == highlight) color else color.copy(alpha = 0.35f),
                Offset(i * (width + gap), size.height - height),
                Size(width, height),
                CornerRadius(width / 3),
            )
        }
    }
}

@Composable
private fun Heat(
    values: List<Int>,
    color: Color,
    modifier: Modifier,
) {
    val grow = LocalRecapMotion.current.grow
    Canvas(modifier) {
        val most = (values.maxOrNull() ?: 0).coerceAtLeast(1)
        val columns = 6
        val rows = (values.size + columns - 1) / columns
        val gap = 4.dp.toPx()
        val cell = minOf((size.width - gap * (columns - 1)) / columns, (size.height - gap * (rows - 1)) / rows)
        values.forEachIndexed { i, value ->
            val level = (value / most.toFloat() * grow()).coerceIn(0f, 1f)
            drawRoundRect(
                color.copy(alpha = 0.15f + 0.85f * level),
                Offset((i % columns) * (cell + gap), (i / columns) * (cell + gap)),
                Size(cell, cell),
                CornerRadius(cell / 4),
            )
        }
    }
}

@Composable
private fun Dots(
    count: Int,
    color: Color,
) {
    val grow = LocalRecapMotion.current.grow
    Canvas(Modifier.fillMaxWidth().height(rdp(10f))) {
        val gap = 4.dp.toPx()
        val width = (size.width - gap * 6) / 7
        repeat(7) { i ->
            val on = i < count && i < grow() * 7.5f
            drawRoundRect(
                color.copy(alpha = if (on) 1f else 0.22f),
                Offset(i * (width + gap), 0f),
                Size(width, size.height),
                CornerRadius(size.height / 2),
            )
        }
    }
}

@Composable
private fun Meter(
    fraction: Float,
    color: Color,
) {
    val grow = LocalRecapMotion.current.grow
    Canvas(Modifier.fillMaxWidth().padding(top = rdp(5f)).height(rdp(4f))) {
        drawRoundRect(color.copy(alpha = 0.2f), Offset.Zero, size, CornerRadius(size.height / 2))
        val filled = Size(size.width * fraction * grow(), size.height)
        drawRoundRect(color, Offset.Zero, filled, CornerRadius(size.height / 2))
    }
}
