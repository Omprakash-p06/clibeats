@file:Suppress(
    "ktlint:standard:function-naming",
    "FunctionNaming",
    "MagicNumber",
    "ForbiddenImport",
    "LongParameterList",
    "LongMethod",
)

package com.clibeats.presentation.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.clibeats.presentation.component.CliConfirmDialog

private enum class HistoryClearPrompt {
    ALL_PLAYBACK,
    ONLINE_PLAYBACK,
    LOCAL_PLAYBACK,
    RECENTLY_PLAYED,
    RECENT_SEARCHES,
}

/**
 * Settings → History: unified CLI-styled controls to clear playback history (all, online, or local),
 * Home's Recently Played list, and Recent Searches, each behind a terminal confirmation prompt.
 */
@Composable
internal fun HistorySettingsBlock(
    totalPlays: Int,
    onlinePlays: Int,
    localPlays: Int,
    recentSearchCount: Int,
    onClearAllPlaybackHistory: () -> Unit,
    onClearOnlineHistory: () -> Unit,
    onClearLocalHistory: () -> Unit,
    onClearRecentlyPlayed: () -> Unit,
    onClearRecentSearches: () -> Unit,
) {
    var prompt by remember { mutableStateOf<HistoryClearPrompt?>(null) }

    when (prompt) {
        HistoryClearPrompt.ALL_PLAYBACK ->
            CliConfirmDialog(
                command = "rm -r history/all",
                message =
                    "Clear all playback history ($totalPlays plays across online and local tracks)? " +
                        "This also clears Recently Played and Year Recap counts. Favorites, playlists, and " +
                        "downloads stay untouched.",
                confirmLabel = "Clear all",
                onConfirm = onClearAllPlaybackHistory,
                onDismiss = { prompt = null },
            )
        HistoryClearPrompt.ONLINE_PLAYBACK ->
            CliConfirmDialog(
                command = "rm -r history/online",
                message =
                    "Clear online playback history ($onlinePlays plays)? Local playback history, " +
                        "favorites, playlists, and downloads stay untouched.",
                confirmLabel = "Clear online",
                onConfirm = onClearOnlineHistory,
                onDismiss = { prompt = null },
            )
        HistoryClearPrompt.LOCAL_PLAYBACK ->
            CliConfirmDialog(
                command = "rm -r history/local",
                message =
                    "Clear local playback history ($localPlays plays)? Your audio files and online " +
                        "history stay untouched.",
                confirmLabel = "Clear local",
                onConfirm = onClearLocalHistory,
                onDismiss = { prompt = null },
            )
        HistoryClearPrompt.RECENTLY_PLAYED ->
            CliConfirmDialog(
                command = "clear --recently-played",
                message = "Clear the Recently Played list on Home? Favorites and playlists stay untouched.",
                confirmLabel = "Clear",
                onConfirm = onClearRecentlyPlayed,
                onDismiss = { prompt = null },
            )
        HistoryClearPrompt.RECENT_SEARCHES ->
            CliConfirmDialog(
                command = "clear --recent-searches",
                message = "Clear all saved recent searches ($recentSearchCount)?",
                confirmLabel = "Clear",
                onConfirm = onClearRecentSearches,
                onDismiss = { prompt = null },
            )
        null -> Unit
    }

    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        SettingsPanel(label = "Playback history") {
            HistoryActionRow(
                title = "All playback history",
                value =
                    if (totalPlays == 0) {
                        "No plays recorded"
                    } else {
                        "$totalPlays ${if (totalPlays == 1) "play" else "plays"} · " +
                            "$onlinePlays online · $localPlays local"
                    },
                hint = "Removes both online and local listening history.",
                actionLabel = "Clear all",
                enabled = totalPlays > 0,
                actionDescription = "Clear all playback history",
                onAction = { prompt = HistoryClearPrompt.ALL_PLAYBACK },
            )
            HistoryDivider()
            HistoryActionRow(
                title = "Online playback history",
                value = "$onlinePlays ${if (onlinePlays == 1) "play" else "plays"}",
                hint = "Removes only online streaming plays.",
                actionLabel = "Clear",
                enabled = onlinePlays > 0,
                actionDescription = "Clear online playback history",
                onAction = { prompt = HistoryClearPrompt.ONLINE_PLAYBACK },
            )
            HistoryDivider()
            HistoryActionRow(
                title = "Local playback history",
                value = "$localPlays ${if (localPlays == 1) "play" else "plays"}",
                hint = "Removes only local file plays. Files are never deleted.",
                actionLabel = "Clear",
                enabled = localPlays > 0,
                actionDescription = "Clear local playback history",
                onAction = { prompt = HistoryClearPrompt.LOCAL_PLAYBACK },
            )
        }

        SettingsPanel(label = "Recently played & search") {
            HistoryActionRow(
                title = "Recently played",
                value = "Home screen shelf",
                hint = "Clears the Recently Played list without wiping full history.",
                actionLabel = "Clear",
                enabled = true,
                actionDescription = "Clear recently played",
                onAction = { prompt = HistoryClearPrompt.RECENTLY_PLAYED },
            )
            HistoryDivider()
            HistoryActionRow(
                title = "Recent searches",
                value =
                    if (recentSearchCount == 0) {
                        "No recent searches"
                    } else {
                        "$recentSearchCount ${if (recentSearchCount == 1) "item" else "items"}"
                    },
                hint = "Songs picked from Search results.",
                actionLabel = "Clear",
                enabled = recentSearchCount > 0,
                actionDescription = "Clear recent searches",
                onAction = { prompt = HistoryClearPrompt.RECENT_SEARCHES },
            )
        }
    }
}

@Composable
private fun HistoryDivider() {
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
}

@Composable
private fun HistoryActionRow(
    title: String,
    value: String,
    hint: String,
    actionLabel: String,
    enabled: Boolean,
    actionDescription: String,
    onAction: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = value,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.85f),
            )
            Text(
                text = hint,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        TextButton(
            onClick = onAction,
            enabled = enabled,
            modifier = Modifier.semantics { contentDescription = actionDescription },
        ) {
            Text(
                text = actionLabel,
                style = MaterialTheme.typography.labelMedium,
                color =
                    if (enabled) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                    },
            )
        }
    }
}
