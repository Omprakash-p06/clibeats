@file:Suppress("ktlint:standard:function-naming")

package com.clibeats.presentation.onboarding

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.clibeats.presentation.component.TuiBlock
import com.clibeats.presentation.theme.CliBeatsAccent
import com.clibeats.presentation.theme.CliBeatsBackground
import com.clibeats.presentation.theme.CliBeatsBorderInactive
import com.clibeats.presentation.theme.CliBeatsTextPrimary
import com.clibeats.presentation.theme.CliBeatsTextSecondary
import com.clibeats.presentation.theme.CliBeatsThemeMode

private const val STEP_COUNT = 3
private const val EXTERNAL_STORAGE_AUTHORITY = "com.android.externalstorage.documents"
private const val DEFAULT_MUSIC_DOC_ID = "primary:Music"

/** Points Android's SAF folder picker directly at `Internal Storage / Music` by default. */
internal fun defaultMusicFolderUri(): Uri? =
    runCatching {
        DocumentsContract.buildDocumentUri(EXTERNAL_STORAGE_AUTHORITY, DEFAULT_MUSIC_DOC_ID)
    }.getOrNull()

/** Backup files show up under different types depending on the app that saved or shared them. */
private val BACKUP_MIME_TYPES = arrayOf("application/json", "text/plain", "application/octet-stream")

/** First-run setup (new installs only): theme → music folder → default source. */
@Suppress("FunctionNaming", "LongMethod", "CyclomaticComplexMethod")
@Composable
fun OnboardingScreen(
    currentTheme: CliBeatsThemeMode,
    viewModel: OnboardingViewModel = hiltViewModel(),
) {
    var step by rememberSaveable { mutableIntStateOf(0) }
    var useLocal by rememberSaveable { mutableStateOf(false) }
    var defaultMusicSelected by rememberSaveable { mutableStateOf(true) }
    var advanceAfterPick by remember { mutableStateOf(false) }
    val folderName by viewModel.folderName.collectAsStateWithLifecycle()
    val canRestore by viewModel.canRestore.collectAsStateWithLifecycle()
    val restoreMessage by viewModel.restoreMessage.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val folderPicker =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            val shouldAdvance = advanceAfterPick
            advanceAfterPick = false
            if (uri != null) {
                runCatching {
                    context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                // Picking a folder doesn't change the default source: Online stays selected in step 3.
                viewModel.onFolderPicked(uri)
                if (shouldAdvance && step == 1) step++
            }
        }
    // After a reinstall the Downloads copy belongs to the old install, so it is opened through the picker.
    val backupPicker =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) viewModel.restoreFrom(uri)
        }
    // Android 13+: ask for notification permission at the end of setup (media controls card).
    val notificationPermission =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
            viewModel.finish(useLocal)
        }
    val finish = {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            viewModel.finish(useLocal)
        }
    }
    BackHandler(enabled = step > 0) { step-- }

    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .background(CliBeatsBackground)
                .safeDrawingPadding()
                .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text("> clibeats --setup", style = MaterialTheme.typography.titleMedium, color = CliBeatsAccent)
        Text(
            text = "Step ${step + 1}/$STEP_COUNT  " + "■".repeat(step + 1) + "□".repeat(STEP_COUNT - step - 1),
            style = MaterialTheme.typography.labelMedium,
            color = CliBeatsTextSecondary,
        )

        when (step) {
            0 ->
                TuiBlock(title = "Choose a Theme", isActive = true) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        CliBeatsThemeMode.entries.forEach { mode ->
                            Choice(
                                label = mode.displayName,
                                selected = mode == currentTheme,
                                onClick = { viewModel.setTheme(mode) },
                            )
                        }
                        Text(
                            "Preview updates live. Change it anytime in Settings.",
                            style = MaterialTheme.typography.labelSmall,
                            color = CliBeatsTextSecondary,
                        )
                    }
                }
            1 ->
                TuiBlock(title = "Where Is Your Music?", isActive = true) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            "Internal Storage / Music is selected by default. " +
                                "Audio files (FLAC, MP3, WAV, M4A...) and .m3u/.m3u8 playlists inside it " +
                                "are imported automatically.",
                            style = MaterialTheme.typography.bodySmall,
                            color = CliBeatsTextPrimary,
                        )
                        Choice(
                            label =
                                if (folderName != null && defaultMusicSelected) {
                                    "Internal Storage / $folderName  (scanning...)"
                                } else {
                                    "Internal Storage / Music  (default)"
                                },
                            selected = defaultMusicSelected,
                            onClick = {
                                defaultMusicSelected = true
                                folderPicker.launch(defaultMusicFolderUri())
                            },
                        )
                        Choice(
                            label =
                                if (folderName != null && !defaultMusicSelected) {
                                    "Folder: $folderName  (scanning...)"
                                } else {
                                    "[ CHOOSE ANOTHER FOLDER ]"
                                },
                            selected = !defaultMusicSelected && folderName != null,
                            onClick = {
                                defaultMusicSelected = false
                                folderPicker.launch(defaultMusicFolderUri())
                            },
                        )
                        if (canRestore) {
                            Choice(
                                label = "[ RESTORE FROM BACKUP ]",
                                selected = false,
                                onClick = { viewModel.restoreSnapshot() },
                            )
                            Text(
                                "A backup from your previous install was found. Restoring brings back " +
                                    "playlists, favorites and saved albums.",
                                style = MaterialTheme.typography.labelSmall,
                                color = CliBeatsTextSecondary,
                            )
                        } else {
                            Choice(
                                label = "[ RESTORE FROM A BACKUP FILE ]",
                                selected = false,
                                onClick = { backupPicker.launch(BACKUP_MIME_TYPES) },
                            )
                            Text(
                                "Reinstalling? Pick the clibeats-backup file from Download/CLIBeats to " +
                                    "bring back your library, history and settings.",
                                style = MaterialTheme.typography.labelSmall,
                                color = CliBeatsTextSecondary,
                            )
                        }
                        restoreMessage?.let { message ->
                            Text(
                                message,
                                style = MaterialTheme.typography.labelSmall,
                                color = CliBeatsAccent,
                            )
                        }
                        Text(
                            if (folderName == null && defaultMusicSelected) {
                                "Tap [ NEXT > ] to grant access to Internal Storage / Music, or Skip below."
                            } else {
                                "Optional. You can change folders anytime in Settings → Local Music."
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = CliBeatsTextSecondary,
                        )
                    }
                }
            else ->
                TuiBlock(title = "Default Source", isActive = true) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Choice("ONLINE  (YouTube Music)", !useLocal) { useLocal = false }
                        Choice("LOCAL  (music on this device)", useLocal) { useLocal = true }
                    }
                }
        }

        Spacer(modifier = Modifier.weight(1f))
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            if (step > 0) {
                NavButton("[ < BACK ]") { step-- }
            } else {
                Spacer(modifier = Modifier.height(1.dp))
            }
            val last = step == STEP_COUNT - 1
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (step == 1 && folderName == null) {
                    NavButton("[ SKIP ]") { step++ }
                }
                NavButton(
                    text = if (last) "[ DONE ]" else "[ NEXT > ]",
                    primary = true,
                ) {
                    when {
                        last -> finish()
                        step == 1 && folderName == null && defaultMusicSelected -> {
                            advanceAfterPick = true
                            folderPicker.launch(defaultMusicFolderUri())
                        }
                        else -> step++
                    }
                }
            }
        }
    }
}

@Suppress("FunctionNaming")
@Composable
private fun Choice(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Text(
        text = (if (selected) "(•) " else "( ) ") + label,
        style = MaterialTheme.typography.bodyMedium,
        color = if (selected) CliBeatsAccent else CliBeatsTextPrimary,
        modifier =
            Modifier
                .fillMaxWidth()
                .semantics { this.selected = selected }
                .border(1.dp, if (selected) CliBeatsAccent else CliBeatsBorderInactive)
                .clickable(role = Role.RadioButton, onClick = onClick)
                .padding(12.dp),
    )
}

@Suppress("FunctionNaming")
@Composable
private fun NavButton(
    text: String,
    primary: Boolean = false,
    onClick: () -> Unit,
) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelLarge,
        color = if (primary) CliBeatsAccent else CliBeatsTextSecondary,
        modifier =
            Modifier
                .border(1.dp, if (primary) CliBeatsAccent else CliBeatsBorderInactive)
                .clickable(role = Role.Button, onClick = onClick)
                .padding(horizontal = 16.dp, vertical = 12.dp),
    )
}
