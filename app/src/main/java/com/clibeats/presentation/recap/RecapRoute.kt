@file:Suppress(
    "ForbiddenImport",
    "MatchingDeclarationName",
    "FunctionNaming",
    "ktlint:standard:function-naming",
    "MagicNumber",
    "LongMethod",
)

package com.clibeats.presentation.recap

import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.view.ViewGroup
import android.view.WindowManager
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.clibeats.R
import com.clibeats.data.local.dao.HistoryDao
import com.clibeats.presentation.component.TuiButton
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import java.time.LocalDate
import java.time.ZoneId
import javax.inject.Inject

@HiltViewModel
internal class RecapViewModel
    @Inject
    constructor(
        history: HistoryDao,
    ) : ViewModel() {
        private val today = LocalDate.now()

        /** Null outside the recap season, when the entry point is hidden. */
        val season = recapSeasonFor(today)
        private val year = season?.year ?: (today.year - 1)
        private val zone = ZoneId.systemDefault()
        private val start = LocalDate.of(year, 1, 1).atStartOfDay(zone).toInstant().toEpochMilli()
        private val end = LocalDate.of(year + 1, 1, 1).atStartOfDay(zone).toInstant().toEpochMilli()
        val recap =
            history.getPlaysSinceAsFlow(start - 1)
                .map { rows ->
                    val inYear = rows.filter { it.playedAt in start until end }
                    val counts = inYear.groupingBy { it.songId }.eachCount()
                    val tracks = counts.keys.chunked(500).flatMap { history.getSongsByIds(it) }
                    val songs = tracks.map { Ranking(it.title, counts.getValue(it.id)) }
                    val artists =
                        tracks.filter { it.artist.isNotBlank() }.groupBy { it.artist }.map { (artist, group) ->
                            Ranking(artist, group.sumOf { counts.getValue(it.id) })
                        }
                    Recap(
                        year,
                        inYear.size,
                        songs.ranked(),
                        artists.ranked(),
                        computeActivity(inYear.map { it.playedAt }, zone),
                    )
                }.catch { emit(Recap(year, -1, emptyList(), emptyList())) }
                .flowOn(Dispatchers.Default)

        private fun List<Ranking>.ranked() = sortedWith(compareByDescending<Ranking> { it.plays }.thenBy { it.name })
    }

/** Entry point on Home: a full-width banner that appears around New Year and disappears a week later. */
@Composable
internal fun RecapRoute(viewModel: RecapViewModel = hiltViewModel()) {
    val season = viewModel.season ?: return
    var open by rememberSaveable { mutableStateOf(false) }
    Column(
        Modifier.fillMaxWidth()
            .padding(bottom = 14.dp)
            .clip(RoundedCornerShape(22.dp))
            .background(RecapColors.Lime)
            .clickable(role = Role.Button) { open = true }
            .padding(20.dp),
    ) {
        Text(
            stringResource(R.string.recap_brand, season.year),
            color = RecapColors.Ink,
            fontWeight = FontWeight.Bold,
        )
        Text(
            stringResource(R.string.recap_banner, season.year),
            color = RecapColors.Ink,
            fontSize = 28.sp,
            lineHeight = 32.sp,
            fontWeight = FontWeight.Black,
            modifier = Modifier.padding(top = 12.dp),
        )
    }
    val density = LocalDensity.current
    val rootInsets = ViewCompat.getRootWindowInsets(LocalView.current)?.getInsets(WindowInsetsCompat.Type.systemBars())
    val systemBars =
        with(density) {
            PaddingValues(
                top = (rootInsets?.top ?: 0).toDp(),
                bottom = (rootInsets?.bottom ?: 0).toDp(),
            )
        }
    if (open) {
        Dialog(
            onDismissRequest = { open = false },
            properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
        ) {
            EdgeToEdgeDialog()
            val state by viewModel.recap.collectAsStateWithLifecycle(null)
            val data = state
            when {
                data == null ->
                    RecapFallbackSurface(systemBars) {
                        Text(stringResource(R.string.recap_loading), color = RecapColors.Lime)
                    }
                data.plays < 0 ->
                    RecapFallbackSurface(systemBars) {
                        TuiButton(stringResource(R.string.recap_failed)) { open = false }
                    }
                data.songs.isEmpty() ->
                    RecapFallbackSurface(systemBars) {
                        TuiButton(stringResource(R.string.recap_empty, data.year)) { open = false }
                    }
                else -> RecapScreen(data, systemBars) { open = false }
            }
        }
    }
}

@Composable
private fun RecapFallbackSurface(
    systemBars: PaddingValues,
    content: @Composable () -> Unit,
) {
    Box(
        modifier =
            Modifier
                .fillMaxSize()
                .background(RecapColors.Ink)
                .padding(systemBars)
                .padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        content()
    }
}

/** Lets the recap draw behind the system bars so its own inset padding places controls correctly. */
@Composable
private fun EdgeToEdgeDialog() {
    val window = (LocalView.current.parent as? DialogWindowProvider)?.window ?: return
    SideEffect {
        window.setBackgroundDrawable(ColorDrawable(android.graphics.Color.TRANSPARENT))
        window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        window.addFlags(
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        )
        window.decorView.setPadding(0, 0, 0, 0)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val attributes = window.attributes
            attributes.fitInsetsTypes = 0
            window.attributes = attributes
        }
    }
}
