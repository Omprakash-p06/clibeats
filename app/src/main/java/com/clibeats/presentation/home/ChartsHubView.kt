@file:Suppress(
    "ktlint:standard:function-naming",
    "FunctionNaming",
    "ForbiddenImport",
    "MagicNumber",
    "LongMethod",
)

package com.clibeats.presentation.home

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.TrendingUp
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.clibeats.data.home.HomeFeedRepository
import com.clibeats.domain.model.HomeItem
import com.clibeats.presentation.playlist.PlaylistViewMode
import com.clibeats.presentation.playlist.ViewModeBar
import com.clibeats.presentation.theme.CliBeatsBackground
import com.clibeats.presentation.theme.CliBeatsBorderInactive
import com.clibeats.presentation.theme.CliBeatsDivider
import com.clibeats.presentation.theme.CliBeatsSurface
import com.clibeats.presentation.theme.CliBeatsSurfaceVariant
import com.clibeats.presentation.theme.CliBeatsTextPrimary
import com.clibeats.presentation.theme.CliBeatsTextSecondary
import com.clibeats.presentation.theme.LocalAccentColor
import com.clibeats.util.ARTWORK_THUMB_PX
import com.clibeats.util.artworkUrlFor

/**
 * Full-screen Charts & Top 50 drill-down hub opened from Home's Browse & Discover tile.
 * Lists YouTube Music charts first, followed by daily-cached Spotify Top 50 charts when signed in,
 * with Small Grid, Large Grid, List, and Details view modes matching Playlists & Home.
 */
@Suppress("LongParameterList")
@Composable
internal fun ChartsHubView(
    charts: List<HomeItem.Collection>,
    isSignedIn: Boolean,
    viewMode: PlaylistViewMode = PlaylistViewMode.LIST,
    onSelectViewMode: (PlaylistViewMode) -> Unit = {},
    onBack: () -> Unit,
    onOpenChart: (HomeItem.Collection) -> Unit,
) {
    BackHandler(onBack = onBack)
    val accent = LocalAccentColor.current
    val (spotifyCharts, youtubeCharts) =
        charts.partition { it.browseId.startsWith(HomeFeedRepository.SPOTIFY_PREFIX) }

    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .background(CliBeatsBackground),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .background(CliBeatsSurface)
                    .padding(horizontal = 4.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(
                    imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                    contentDescription = "Back to Home",
                    tint = CliBeatsTextPrimary,
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "> CHARTS & TOP 50",
                    style = MaterialTheme.typography.titleMedium,
                    color = accent,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text =
                        if (charts.isEmpty()) {
                            "Loading live charts…"
                        } else {
                            "${charts.size} ${if (charts.size == 1) "chart" else "charts"} · updated daily"
                        },
                    style = MaterialTheme.typography.bodySmall,
                    color = CliBeatsTextSecondary,
                )
            }
        }
        HorizontalDivider(thickness = 1.dp, color = CliBeatsDivider)

        if (charts.isEmpty()) {
            Box(
                modifier = Modifier.fillMaxSize().padding(24.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "> No charts loaded yet. Pull refresh on Home to load charts.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = CliBeatsTextSecondary,
                )
            }
            return
        }

        Box(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
            ViewModeBar(label = "View", selected = viewMode, onSelect = onSelectViewMode)
        }

        LazyVerticalGrid(
            columns = GridCells.Fixed(viewMode.columns),
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(if (viewMode.isGrid) 10.dp else 0.dp),
            verticalArrangement = Arrangement.spacedBy(if (viewMode.isGrid) 12.dp else 8.dp),
        ) {
            if (youtubeCharts.isNotEmpty()) {
                item(key = "yt_charts_header", span = { GridItemSpan(maxLineSpan) }) {
                    ChartsSectionLabel(
                        title = "> YOUTUBE MUSIC CHARTS · ${youtubeCharts.size}",
                        subtitle = "Global, country & selected language charts",
                    )
                }
                items(youtubeCharts, key = { "yt_${it.browseId}" }) { chart ->
                    ChartHubItem(chart = chart, badge = "YT", viewMode = viewMode, onClick = { onOpenChart(chart) })
                }
            }

            if (spotifyCharts.isNotEmpty()) {
                item(key = "sp_charts_header", span = { GridItemSpan(maxLineSpan) }) {
                    Column {
                        Spacer(Modifier.height(8.dp))
                        ChartsSectionLabel(
                            title = "> SPOTIFY TOP 50 · ${spotifyCharts.size}",
                            subtitle = "Daily cached on device · 0 repeat searches",
                        )
                    }
                }
                items(spotifyCharts, key = { "sp_${it.browseId}" }) { chart ->
                    ChartHubItem(
                        chart = chart,
                        badge = "TOP 50",
                        viewMode = viewMode,
                        onClick = { onOpenChart(chart) },
                    )
                }
            } else if (!isSignedIn) {
                item(key = "sp_charts_hint", span = { GridItemSpan(maxLineSpan) }) {
                    Column(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .padding(top = 8.dp)
                                .clip(RoundedCornerShape(6.dp))
                                .background(CliBeatsSurface)
                                .border(1.dp, CliBeatsDivider, RoundedCornerShape(6.dp))
                                .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = "> SPOTIFY TOP 50 CHARTS",
                            style = MaterialTheme.typography.labelMedium,
                            color = accent,
                        )
                        Text(
                            text =
                                "Sign in with Google in Settings → Account to unlock daily-cached " +
                                    "Spotify Top 50 Global & regional charts.",
                            style = MaterialTheme.typography.bodySmall,
                            color = CliBeatsTextSecondary,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ChartsSectionLabel(
    title: String,
    subtitle: String,
) {
    val accent = LocalAccentColor.current
    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
            color = accent,
        )
        Text(
            text = subtitle,
            style = MaterialTheme.typography.labelSmall,
            color = CliBeatsTextSecondary,
        )
    }
}

@Composable
private fun ChartHubItem(
    chart: HomeItem.Collection,
    badge: String,
    viewMode: PlaylistViewMode,
    onClick: () -> Unit,
) {
    when (viewMode) {
        PlaylistViewMode.GRID_SMALL -> ChartHubTile(chart = chart, badge = badge, large = false, onClick = onClick)
        PlaylistViewMode.GRID_LARGE -> ChartHubTile(chart = chart, badge = badge, large = true, onClick = onClick)
        PlaylistViewMode.LIST -> ChartHubRow(chart = chart, badge = badge, details = false, onClick = onClick)
        PlaylistViewMode.DETAILS -> ChartHubRow(chart = chart, badge = badge, details = true, onClick = onClick)
    }
}

@Composable
private fun ChartHubTile(
    chart: HomeItem.Collection,
    badge: String,
    large: Boolean,
    onClick: () -> Unit,
) {
    val accent = LocalAccentColor.current
    val shape = RoundedCornerShape(6.dp)
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(shape)
                .background(CliBeatsSurface)
                .border(1.dp, CliBeatsBorderInactive, shape)
                .clickable(role = Role.Button, onClick = onClick)
                .padding(if (large) 8.dp else 6.dp),
    ) {
        Box(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .aspectRatio(1f)
                    .clip(RoundedCornerShape(4.dp))
                    .background(CliBeatsSurfaceVariant)
                    .border(1.dp, CliBeatsDivider, RoundedCornerShape(4.dp)),
            contentAlignment = Alignment.Center,
        ) {
            if (!chart.artworkUrl.isNullOrBlank()) {
                AsyncImage(
                    model = artworkUrlFor(chart.artworkUrl, ARTWORK_THUMB_PX * 3),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Icon(
                    imageVector = Icons.AutoMirrored.Outlined.TrendingUp,
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(if (large) 32.dp else 24.dp),
                )
            }
            Text(
                text = "[$badge]",
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                color = accent,
                modifier =
                    Modifier
                        .align(Alignment.TopStart)
                        .padding(4.dp)
                        .clip(RoundedCornerShape(3.dp))
                        .background(CliBeatsBackground.copy(alpha = 0.82f))
                        .padding(horizontal = 4.dp, vertical = 1.dp),
            )
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = chart.title,
            style =
                if (large) {
                    MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold)
                } else {
                    MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold)
                },
            color = CliBeatsTextPrimary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (large && chart.subtitle.isNotBlank()) {
            Text(
                text = chart.subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = CliBeatsTextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
    }
}

@Composable
private fun ChartHubRow(
    chart: HomeItem.Collection,
    badge: String,
    details: Boolean,
    onClick: () -> Unit,
) {
    val accent = LocalAccentColor.current
    val shape = RoundedCornerShape(6.dp)
    val coverSize: Dp = if (details) CHART_DETAILS_COVER_DP else CHART_COVER_DP
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(shape)
                .background(CliBeatsSurface)
                .border(1.dp, CliBeatsBorderInactive, shape)
                .clickable(role = Role.Button, onClick = onClick)
                .padding(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier =
                Modifier
                    .size(coverSize)
                    .clip(RoundedCornerShape(4.dp))
                    .background(CliBeatsSurfaceVariant)
                    .border(1.dp, CliBeatsDivider, RoundedCornerShape(4.dp)),
            contentAlignment = Alignment.Center,
        ) {
            if (!chart.artworkUrl.isNullOrBlank()) {
                AsyncImage(
                    model = artworkUrlFor(chart.artworkUrl, ARTWORK_THUMB_PX * 2),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Icon(
                    imageVector = Icons.AutoMirrored.Outlined.TrendingUp,
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(if (details) 30.dp else 24.dp),
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = "[$badge]",
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                    color = accent,
                    softWrap = false,
                )
                Text(
                    text = chart.title,
                    style =
                        if (details) {
                            MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold)
                        } else {
                            MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold)
                        },
                    color = CliBeatsTextPrimary,
                    maxLines = if (details) 2 else 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (chart.subtitle.isNotBlank()) {
                Text(
                    text = chart.subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = CliBeatsTextSecondary,
                    maxLines = if (details) 2 else 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
        Spacer(Modifier.width(8.dp))
        Text(
            text = "›",
            style = MaterialTheme.typography.titleLarge,
            color = accent,
        )
    }
}

private val CHART_COVER_DP = 56.dp
private val CHART_DETAILS_COVER_DP = 76.dp
