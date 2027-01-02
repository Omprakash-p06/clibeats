@file:Suppress("ktlint:standard:function-naming", "FunctionNaming", "MagicNumber")

package com.clibeats.presentation.component

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.clibeats.presentation.theme.CliBeatsDivider
import com.clibeats.presentation.theme.CliBeatsSurface
import com.clibeats.presentation.theme.CliBeatsTextPrimary
import com.clibeats.presentation.theme.CliBeatsTextSecondary
import com.clibeats.presentation.theme.LocalAccentColor

/**
 * CLI two-option removal dialog for downloads saved in `Music/CLIBeats`:
 * lets the user either remove only from CLIBeats' Downloaded list (keeping the audio file in Local Music)
 * or delete the file from the phone completely.
 */
@Suppress("LongParameterList", "LongMethod")
@Composable
fun RemoveDownloadDialog(
    title: String,
    isAll: Boolean = false,
    count: Int = 1,
    onRemoveFromAppOnly: () -> Unit,
    onDeleteFile: () -> Unit,
    onDismiss: () -> Unit,
) {
    val accent = LocalAccentColor.current
    val errorColor = MaterialTheme.colorScheme.error
    val isBatch = isAll || count > 1
    val command =
        when {
            isAll -> "> rm -r downloads ($count)"
            count > 1 -> "> rm $count downloads"
            else -> "> rm download"
        }
    val heading =
        when {
            isAll -> "Remove all $count downloaded songs?"
            count > 1 -> "Remove $count selected downloaded songs?"
            else -> title
        }
    val deleteButtonLabel =
        when {
            isAll -> "[ DELETE ALL FILES FROM PHONE ]"
            count > 1 -> "[ DELETE $count FILES FROM PHONE ]"
            else -> "[ DELETE FILE FROM PHONE ]"
        }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth(0.9f)
                    .clip(RoundedCornerShape(4.dp))
                    .background(CliBeatsSurface)
                    .border(1.dp, accent.copy(alpha = 0.7f), RoundedCornerShape(4.dp))
                    .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = command,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                color = accent,
            )
            Text(
                text = heading,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                color = CliBeatsTextPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "Files live in Music/CLIBeats. Choose whether to keep the file on your phone or delete it.",
                style = MaterialTheme.typography.labelSmall,
                color = CliBeatsTextSecondary,
            )
            RemoveChoiceCard(
                label = "[ REMOVE FROM DOWNLOADED ONLY ]",
                hint = "Keeps the audio file in Music/CLIBeats (stays in Local music)",
                borderColor = accent.copy(alpha = 0.7f),
                labelColor = accent,
                onClick = {
                    onDismiss()
                    onRemoveFromAppOnly()
                },
            )
            RemoveChoiceCard(
                label = deleteButtonLabel,
                hint =
                    if (isBatch) {
                        "Removes from Downloaded and deletes the files from Music/CLIBeats"
                    } else {
                        "Removes from Downloaded and deletes from Music/CLIBeats"
                    },
                borderColor = errorColor.copy(alpha = 0.8f),
                labelColor = errorColor,
                onClick = {
                    onDismiss()
                    onDeleteFile()
                },
            )
            Text(
                text = "[ CANCEL ]",
                style = MaterialTheme.typography.labelMedium,
                color = CliBeatsTextSecondary,
                modifier =
                    Modifier
                        .align(Alignment.End)
                        .clickable(role = Role.Button, onClick = onDismiss)
                        .padding(horizontal = 8.dp, vertical = 4.dp),
            )
        }
    }
}

@Composable
private fun RemoveChoiceCard(
    label: String,
    hint: String,
    borderColor: Color,
    labelColor: Color,
    onClick: () -> Unit,
) {
    val resolvedBorder = borderColor.takeIf { it != Color.Unspecified } ?: CliBeatsDivider
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(4.dp))
                .border(1.dp, resolvedBorder, RoundedCornerShape(4.dp))
                .clickable(role = Role.Button, onClick = onClick)
                .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
            color = labelColor,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = hint,
            style = MaterialTheme.typography.labelSmall,
            color = CliBeatsTextSecondary,
        )
    }
}
