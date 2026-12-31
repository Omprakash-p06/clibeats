@file:Suppress(
    "ktlint:standard:function-naming",
    "FunctionNaming",
    "MagicNumber",
    "LongMethod",
    "MatchingDeclarationName",
)

package com.clibeats.presentation.home

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.TrendingUp
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.NewReleases
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material.icons.rounded.LocalFireDepartment
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.clibeats.domain.model.CollectionKind
import com.clibeats.domain.model.ExploreArtist
import com.clibeats.domain.model.ExploreMix
import com.clibeats.domain.model.ExploreSection
import com.clibeats.domain.model.HomeItem
import com.clibeats.domain.model.Track
import com.clibeats.presentation.component.FastLongPress
import com.clibeats.presentation.theme.CliBeatsBorderInactive
import com.clibeats.presentation.theme.CliBeatsSurface
import com.clibeats.presentation.theme.CliBeatsTextSecondary
import com.clibeats.presentation.theme.LocalAccentColor
import com.clibeats.util.artworkUrlFor

internal class ExploreActions(
    val playMix: (tracks: List<Track>, index: Int, source: String) -> Unit,
    val songMenu: (Track) -> Unit,
    val openCollection: (HomeItem.Collection) -> Unit,
    val openChartsHub: () -> Unit = {},
    val editLanguages: () -> Unit,
    val rowState: ((String) -> LazyListState)? = null,
)

/** The 4 quick discovery tiles (New releases, Charts, Daily Mix, Languages) shown right below Recently Played. */
internal fun LazyListScope.browseDiscoverBoxes(
    explore: ExploreSection,
    languagesLabel: String,
    actions: ExploreActions,
) {
    item(key = "explore_browse_discover") {
        BrowseDiscoverSection(
            explore = explore,
            languagesLabel = languagesLabel,
            actions = actions,
        )
        Spacer(modifier = Modifier.height(14.dp))
    }
}

internal fun LazyListScope.exploreFreshFinds(
    explore: ExploreSection,
    playingTrackId: String?,
    actions: ExploreActions,
) {
    explore.freshFinds?.let { mix ->
        item(key = "explore_fresh_finds") {
            ExploreMixSection(
                mix = mix,
                playingTrackId = playingTrackId,
                rowState = actions.rowState?.invoke("explore_fresh"),
                actions = actions,
            )
            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

internal fun LazyListScope.exploreBecauseYouListen(
    explore: ExploreSection,
    playingTrackId: String?,
    actions: ExploreActions,
) {
    explore.becauseYouListenTo?.let { mix ->
        item(key = "explore_because_you_listen") {
            ExploreMixSection(
                mix = mix,
                playingTrackId = playingTrackId,
                rowState = actions.rowState?.invoke("explore_because"),
                actions = actions,
            )
            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

internal fun LazyListScope.exploreArtistsForYou(
    explore: ExploreSection,
    actions: ExploreActions,
) {
    if (explore.artistsForYou.isNotEmpty()) {
        item(key = "explore_artists_for_you") {
            ArtistsForYouSection(
                artists = explore.artistsForYou,
                rowState = actions.rowState?.invoke("explore_artists"),
                onOpen = actions.openCollection,
            )
            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

@Composable
private fun ArtistsForYouSection(
    artists: List<ExploreArtist>,
    rowState: LazyListState?,
    onOpen: (HomeItem.Collection) -> Unit,
) {
    val accent = LocalAccentColor.current
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = "Artists for you",
            style = MaterialTheme.typography.titleMedium,
            color = accent,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = "Your most replayed musicians",
            style = MaterialTheme.typography.labelSmall,
            color = CliBeatsTextSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(modifier = Modifier.height(10.dp))
        LazyRow(
            state = rowState ?: rememberLazyListState(),
            modifier = Modifier.fillMaxWidth().keepSwipesInRow(),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            items(artists, key = { it.collection.browseId }) { artist ->
                ExploreArtistTile(artist = artist, onClick = { onOpen(artist.collection) })
            }
        }
    }
}

@Composable
private fun ExploreArtistTile(
    artist: ExploreArtist,
    onClick: () -> Unit,
) {
    val accent = LocalAccentColor.current
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier =
            Modifier
                .width(ARTIST_TILE_DP)
                .clip(RoundedCornerShape(10.dp))
                .clickable(role = Role.Button, onClick = onClick)
                .padding(vertical = 2.dp),
    ) {
        Box(modifier = Modifier.size(ARTIST_AVATAR_DP)) {
            Box(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .border(
                            width = if (artist.isHot) 1.5.dp else 1.dp,
                            color = if (artist.isHot) accent.copy(alpha = 0.75f) else CliBeatsBorderInactive,
                            shape = CircleShape,
                        ),
                contentAlignment = Alignment.Center,
            ) {
                if (!artist.collection.artworkUrl.isNullOrBlank()) {
                    AsyncImage(
                        model = artworkUrlFor(artist.collection.artworkUrl, ARTIST_ART_PX),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    Text(
                        text = artist.collection.title.take(1).uppercase(),
                        style = MaterialTheme.typography.titleLarge,
                        color = accent,
                    )
                }
            }
            if (artist.isHot) {
                Box(
                    modifier =
                        Modifier
                            .align(Alignment.BottomEnd)
                            .size(HOT_BADGE_DP)
                            .clip(CircleShape)
                            .background(accent)
                            .border(1.5.dp, MaterialTheme.colorScheme.background, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.LocalFireDepartment,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.background,
                        modifier = Modifier.size(13.dp),
                    )
                }
            }
        }
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = artist.collection.title,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onBackground,
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (artist.collection.subtitle.isNotBlank()) {
            Text(
                text = artist.collection.subtitle.substringBefore(" · "),
                style = MaterialTheme.typography.labelSmall,
                color = CliBeatsTextSecondary,
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun ExploreMixSection(
    mix: ExploreMix,
    playingTrackId: String?,
    rowState: LazyListState?,
    actions: ExploreActions,
) {
    val accent = LocalAccentColor.current
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (!mix.badge.isNullOrBlank()) {
                        Text(
                            text = mix.badge,
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.background,
                            modifier =
                                Modifier
                                    .padding(end = 6.dp)
                                    .clip(RoundedCornerShape(4.dp))
                                    .background(accent)
                                    .padding(horizontal = 5.dp, vertical = 1.dp),
                        )
                    }
                    Text(
                        text = mix.title,
                        style = MaterialTheme.typography.titleMedium,
                        color = accent,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    text = mix.subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = CliBeatsTextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier =
                        Modifier
                            .size(ACTION_ICON_DP)
                            .clip(CircleShape)
                            .background(CliBeatsSurface)
                            .border(1.dp, CliBeatsBorderInactive, CircleShape)
                            .clickable(role = Role.Button) {
                                actions.playMix(mix.tracks.shuffled(), 0, mix.title)
                            },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Shuffle,
                        contentDescription = "Shuffle ${mix.title}",
                        tint = accent,
                        modifier = Modifier.size(16.dp),
                    )
                }
                Row(
                    modifier =
                        Modifier
                            .clip(RoundedCornerShape(50))
                            .background(accent)
                            .clickable(role = Role.Button) {
                                actions.playMix(mix.tracks, 0, mix.title)
                            }
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.PlayArrow,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.background,
                        modifier = Modifier.size(15.dp),
                    )
                    Spacer(modifier = Modifier.width(2.dp))
                    Text(
                        text = "Play all",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.background,
                        softWrap = false,
                    )
                }
            }
        }
        Spacer(modifier = Modifier.height(10.dp))
        LazyRow(
            state = rowState ?: rememberLazyListState(),
            modifier = Modifier.fillMaxWidth().keepSwipesInRow(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            itemsIndexed(mix.tracks, key = { _, track -> "${mix.title}_${track.id}" }) { index, track ->
                ExploreTrackCard(
                    track = track,
                    playing = track.id == playingTrackId,
                    badge = mix.badge,
                    onClick = { actions.playMix(mix.tracks, index, mix.title) },
                    onLongClick = { actions.songMenu(track) },
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ExploreTrackCard(
    track: Track,
    playing: Boolean,
    badge: String?,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val accent = LocalAccentColor.current
    val haptic = LocalHapticFeedback.current
    val shape = RoundedCornerShape(12.dp)
    FastLongPress {
        Column(
            modifier =
                Modifier
                    .width(MIX_CARD_DP)
                    .combinedClickable(
                        onClickLabel = "Play ${track.title}",
                        onLongClickLabel = "Song options",
                        onClick = onClick,
                        onLongClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            onLongClick()
                        },
                    ),
        ) {
            Box(
                modifier =
                    Modifier
                        .size(MIX_CARD_DP)
                        .clip(shape)
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .border(if (playing) 2.dp else 1.dp, if (playing) accent else CliBeatsBorderInactive, shape),
            ) {
                AsyncImage(
                    model = artworkUrlFor(track.artworkUrl, MIX_ART_PX),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
                if (!badge.isNullOrBlank()) {
                    Text(
                        text = badge,
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.background,
                        modifier =
                            Modifier
                                .align(Alignment.TopStart)
                                .padding(7.dp)
                                .clip(RoundedCornerShape(4.dp))
                                .background(accent.copy(alpha = 0.92f))
                                .padding(horizontal = 5.dp, vertical = 1.dp),
                    )
                }
                Box(
                    modifier =
                        Modifier
                            .align(Alignment.BottomEnd)
                            .padding(8.dp)
                            .size(PLAY_BADGE_DP)
                            .clip(CircleShape)
                            .background(accent),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.PlayArrow,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.background,
                        modifier = Modifier.size(19.dp),
                    )
                }
            }
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = if (playing) "▶ ${track.title}" else track.title,
                style = MaterialTheme.typography.labelLarge,
                color = if (playing) accent else MaterialTheme.colorScheme.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = track.artist,
                style = MaterialTheme.typography.labelSmall,
                color = CliBeatsTextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun BrowseDiscoverSection(
    explore: ExploreSection,
    languagesLabel: String,
    actions: ExploreActions,
) {
    val accent = LocalAccentColor.current
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = "Browse & Discover",
            style = MaterialTheme.typography.titleMedium,
            color = accent,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = "Shortcuts tuned to your taste & languages",
            style = MaterialTheme.typography.labelSmall,
            color = CliBeatsTextSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(modifier = Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            DiscoverTile(
                title = "New releases",
                subtitle = "Latest singles & drops",
                icon = Icons.Outlined.NewReleases,
                tint = Color(0xFFFFB74D),
                modifier = Modifier.weight(1f),
                onClick = { explore.newReleasesCollection?.let(actions.openCollection) },
            )
            val chartsCount = explore.chartsCollections.size
            DiscoverTile(
                title = "Charts & Top 50",
                subtitle =
                    when {
                        chartsCount > 1 -> "$chartsCount charts · YouTube & Top 50"
                        explore.topChartCollection != null -> explore.topChartCollection.title
                        else -> "YouTube & top charts"
                    },
                icon = Icons.AutoMirrored.Outlined.TrendingUp,
                tint = Color(0xFF4ADE80),
                modifier = Modifier.weight(1f),
                onClick = actions.openChartsHub,
            )
        }
        Spacer(modifier = Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            DiscoverTile(
                title = "Daily Mix",
                subtitle =
                    if (explore.dailyMix.isNotEmpty()) {
                        "${explore.dailyMix.size} songs for you"
                    } else {
                        "Your personal blend"
                    },
                icon = Icons.Outlined.AutoAwesome,
                tint = Color(0xFFA78BFA),
                modifier = Modifier.weight(1f),
                onClick = {
                    if (explore.dailyMix.isNotEmpty()) {
                        actions.openCollection(
                            HomeItem.Collection(
                                browseId = ExploreSectionBuilder.DAILY_MIX_ID,
                                title = "Daily Mix",
                                subtitle = "Built from your listening",
                                artworkUrl = explore.dailyMix.firstOrNull { it.artworkUrl != null }?.artworkUrl,
                                kind = CollectionKind.PLAYLIST,
                            ),
                        )
                    }
                },
            )
            DiscoverTile(
                title = "Languages",
                subtitle = languagesLabel.ifBlank { "All languages" },
                icon = Icons.Outlined.Translate,
                tint = accent,
                modifier = Modifier.weight(1f),
                onClick = actions.editLanguages,
            )
        }
    }
}

@Suppress("LongParameterList")
@Composable
private fun DiscoverTile(
    title: String,
    subtitle: String,
    icon: ImageVector,
    tint: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(12.dp)
    Box(
        modifier =
            modifier
                .height(DISCOVER_TILE_HEIGHT)
                .clip(shape)
                .background(
                    Brush.linearGradient(
                        colors = listOf(tint.copy(alpha = 0.22f), CliBeatsSurface),
                    ),
                )
                .border(1.dp, tint.copy(alpha = 0.45f), shape)
                .clickable(role = Role.Button, onClick = onClick)
                .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(20.dp),
            )
            Column {
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.onBackground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = CliBeatsTextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

private val ARTIST_TILE_DP = 88.dp
private val ARTIST_AVATAR_DP = 80.dp
private val HOT_BADGE_DP = 22.dp
private val ACTION_ICON_DP = 32.dp
private val MIX_CARD_DP = 148.dp
private val PLAY_BADGE_DP = 34.dp
private val DISCOVER_TILE_HEIGHT = 82.dp
private const val ARTIST_ART_PX = 280
private const val MIX_ART_PX = 480
