@file:Suppress("FunctionNaming", "ktlint:standard:function-naming", "MagicNumber", "LongMethod")

package com.clibeats.presentation.recap

import android.widget.Toast
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.clibeats.R
import com.clibeats.presentation.recap.RecapColors.Ink
import com.clibeats.presentation.recap.RecapColors.Lime
import com.clibeats.presentation.recap.RecapColors.Muted
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val SETTLE_MS = 1300L

@Composable
internal fun RecapScreen(
    recap: Recap,
    systemBars: PaddingValues = PaddingValues(),
    close: () -> Unit,
) {
    val state = rememberPagerState { RECAP_PAGES }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val capture = rememberGraphicsLayer()
    val intro = remember { Animatable(0f) }
    val grow = remember { List(RECAP_PAGES) { Animatable(0f) } }
    var saving by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) { intro.animateTo(1f, tween(900, easing = FastOutSlowInEasing)) }
    LaunchedEffect(state) {
        snapshotFlow { state.settledPage }.collectLatest { settled ->
            grow.forEachIndexed { i, value -> if (i != settled) value.snapTo(0f) }
            grow[settled].animateTo(1f, tween(1100, easing = FastOutSlowInEasing))
        }
    }

    @Suppress("TooGenericExceptionCaught")
    suspend fun saveCurrent(page: Int): Boolean =
        try {
            val bitmap = capture.toImageBitmap().asAndroidBitmap()
            val name = "clibeats-recap-${recap.year}-${page + 1}"
            withContext(Dispatchers.IO) { saveRecapImage(context, bitmap, name) }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }

    fun toast(message: Int) = Toast.makeText(context, message, Toast.LENGTH_SHORT).show()

    Column(Modifier.fillMaxSize().background(Ink)) {
        Column(
            Modifier
                .padding(top = systemBars.calculateTopPadding())
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            StoryBar(state)
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                Text(stringResource(R.string.recap_brand, recap.year), color = Muted, fontSize = 12.sp)
                Text(
                    stringResource(R.string.recap_close),
                    Modifier
                        .clickable(role = Role.Button, onClick = close)
                        .padding(vertical = 10.dp, horizontal = 6.dp),
                    Color.White,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
        Box(
            Modifier.weight(1f).fillMaxWidth()
                .drawWithContent {
                    capture.record { this@drawWithContent.drawContent() }
                    drawLayer(capture)
                }.background(Ink),
        ) {
            RecapBackdrop({ state.currentPage + state.currentPageOffsetFraction }, Modifier.fillMaxSize())
            HorizontalPager(state, Modifier.fillMaxSize(), userScrollEnabled = !saving) { page ->
                val motion =
                    remember(page) {
                        RecapMotion(
                            offset = { state.getOffsetDistanceInPages(page) },
                            intro = { intro.value },
                            grow = { grow[page].value },
                        )
                    }
                CompositionLocalProvider(LocalRecapMotion provides motion) { RecapCard(recap, page) }
            }
        }
        Row(
            Modifier
                .fillMaxWidth()
                .padding(bottom = systemBars.calculateBottomPadding().coerceAtLeast(12.dp))
                .padding(horizontal = 16.dp, vertical = 10.dp),
            Arrangement.spacedBy(8.dp),
        ) {
            ChromeButton(R.string.recap_save_card, Modifier.weight(1f), !saving) {
                scope.launch {
                    saving = true
                    try {
                        val ok = saveCurrent(state.currentPage)
                        toast(if (ok) R.string.recap_saved_one else R.string.recap_save_failed)
                    } finally {
                        saving = false
                    }
                }
            }
            ChromeButton(R.string.recap_save_all, Modifier.weight(1f), !saving) {
                scope.launch {
                    saving = true
                    try {
                        val ok = saveAll(state, ::saveCurrent)
                        toast(if (ok) R.string.recap_saved_all else R.string.recap_save_failed)
                    } finally {
                        saving = false
                    }
                }
            }
            ChromeButton(R.string.recap_next, Modifier.weight(1f), !saving, filled = true) {
                scope.launch {
                    state.animateScrollToPage(
                        (state.currentPage + 1) % RECAP_PAGES,
                        animationSpec = tween(700, easing = FastOutSlowInEasing),
                    )
                }
            }
        }
    }
}

/** Visits every card, waits for its animation to finish, and saves it. */
private suspend fun saveAll(
    state: PagerState,
    save: suspend (Int) -> Boolean,
): Boolean {
    val start = state.currentPage
    var ok = true
    for (page in 0 until RECAP_PAGES) {
        state.scrollToPage(page)
        delay(SETTLE_MS)
        ok = save(page) && ok
    }
    state.animateScrollToPage(start)
    return ok
}

@Composable
private fun StoryBar(state: PagerState) {
    Row(Modifier.fillMaxWidth().padding(bottom = 6.dp), Arrangement.spacedBy(4.dp)) {
        val current = state.currentPage
        repeat(RECAP_PAGES) { i ->
            Box(
                Modifier
                    .weight(1f)
                    .height(3.dp)
                    .background(if (i <= current) Lime else Color(0xFF333640), RoundedCornerShape(2.dp)),
            )
        }
    }
}

@Composable
private fun ChromeButton(
    label: Int,
    modifier: Modifier,
    enabled: Boolean,
    filled: Boolean = false,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(14.dp)
    Box(
        modifier
            .clip(shape)
            .then(if (filled) Modifier.background(Lime) else Modifier.border(1.dp, Lime.copy(alpha = 0.6f), shape))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(vertical = 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            stringResource(label),
            color =
                if (filled) {
                    Ink
                } else if (enabled) {
                    Lime
                } else {
                    Muted
                },
            fontWeight = FontWeight.Bold,
            fontSize = 12.sp,
            maxLines = 1,
        )
    }
}
