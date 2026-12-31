@file:Suppress("FunctionNaming", "ktlint:standard:function-naming", "MagicNumber", "LongMethod")

package com.clibeats.presentation.recap

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.clibeats.R
import com.clibeats.presentation.theme.AccentColor
import com.clibeats.presentation.theme.CliBeatsBackgroundDark
import kotlinx.coroutines.launch
import kotlin.math.abs

@Composable
internal fun RecapScreen(
    recap: Recap,
    close: () -> Unit,
) {
    val state = rememberPagerState { if (recap.artists.isEmpty()) 2 else 3 }
    val scope = rememberCoroutineScope()
    HorizontalPager(
        state,
        Modifier.fillMaxSize().background(CliBeatsBackgroundDark).navigationBarsPadding(),
    ) { page ->
        RecapPage(
            recap,
            page,
            close,
            next = { scope.launch { state.animateScrollToPage((page + 1) % state.pageCount) } },
            modifier =
                Modifier.graphicsLayer {
                    val distance = abs(state.getOffsetDistanceInPages(page)).coerceAtMost(1f)
                    scaleX = 1f - distance * 0.1f
                    scaleY = scaleX
                    alpha = 1f - distance * 0.5f
                },
        )
    }
}

@Composable
internal fun RecapPage(
    recap: Recap,
    page: Int,
    close: () -> Unit,
    next: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val paper = listOf(AccentColor.LIME, AccentColor.LAVENDER, AccentColor.ORANGE)[page].color
    val ink = CliBeatsBackgroundDark
    val list = if (page == 1) recap.songs else recap.artists
    val heading = listOf(R.string.recap_total, R.string.recap_tracks, R.string.recap_artists)[page]
    val last = page == if (recap.artists.isEmpty()) 1 else 2
    BoxWithConstraints(modifier.fillMaxSize().background(paper).statusBarsPadding()) {
        val height = maxHeight
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = height).padding(22.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                Text(stringResource(R.string.recap_brand, recap.year), color = ink, fontWeight = FontWeight.Bold)
                Text(stringResource(R.string.recap_close), Modifier.clickable(onClick = close).padding(14.dp), ink)
            }
            Text(
                stringResource(heading),
                color = ink,
                fontSize = 49.sp,
                lineHeight = 49.sp,
                fontWeight = FontWeight.Black,
            )
            RecordArt(
                page,
                ink,
                Modifier.fillMaxWidth().height(if (page == 0) height * 0.4f else height * 0.25f),
            )
            if (page == 0) {
                Column {
                    Text(
                        pluralStringResource(R.plurals.recap_plays, recap.plays, recap.plays),
                        color = ink,
                        fontSize = 47.sp,
                        fontWeight = FontWeight.Black,
                    )
                    val songs = recap.songs.size
                    val artists = recap.artists.size
                    Text(
                        stringResource(
                            R.string.recap_counts,
                            pluralStringResource(R.plurals.recap_track_count, songs, songs),
                            pluralStringResource(R.plurals.recap_artist_count, artists, artists),
                        ),
                        color = ink,
                    )
                }
            } else {
                Column {
                    list.take(5).forEachIndexed { index, entry ->
                        Row(
                            Modifier.fillMaxWidth().padding(vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text((index + 1).toString(), Modifier.width(32.dp), ink)
                            Text(
                                entry.name,
                                Modifier.weight(1f).padding(end = 8.dp),
                                ink,
                                fontWeight = FontWeight.Bold,
                                fontSize = 19.sp,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(entry.plays.toString(), color = ink)
                        }
                    }
                }
            }
            Text(stringResource(R.string.recap_source), color = ink, fontSize = 12.sp)
            Row(
                Modifier.fillMaxWidth().background(ink).clickable(onClick = next).padding(18.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    stringResource(R.string.recap_position, page + 1, if (recap.artists.isEmpty()) 2 else 3),
                    color = paper,
                )
                Text(stringResource(if (last) R.string.recap_replay else R.string.recap_next), color = paper)
            }
        }
    }
}

@Composable
private fun RecordArt(
    page: Int,
    ink: Color,
    modifier: Modifier,
) {
    val spin =
        rememberInfiniteTransition(label = "Record").animateFloat(
            0f,
            360f,
            infiniteRepeatable(tween(30000, easing = LinearEasing)),
            label = "Rotation",
        )
    Canvas(modifier.graphicsLayer { rotationZ = spin.value }) {
        val radius = size.minDimension * 0.45f
        val hot = if (page == 2) AccentColor.LIME.color else AccentColor.MAGENTA.color
        repeat(24) { i ->
            rotate(i * 15f) {
                when (page) {
                    0 ->
                        drawOval(
                            ink,
                            center - Offset(radius, radius * 0.22f),
                            Size(radius * 2, radius * 0.44f),
                            style = Stroke(radius * 0.035f),
                        )
                    1 ->
                        drawCircle(
                            ink,
                            radius * 0.38f,
                            center + Offset(radius * 0.65f, 0f),
                            style = Stroke(3.dp.toPx()),
                        )
                    else ->
                        drawLine(
                            ink,
                            center,
                            center + Offset(radius * if (i % 2 == 0) 1f else 0.72f, 0f),
                            radius * 0.13f,
                        )
                }
            }
        }
        drawCircle(ink, radius * 0.48f)
        drawCircle(hot, radius * 0.36f)
        drawCircle(ink, radius * 0.08f)
    }
}
