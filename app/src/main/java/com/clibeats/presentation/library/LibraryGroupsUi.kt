@file:Suppress(
    "FunctionNaming",
    "ktlint:standard:function-naming",
    "LongParameterList",
    "MagicNumber",
    "MatchingDeclarationName",
)

package com.clibeats.presentation.library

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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Sort
import androidx.compose.material.icons.outlined.ArrowDropDown
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.clibeats.presentation.component.AlphabetFastScrollbar
import com.clibeats.presentation.playlist.PlayButton
import com.clibeats.presentation.playlist.PlaylistViewMode
import com.clibeats.presentation.theme.CliBeatsAccent
import com.clibeats.presentation.theme.CliBeatsBorderInactive
import com.clibeats.presentation.theme.CliBeatsDivider
import com.clibeats.presentation.theme.CliBeatsSurface
import com.clibeats.presentation.theme.CliBeatsSurfaceVariant
import com.clibeats.presentation.theme.CliBeatsTextPrimary
import com.clibeats.presentation.theme.CliBeatsTextSecondary
import com.clibeats.util.ARTWORK_THUMB_PX
import com.clibeats.util.artworkUrlFor

/** One artist or album as the Library shows it, whatever the view. */
internal data class GroupEntry(
    val key: String,
    val title: String,
    /** The album's artist; null for artists. */
    val subtitle: String?,
    val songCount: Int,
    val playCount: Int,
    val artworkUrl: String?,
    /** Artists are round, albums square. */
    val round: Boolean,
    /** Shown when there's no cover: the artist's initial, or ◉ for an album. */
    val glyph: String,
    val onClick: () -> Unit,
    val onPlay: () -> Unit,
)

internal fun ArtistGroup.toEntry(
    onClick: () -> Unit,
    onPlay: () -> Unit,
) = GroupEntry(
    key = name.lowercase(),
    title = name,
    subtitle = null,
    songCount = trackCount,
    playCount = playCount,
    artworkUrl = artworkUrl,
    round = true,
    glyph = name.firstOrNull { it.isLetterOrDigit() }?.uppercase() ?: "♪",
    onClick = onClick,
    onPlay = onPlay,
)

internal fun AlbumGroup.toEntry(
    onClick: () -> Unit,
    onPlay: () -> Unit,
) = GroupEntry(
    key = key,
    title = title,
    subtitle = artist,
    songCount = trackCount,
    playCount = playCount,
    artworkUrl = artworkUrl,
    round = false,
    glyph = "◉",
    onClick = onClick,
    onPlay = onPlay,
)

/** "12 songs · 48 plays" (plays left out while there are none). */
internal fun statsLabel(
    songs: Int,
    plays: Int,
): String {
    val songText = if (songs == 1) "1 song" else "$songs songs"
    return when (plays) {
        0 -> songText
        1 -> "$songText · 1 play"
        else -> "$songText · $plays plays"
    }
}

/**
 * Airy Artists or Albums browser (controls live in the single sleek toolbar above).
 * Shows the right-edge A–Z fast-scrollbar ONLY when sorted A–Z.
 */
@Composable
internal fun GroupBrowser(
    entries: List<GroupEntry>,
    viewMode: PlaylistViewMode,
    sort: GroupSort,
    gridState: LazyGridState,
) {
    val alphabetical = sort == GroupSort.A_TO_Z || sort == GroupSort.Z_TO_A
    AlphabetFastScrollbar(
        gridState = gridState,
        labels = entries.map { it.title },
        alphabetical = alphabetical,
        enabled = alphabetical,
        descending = sort == GroupSort.Z_TO_A,
        modifier = Modifier.fillMaxSize(),
    ) {
        LazyVerticalGrid(
            columns = GridCells.Fixed(viewMode.columns),
            state = gridState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(top = 10.dp, bottom = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(GRID_GAP),
            verticalArrangement = Arrangement.spacedBy(if (viewMode.isGrid) GRID_GAP else 4.dp),
        ) {
            items(entries, key = { it.key }) { entry ->
                when (viewMode) {
                    PlaylistViewMode.GRID_SMALL -> GroupTile(entry, large = false)
                    PlaylistViewMode.GRID_LARGE -> GroupTile(entry, large = true)
                    PlaylistViewMode.LIST -> GroupRow(entry, details = false)
                    PlaylistViewMode.DETAILS -> GroupRow(entry, details = true)
                }
            }
        }
    }
}

/**
 * Compact CLI sort dropdown chip (`↕ A–Z ▾` / `↕ RECENT ▾`) replacing crowded multi-chip sort bars.
 */
@Composable
internal fun <T> CompactSortChip(
    command: String,
    currentLabel: String,
    options: List<T>,
    optionLabel: (T) -> String,
    isSelected: (T) -> Boolean,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
) {
    var expanded by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(4.dp)
    Box(modifier = modifier) {
        Row(
            modifier =
                Modifier
                    .clip(shape)
                    .background(CliBeatsSurface)
                    .border(1.dp, CliBeatsDivider, shape)
                    .clickable(role = Role.Button, onClickLabel = "Change sort order") { expanded = true }
                    .padding(start = 8.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Outlined.Sort,
                contentDescription = null,
                tint = CliBeatsAccent,
                modifier = Modifier.size(14.dp),
            )
            Spacer(Modifier.width(4.dp))
            Text(
                text = currentLabel,
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
                color = CliBeatsTextPrimary,
                maxLines = 1,
                softWrap = false,
            )
            Icon(
                imageVector = Icons.Outlined.ArrowDropDown,
                contentDescription = null,
                tint = CliBeatsTextSecondary,
                modifier = Modifier.size(16.dp),
            )
        }
        CompactSortDropdown(
            expanded = expanded,
            onDismiss = { expanded = false },
            command = command,
            options = options,
            optionLabel = optionLabel,
            isSelected = isSelected,
            onSelect = {
                expanded = false
                onSelect(it)
            },
            shape = shape,
        )
    }
}

@Composable
private fun <T> CompactSortDropdown(
    expanded: Boolean,
    onDismiss: () -> Unit,
    command: String,
    options: List<T>,
    optionLabel: (T) -> String,
    isSelected: (T) -> Boolean,
    onSelect: (T) -> Unit,
    shape: Shape,
) {
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss,
        modifier = Modifier.border(1.dp, CliBeatsAccent.copy(alpha = 0.6f), shape),
    ) {
        Text(
            text = "> $command",
            style = MaterialTheme.typography.labelSmall,
            color = CliBeatsAccent,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
        )
        options.forEach { option ->
            val active = isSelected(option)
            DropdownMenuItem(
                onClick = { onSelect(option) },
                text = {
                    Text(
                        text = optionLabel(option),
                        style = MaterialTheme.typography.labelMedium,
                        color = if (active) CliBeatsAccent else CliBeatsTextPrimary,
                    )
                },
                trailingIcon = {
                    if (active) {
                        Icon(
                            imageVector = Icons.Outlined.Check,
                            contentDescription = "Selected",
                            tint = CliBeatsAccent,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                },
            )
        }
    }
}

/** Single-tap view mode cycle button (`Small grid → Large grid → List → Details`) keeping the toolbar uncluttered. */
@Composable
internal fun CompactViewCycleButton(
    mode: PlaylistViewMode,
    onCycle: (PlaylistViewMode) -> Unit,
    modifier: Modifier = Modifier,
) {
    val next = PlaylistViewMode.entries[(mode.ordinal + 1) % PlaylistViewMode.entries.size]
    val shape = RoundedCornerShape(4.dp)
    Box(
        modifier =
            modifier
                .size(CONTROL_BTN_HEIGHT)
                .clip(shape)
                .background(CliBeatsSurface)
                .border(1.dp, CliBeatsDivider, shape)
                .clickable(role = Role.Button) { onCycle(next) }
                .semantics { contentDescription = "View: ${mode.label}. Tap for ${next.label}" },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = mode.icon,
            contentDescription = null,
            tint = CliBeatsAccent,
            modifier = Modifier.size(17.dp),
        )
    }
}

@Composable
private fun GroupCover(
    entry: GroupEntry,
    modifier: Modifier,
    glyphLarge: Boolean,
) {
    val shape: Shape = if (entry.round) CircleShape else RoundedCornerShape(6.dp)
    Box(
        modifier =
            modifier
                .clip(shape)
                .background(CliBeatsSurfaceVariant)
                .border(1.dp, CliBeatsBorderInactive, shape),
        contentAlignment = Alignment.Center,
    ) {
        if (entry.artworkUrl.isNullOrBlank()) {
            Text(
                text = entry.glyph,
                style = with(MaterialTheme.typography) { if (glyphLarge) headlineMedium else titleMedium },
                color = CliBeatsAccent,
            )
        } else {
            AsyncImage(
                model = artworkUrlFor(entry.artworkUrl, ARTWORK_THUMB_PX * 2),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

@Composable
private fun GroupTile(
    entry: GroupEntry,
    large: Boolean,
) {
    Column(modifier = Modifier.clickable(onClick = entry.onClick)) {
        Box(modifier = Modifier.fillMaxWidth().aspectRatio(1f)) {
            GroupCover(entry, Modifier.fillMaxSize(), glyphLarge = true)
            PlayButton(
                title = entry.title,
                size = if (large) PLAY_LARGE else PLAY_SMALL,
                onClick = entry.onPlay,
                modifier =
                    Modifier.align(Alignment.BottomEnd).padding(
                        when {
                            entry.round && large -> 12.dp
                            entry.round -> 6.dp
                            large -> 8.dp
                            else -> 5.dp
                        },
                    ),
            )
        }
        Text(
            text = entry.title,
            style = if (large) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodySmall,
            color = CliBeatsTextPrimary,
            maxLines = if (large) 2 else 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 6.dp),
        )
        if (entry.subtitle != null) {
            Text(
                text = entry.subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = CliBeatsTextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Text(
            text = statsLabel(entry.songCount, entry.playCount),
            style = MaterialTheme.typography.labelSmall,
            color = CliBeatsAccent,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun GroupRow(
    entry: GroupEntry,
    details: Boolean,
) {
    val coverSize: Dp = if (details) DETAILS_COVER else LIST_COVER
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(6.dp))
                .clickable(onClick = entry.onClick)
                .padding(vertical = if (details) 8.dp else 6.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        GroupCover(entry, Modifier.size(coverSize), glyphLarge = details)
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = entry.title,
                style = if (details) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.bodyMedium,
                color = CliBeatsTextPrimary,
                maxLines = if (details) 2 else 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (entry.subtitle != null) {
                Text(
                    text = entry.subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = CliBeatsTextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                text = statsLabel(entry.songCount, entry.playCount),
                style = MaterialTheme.typography.labelSmall,
                color = if (details) CliBeatsAccent else CliBeatsTextSecondary,
                maxLines = 1,
            )
        }
        Spacer(Modifier.width(8.dp))
        PlayButton(title = entry.title, size = PLAY_ROW, onClick = entry.onPlay)
    }
}

private val GRID_GAP = 14.dp
private val CONTROL_BTN_HEIGHT = 30.dp
private val PLAY_SMALL = 30.dp
private val PLAY_LARGE = 38.dp
private val PLAY_ROW = 36.dp
private val LIST_COVER = 44.dp
private val DETAILS_COVER = 72.dp
