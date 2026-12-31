@file:Suppress("ForbiddenImport", "FunctionNaming", "ktlint:standard:function-naming", "MagicNumber")

package com.clibeats.presentation.recap

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.clibeats.R
import com.clibeats.data.local.dao.HistoryDao
import com.clibeats.presentation.component.TuiButton
import com.clibeats.presentation.theme.AccentColor
import com.clibeats.presentation.theme.CliBeatsBackgroundDark
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import java.time.LocalDate
import java.time.ZoneId
import javax.inject.Inject

internal fun isRecapSeason(date: LocalDate): Boolean {
    return date.monthValue == 12 || (date.monthValue == 1 && date.dayOfMonth <= 7)
}

internal data class Ranking(
    val name: String,
    val plays: Int,
)

internal data class Recap(
    val year: Int,
    val plays: Int,
    val songs: List<Ranking>,
    val artists: List<Ranking>,
)

@HiltViewModel
internal class RecapViewModel
    @Inject
    constructor(
        history: HistoryDao,
    ) : ViewModel() {
        private val today = LocalDate.now()
        val year = if (today.monthValue == 12) today.year else today.year - 1
        private val start = LocalDate.of(year, 1, 1)
        private val zone = ZoneId.systemDefault()
        private val end = start.plusYears(1).atStartOfDay(zone).toInstant().toEpochMilli()
        val recap =
            history.getPlaysSinceAsFlow(start.atStartOfDay(zone).toInstant().toEpochMilli() - 1)
                .map { rows ->
                    val counts = rows.filter { it.playedAt < end }.groupingBy { it.songId }.eachCount()
                    val tracks = counts.keys.chunked(500).flatMap { history.getSongsByIds(it) }
                    val songs = tracks.map { Ranking(it.title, counts.getValue(it.id)) }
                    val artists =
                        tracks.filter { it.artist.isNotBlank() }.groupBy { it.artist }.map { (artist, group) ->
                            Ranking(artist, group.sumOf { counts.getValue(it.id) })
                        }
                    Recap(year, counts.values.sum(), songs.ranked(), artists.ranked())
                }.catch { emit(Recap(year, -1, emptyList(), emptyList())) }
                .flowOn(Dispatchers.IO)

        private fun List<Ranking>.ranked() = sortedWith(compareByDescending<Ranking> { it.plays }.thenBy { it.name })
    }

@Composable
internal fun RecapRoute(viewModel: RecapViewModel = hiltViewModel()) {
    var open by rememberSaveable { mutableStateOf(false) }
    if (isRecapSeason(LocalDate.now())) {
        Column(
            Modifier.fillMaxWidth()
                .padding(bottom = 14.dp)
                .background(AccentColor.LIME.color)
                .clickable(role = Role.Button) { open = true }
                .padding(20.dp),
        ) {
            Text(
                stringResource(R.string.recap_brand, viewModel.year),
                color = CliBeatsBackgroundDark,
                fontWeight = FontWeight.Bold,
            )
            Text(
                stringResource(R.string.recap_banner, viewModel.year),
                color = CliBeatsBackgroundDark,
                fontSize = 28.sp,
                lineHeight = 32.sp,
                fontWeight = FontWeight.Black,
                modifier = Modifier.padding(top = 12.dp),
            )
        }
    } else {
        TuiButton(stringResource(R.string.recap_open, viewModel.year), Modifier.fillMaxWidth()) { open = true }
    }
    if (open) {
        Dialog(
            onDismissRequest = { open = false },
            properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
        ) {
            val state by viewModel.recap.collectAsStateWithLifecycle(null)
            val data = state
            when {
                data == null -> Text(stringResource(R.string.recap_loading))
                data.plays < 0 -> TuiButton(stringResource(R.string.recap_failed)) { open = false }
                data.songs.isEmpty() -> TuiButton(stringResource(R.string.recap_empty, data.year)) { open = false }
                else -> RecapScreen(data) { open = false }
            }
        }
    }
}
