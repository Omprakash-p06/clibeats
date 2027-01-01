@file:Suppress("FunctionNaming", "ktlint:standard:function-naming", "MagicNumber")

package com.clibeats.presentation.settings

import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.clibeats.R
import com.clibeats.presentation.theme.CliBeatsDivider
import com.clibeats.presentation.theme.LocalAccentColor

/** CLI-styled download storage destination panel shown at the top of Settings → Storage & cache. */
@Composable
internal fun DownloadDestination(
    folder: String?,
    choose: (Uri?) -> Unit,
) {
    val resolver = LocalContext.current.contentResolver
    val accent = LocalAccentColor.current
    var denied by remember { mutableStateOf(false) }
    val picker =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
            if (tree != null) {
                val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                denied = runCatching { resolver.takePersistableUriPermission(tree, flags) }.isFailure
                if (!denied) choose(tree)
            }
        }
    val folderLabel =
        folder?.let {
            runCatching {
                DocumentsContract.getTreeDocumentId(Uri.parse(it)).substringAfter(':').ifBlank { it }
            }.getOrDefault(it)
        }

    SettingsPanel(label = "Download location") {
        Text(
            text =
                if (folderLabel != null) {
                    "Custom folder · $folderLabel"
                } else {
                    "App storage (default)"
                },
            style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
            color = accent,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text =
                if (denied) {
                    stringResource(R.string.folder_denied)
                } else if (folderLabel != null) {
                    "New downloads save directly to this folder as tagged Opus (.opus) or AAC (.m4a) " +
                        "and appear in Local music. Removing a download from CLIBeats keeps the file."
                } else {
                    "Downloads save privately in app storage by default. You can export tagged copies " +
                        "to your phone anytime in Settings → Downloads, or choose a custom folder here."
                },
            style = MaterialTheme.typography.labelSmall,
            color = if (denied) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        )
        DownloadDestinationActions(
            hasCustomFolder = folder != null,
            accent = accent,
            onChooseFolder = { picker.launch(folder?.let(Uri::parse)) },
            onResetAppStorage = { choose(null) },
        )
    }
}

@Composable
private fun DownloadDestinationActions(
    hasCustomFolder: Boolean,
    accent: androidx.compose.ui.graphics.Color,
    onChooseFolder: () -> Unit,
    onResetAppStorage: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier =
                Modifier
                    .weight(1f)
                    .clip(SettingsShape)
                    .background(accent)
                    .clickable(role = Role.Button, onClick = onChooseFolder)
                    .padding(horizontal = 10.dp, vertical = 9.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = "[ CHOOSE FOLDER ]",
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                color = readableOn(accent),
                maxLines = 1,
                softWrap = false,
            )
        }
        if (hasCustomFolder) {
            Box(
                modifier =
                    Modifier
                        .weight(1f)
                        .border(1.dp, CliBeatsDivider, SettingsShape)
                        .clickable(role = Role.Button, onClick = onResetAppStorage)
                        .padding(horizontal = 10.dp, vertical = 9.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "[ APP STORAGE ]",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }
}
