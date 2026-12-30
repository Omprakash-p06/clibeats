@file:Suppress(
    "ktlint:standard:function-naming",
    "FunctionNaming",
    "MagicNumber",
    "LongParameterList",
    "MatchingDeclarationName",
)

package com.clibeats.presentation.component

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.clibeats.presentation.layout.LockTabSwipe
import com.clibeats.presentation.theme.CliBeatsDivider
import com.clibeats.presentation.theme.CliBeatsSurface
import com.clibeats.presentation.theme.CliBeatsTextSecondary
import com.clibeats.presentation.theme.LocalAccentColor
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** Pure letter-index math for the CLI A–Z fast-scrollbar (unit-tested directly). */
internal object FastScrollIndex {
    val LETTERS: List<Char> = listOf('#') + ('A'..'Z')
    private val GUIDE_TICKS: List<Char> = listOf('#', 'A', 'E', 'I', 'M', 'Q', 'U', 'Z')

    fun guideTicks(): List<Char> = GUIDE_TICKS

    fun leadingBucket(label: String): Char {
        val ch = label.firstOrNull { it.isLetterOrDigit() } ?: return '#'
        val upper = ch.uppercaseChar()
        return if (upper in 'A'..'Z') upper else '#'
    }

    /**
     * Maps a drag [fraction] in `[0f, 1f]` to `(itemIndex, displayLetter)`.
     * - When [alphabetical] is true, jumps to the first item in that `#`/`A`–`Z` bucket (or nearest bucket).
     * - When [alphabetical] is false, scrubs proportionally and shows the leading letter of that item.
     */
    fun targetForFraction(
        fraction: Float,
        labels: List<String>,
        alphabetical: Boolean,
    ): Pair<Int, Char> {
        val clamped = fraction.coerceIn(0f, 1f)
        return when {
            labels.isEmpty() -> 0 to '#'
            !alphabetical -> {
                val idx = (clamped * labels.lastIndex).roundToInt().coerceIn(0, labels.lastIndex)
                idx to leadingBucket(labels[idx])
            }
            else -> alphabeticalTarget(clamped, labels)
        }
    }

    private fun alphabeticalTarget(
        clampedFraction: Float,
        labels: List<String>,
    ): Pair<Int, Char> {
        val bucketIdx = (clampedFraction * LETTERS.lastIndex).roundToInt().coerceIn(0, LETTERS.lastIndex)
        val wanted = LETTERS[bucketIdx]
        val exact = labels.indexOfFirst { leadingBucket(it) == wanted }
        val targetIdx =
            if (exact >= 0) {
                exact
            } else {
                val wantedOrd = LETTERS.indexOf(wanted)
                val atOrAfter = labels.indexOfFirst { LETTERS.indexOf(leadingBucket(it)) >= wantedOrd }
                if (atOrAfter >= 0) atOrAfter else labels.lastIndex
            }
        return targetIdx to wanted
    }
}

/**
 * Right-edge draggable CLI fast-scrollbar for [LazyListState].
 * Dragging scrubs smoothly and displays a monospace `[ A ]`..`[ Z ]` / `[ # ]` popup beside the thumb.
 */
@Composable
fun AlphabetFastScrollbar(
    listState: LazyListState,
    labels: List<String>,
    alphabetical: Boolean,
    modifier: Modifier = Modifier,
    headerOffset: Int = 0,
    content: @Composable BoxScope.() -> Unit,
) {
    val scope = rememberCoroutineScope()
    val scrollFraction by remember(listState, labels.size, headerOffset) {
        derivedStateOf {
            if (labels.size <= 1) {
                0f
            } else {
                val visible = (listState.firstVisibleItemIndex - headerOffset).coerceIn(0, labels.lastIndex)
                visible.toFloat() / labels.lastIndex.toFloat()
            }
        }
    }
    FastScrollbarHost(
        labels = labels,
        alphabetical = alphabetical,
        scrollFraction = scrollFraction,
        onJumpToIndex = { itemIdx ->
            scope.launch { listState.scrollToItem((itemIdx + headerOffset).coerceAtLeast(0)) }
        },
        modifier = modifier,
        content = content,
    )
}

/**
 * Right-edge draggable CLI fast-scrollbar for [LazyGridState].
 */
@Composable
fun AlphabetFastScrollbar(
    gridState: LazyGridState,
    labels: List<String>,
    alphabetical: Boolean,
    modifier: Modifier = Modifier,
    headerOffset: Int = 0,
    content: @Composable BoxScope.() -> Unit,
) {
    val scope = rememberCoroutineScope()
    val scrollFraction by remember(gridState, labels.size, headerOffset) {
        derivedStateOf {
            if (labels.size <= 1) {
                0f
            } else {
                val visible = (gridState.firstVisibleItemIndex - headerOffset).coerceIn(0, labels.lastIndex)
                visible.toFloat() / labels.lastIndex.toFloat()
            }
        }
    }
    FastScrollbarHost(
        labels = labels,
        alphabetical = alphabetical,
        scrollFraction = scrollFraction,
        onJumpToIndex = { itemIdx ->
            scope.launch { gridState.scrollToItem((itemIdx + headerOffset).coerceAtLeast(0)) }
        },
        modifier = modifier,
        content = content,
    )
}

@Composable
private fun FastScrollbarHost(
    labels: List<String>,
    alphabetical: Boolean,
    scrollFraction: Float,
    onJumpToIndex: (Int) -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    val showRail = labels.size >= MIN_ITEMS_FOR_SCROLLBAR
    var dragging by remember { mutableStateOf(false) }

    LockTabSwipe(dragging)

    Box(modifier = modifier.fillMaxSize()) {
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(end = if (showRail) CONTENT_END_CLEARANCE else 0.dp),
            content = content,
        )
        if (showRail) {
            FastScrollbarRail(
                labels = labels,
                alphabetical = alphabetical,
                scrollFraction = scrollFraction,
                dragging = dragging,
                onDraggingChange = { dragging = it },
                onJumpToIndex = onJumpToIndex,
                modifier = Modifier.align(Alignment.CenterEnd),
            )
        }
    }
}

@Composable
private fun FastScrollbarRail(
    labels: List<String>,
    alphabetical: Boolean,
    scrollFraction: Float,
    dragging: Boolean,
    onDraggingChange: (Boolean) -> Unit,
    onJumpToIndex: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val accent = LocalAccentColor.current
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    var dragFraction by remember { mutableFloatStateOf(0f) }
    var activeLetter by remember { mutableStateOf<Char?>(null) }

    BoxWithConstraints(
        modifier =
            modifier
                .fillMaxHeight()
                .width(RAIL_TOUCH_WIDTH)
                .padding(vertical = 8.dp),
    ) {
        val trackHeightPx = with(density) { maxHeight.toPx().coerceAtLeast(1f) }
        val thumbHeightPx = with(density) { THUMB_HEIGHT.toPx() }
        val bubbleSizePx = with(density) { BUBBLE_SIZE.toPx() }
        val bubbleShiftPx = with(density) { 12.dp.roundToPx() }
        val bubbleXOffsetPx = with(density) { (RAIL_TOUCH_WIDTH + 10.dp).roundToPx() }
        val usablePx = (trackHeightPx - thumbHeightPx).coerceAtLeast(1f)
        val fraction = if (dragging) dragFraction else scrollFraction
        val thumbOffsetY = (fraction.coerceIn(0f, 1f) * usablePx).roundToInt()

        fun scrubAt(yPx: Float) {
            val f = (yPx / trackHeightPx).coerceIn(0f, 1f)
            dragFraction = f
            val (targetIdx, letter) = FastScrollIndex.targetForFraction(f, labels, alphabetical)
            if (letter != activeLetter) {
                activeLetter = letter
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            }
            onJumpToIndex(targetIdx)
        }

        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .fastScrollGesture(
                        key1 = labels,
                        key2 = alphabetical,
                        key3 = trackHeightPx,
                        onDraggingChange = onDraggingChange,
                        onScrub = ::scrubAt,
                    ),
        ) {
            RailVisuals(
                dragging = dragging,
                activeLetter = activeLetter,
                thumbOffsetY = thumbOffsetY,
                accent = accent,
            )
        }

        val maxBubbleY = (trackHeightPx - bubbleSizePx).roundToInt().coerceAtLeast(0)
        val bubbleOffsetY = (thumbOffsetY - bubbleShiftPx).coerceIn(0, maxBubbleY)
        FastScrollLetterBubble(
            visible = dragging && activeLetter != null,
            letter = activeLetter ?: '#',
            accent = accent,
            xOffsetPx = -bubbleXOffsetPx,
            yOffsetPx = bubbleOffsetY,
            modifier = Modifier.align(Alignment.TopEnd),
        )
    }
}

private fun Modifier.fastScrollGesture(
    key1: Any?,
    key2: Any?,
    key3: Any?,
    onDraggingChange: (Boolean) -> Unit,
    onScrub: (Float) -> Unit,
): Modifier =
    pointerInput(key1, key2, key3) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            onDraggingChange(true)
            onScrub(down.position.y)
            try {
                var active = true
                while (active) {
                    val event = awaitPointerEvent()
                    val change = event.changes.firstOrNull { it.id == down.id }
                    if (change == null || !change.pressed) {
                        active = false
                    } else {
                        change.consume()
                        onScrub(change.position.y)
                    }
                }
            } finally {
                onDraggingChange(false)
            }
        }
    }

@Composable
private fun BoxScope.RailVisuals(
    dragging: Boolean,
    activeLetter: Char?,
    thumbOffsetY: Int,
    accent: Color,
) {
    Box(
        modifier =
            Modifier
                .align(Alignment.CenterEnd)
                .padding(end = 3.dp)
                .fillMaxHeight()
                .width(2.dp)
                .background(CliBeatsDivider),
    )
    Column(
        modifier =
            Modifier
                .align(Alignment.CenterStart)
                .fillMaxHeight()
                .padding(start = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        FastScrollIndex.guideTicks().forEach { ch ->
            Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.Center) {
                Text(
                    text = ch.toString(),
                    style = MaterialTheme.typography.labelSmall,
                    color = if (dragging && activeLetter == ch) accent else CliBeatsTextSecondary.copy(alpha = 0.6f),
                )
            }
        }
    }
    Box(
        modifier =
            Modifier
                .align(Alignment.TopEnd)
                .offset { IntOffset(x = 0, y = thumbOffsetY) }
                .padding(end = 1.dp)
                .width(if (dragging) 5.dp else 4.dp)
                .height(THUMB_HEIGHT)
                .clip(RoundedCornerShape(2.dp))
                .background(if (dragging) accent else accent.copy(alpha = 0.72f)),
    )
}

@Composable
private fun FastScrollLetterBubble(
    visible: Boolean,
    letter: Char,
    accent: Color,
    xOffsetPx: Int,
    yOffsetPx: Int,
    modifier: Modifier = Modifier,
) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(),
        exit = fadeOut(),
        modifier = modifier.offset { IntOffset(x = xOffsetPx, y = yOffsetPx) },
    ) {
        Box(
            modifier =
                Modifier
                    .size(BUBBLE_SIZE)
                    .clip(RoundedCornerShape(4.dp))
                    .background(CliBeatsSurface)
                    .border(1.5.dp, accent, RoundedCornerShape(4.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = "[ $letter ]",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                color = accent,
            )
        }
    }
}

private const val MIN_ITEMS_FOR_SCROLLBAR = 8
private val RAIL_TOUCH_WIDTH = 24.dp
private val CONTENT_END_CLEARANCE = 22.dp
private val THUMB_HEIGHT = 36.dp
private val BUBBLE_SIZE = 54.dp
