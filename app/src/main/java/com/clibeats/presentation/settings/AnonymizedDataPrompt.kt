@file:Suppress(
    "ktlint:standard:function-naming",
    "FunctionNaming",
    "ForbiddenImport",
    "MagicNumber",
    "MatchingDeclarationName",
    "LongMethod",
)

package com.clibeats.presentation.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.ViewModel
import com.clibeats.data.repository.DailyUsage
import com.clibeats.presentation.theme.CliBeatsDivider
import com.clibeats.presentation.theme.CliBeatsSurface
import com.clibeats.presentation.theme.LocalAccentColor
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject

/** Coordinates the periodic anonymized data sharing prompt (re-asks every 3 days if snoozed). */
@HiltViewModel
class AnonymizedDataPromptViewModel
    @Inject
    constructor(
        private val dailyUsage: DailyUsage,
    ) : ViewModel() {
        val shouldPrompt: StateFlow<Boolean> = dailyUsage.shouldPrompt

        fun refresh() = dailyUsage.refreshPromptState()

        fun accept() = dailyUsage.acceptFromPrompt()

        fun askLater() = dailyUsage.askLaterFromPrompt()

        fun declineForever() = dailyUsage.declineForeverFromPrompt()
    }

/**
 * CLI-styled consent dialog asking whether the user wants to share anonymized daily usage counts.
 * Offers Share (enable), Ask me later (snooze 3 days), and Never (opt out permanently).
 */
@Composable
fun AnonymizedDataPromptDialog(
    onShare: () -> Unit,
    onAskLater: () -> Unit,
    onNever: () -> Unit,
) {
    val accent = LocalAccentColor.current
    Dialog(onDismissRequest = onAskLater) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .background(CliBeatsSurface, RoundedCornerShape(4.dp))
                    .border(1.dp, accent, RoundedCornerShape(4.dp))
                    .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = "> privacy --anonymized-data",
                style = MaterialTheme.typography.labelMedium,
                color = accent,
            )
            Text(
                text = "Share anonymized data?",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text =
                    "Help us see how many people use CLIBeats each day by sending one anonymous daily ping " +
                        "when you play music. No songs, playlists, account, or device IDs are ever collected.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = "You can change this anytime in Settings → Account.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            HorizontalDivider(thickness = 1.dp, color = CliBeatsDivider)
            Spacer(Modifier.height(2.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "[ NEVER ]",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier =
                        Modifier
                            .border(1.dp, CliBeatsDivider, SettingsShape)
                            .clickable(role = Role.Button, onClick = onNever)
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                )
                Text(
                    text = "[ ASK LATER ]",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier =
                        Modifier
                            .border(1.dp, CliBeatsDivider, SettingsShape)
                            .clickable(role = Role.Button, onClick = onAskLater)
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                )
                Text(
                    text = "[ SHARE ]",
                    style = MaterialTheme.typography.labelMedium,
                    color = readableOn(accent),
                    modifier =
                        Modifier
                            .clip(SettingsShape)
                            .background(accent)
                            .clickable(role = Role.Button, onClick = onShare)
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                )
            }
        }
    }
}
