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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.clibeats.presentation.layout.LockTabSwipe
import com.clibeats.presentation.theme.CliBeatsDivider
import com.clibeats.presentation.theme.CliBeatsSurface
import com.clibeats.presentation.theme.LocalAccentColor
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** Pure letter-index math for the CLI A–Z fast-scrollbar (unit-tested directly). */
internal object FastScrollIndex {
    val LETTERS: List<Char> = listOf('#') + ('A'..'Z')
    val LETTERS_DESC: List<Char> = ('Z' downTo 'A').toList() + '#'

    fun leadingBucket(label: String): Char {
        val ch = label.firstOrNull { it.isLetterOrDigit() } ?: return '#'
        val upper = ch.uppercaseChar()
        return if (upper in 'A'..'Z') upper else '#'
    }

    /**
     * Maps a drag [fraction] in `[0f, 1f]` to `(itemIndex, displayLetter)`.
     * - When [alphabetical] is true, jumps to the first item in that `#`/`A`–`Z` (or `Z`–`A`/`#` when
     *   [descending] is true) bucket, or nearest bucket.
     * - When [alphabetical] is false, scrubs proportionally and shows the leading letter of that item.
     */
    fun targetForFraction(
        fraction: Float,
        labels: List<String>,
        alphabetical: Boolean,
        descending: Boolean = false,
    ): Pair<Int, Char> {
        val clamped = fraction.coerceIn(0f, 1f)
        return when {
            labels.isEmpty() -> 0 to '#'
            !alphabetical -> {
                val idx = (clamped * labels.lastIndex).roundToInt().coerceIn(0, labels.lastIndex)
                idx to leadingBucket(labels[idx])
            }
            else -> alphabeticalTarget(clamped, labels, descending)
        }
    }

    private fun alphabeticalTarget(
        clampedFraction: Float,
        labels: List<String>,
        descending: Boolean,
    ): Pair<Int, Char> {
        val order = if (descending) LETTERS_DESC else LETTERS
        val bucketIdx = (clampedFraction * order.lastIndex).roundToInt().coerceIn(0, order.lastIndex)
        val wanted = order[bucketIdx]
        val exact = labels.indexOfFirst { leadingBucket(it) == wanted }
        val targetIdx =
            if (exact >= 0) {
                exact
            } else {
                val wantedOrd = order.indexOf(wanted)
                val atOrAfter = labels.indexOfFirst { order.indexOf(leadingBucket(it)) >= wantedOrd }
                if (atOrAfter >= 0) atOrAfter else labels.lastIndex
            }
        return targetIdx to wanted
    }
}

/**
 * Right-edge draggable CLI A–Z / Z–A fast-scrollbar for [LazyListState].
 * Only shown when [enabled] (alphabetical sorts) so non-alphabetical lists keep full width.
 */
@Composable
fun AlphabetFastScrollbar(
    listState: LazyListState,
    labels: List<String>,
    alphabetical: Boolean,
    modifier: Modifier = Modifier,
    enabled: Boolean = alphabetical,
    headerOffset: Int = 0,
    descending: Boolean = false,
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
        descending = descending,
        enabled = enabled,
        scrollFraction = scrollFraction,
        onJumpToIndex = { itemIdx ->
            scope.launch { listState.scrollToItem((itemIdx + headerOffset).coerceAtLeast(0)) }
        },
        modifier = modifier,
        content = content,
    )
}

/**
 * Right-edge draggable CLI A–Z / Z–A fast-scrollbar for [LazyGridState].
 * Only shown when [enabled] (alphabetical sorts) so non-alphabetical grids keep full width.
 */
@Composable
fun AlphabetFastScrollbar(
    gridState: LazyGridState,
    labels: List<String>,
    alphabetical: Boolean,
    modifier: Modifier = Modifier,
    enabled: Boolean = alphabetical,
    headerOffset: Int = 0,
    descending: Boolean = false,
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
        descending = descending,
        enabled = enabled,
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
    descending: Boolean,
    enabled: Boolean,
    scrollFraction: Float,
    onJumpToIndex: (Int) -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    val showRail = enabled && labels.size >= MIN_ITEMS_FOR_SCROLLBAR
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
                descending = descending,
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
    descending: Boolean,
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
                .padding(vertical = 10.dp),
    ) {
        val trackHeightPx = with(density) { maxHeight.toPx().coerceAtLeast(1f) }
        val thumbHeightPx = with(density) { THUMB_HEIGHT.toPx() }
        val bubbleSizePx = with(density) { BUBBLE_SIZE.toPx() }
        val bubbleShiftPx = with(density) { ((BUBBLE_SIZE - THUMB_HEIGHT) / 2).roundToPx() }
        val bubbleXOffsetPx = with(density) { (RAIL_TOUCH_WIDTH + 12.dp).roundToPx() }
        val usablePx = (trackHeightPx - thumbHeightPx).coerceAtLeast(1f)
        val fraction = if (dragging) dragFraction else scrollFraction
        val thumbOffsetY = (fraction.coerceIn(0f, 1f) * usablePx).roundToInt()

        fun scrubAt(yPx: Float) {
            val f = (yPx / trackHeightPx).coerceIn(0f, 1f)
            dragFraction = f
            val (targetIdx, letter) = FastScrollIndex.targetForFraction(f, labels, alphabetical, descending)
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
    thumbOffsetY: Int,
    accent: Color,
) {
    Box(
        modifier =
            Modifier
                .align(Alignment.CenterEnd)
                .padding(end = 4.dp)
                .fillMaxHeight()
                .width(2.dp)
                .clip(RoundedCornerShape(1.dp))
                .background(CliBeatsDivider),
    )
    Box(
        modifier =
            Modifier
                .align(Alignment.TopEnd)
                .offset { IntOffset(x = 0, y = thumbOffsetY) }
                .padding(end = 2.dp)
                .width(if (dragging) 6.dp else 4.dp)
                .height(THUMB_HEIGHT)
                .clip(RoundedCornerShape(3.dp))
                .background(if (dragging) accent else accent.copy(alpha = 0.78f)),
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
                    .clip(RoundedCornerShape(6.dp))
                    .background(CliBeatsSurface)
                    .border(1.5.dp, accent, RoundedCornerShape(6.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = letter.toString(),
                style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
                color = accent,
                textAlign = TextAlign.Center,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

private const val MIN_ITEMS_FOR_SCROLLBAR = 8
private val RAIL_TOUCH_WIDTH = 22.dp
private val CONTENT_END_CLEARANCE = 28.dp
private val THUMB_HEIGHT = 40.dp
private val BUBBLE_SIZE = 52.dp
