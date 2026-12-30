@file:Suppress("ktlint:standard:function-naming", "MagicNumber")

package com.clibeats.presentation.onboarding

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.Settings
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.clibeats.presentation.component.TuiBlock
import com.clibeats.presentation.theme.CliBeatsAccent
import com.clibeats.presentation.theme.CliBeatsBackground
import com.clibeats.presentation.theme.CliBeatsBorderInactive
import com.clibeats.presentation.theme.CliBeatsDivider
import com.clibeats.presentation.theme.CliBeatsTextPrimary
import com.clibeats.presentation.theme.CliBeatsTextSecondary
import com.clibeats.presentation.theme.CliBeatsThemeMode

private const val STEP_THEME = 0
private const val STEP_PERMISSIONS = 1
private const val STEP_MUSIC_FOLDER = 2
private const val STEP_BACKUP = 3
private const val STEP_COUNT = 4
private const val EXTERNAL_STORAGE_AUTHORITY = "com.android.externalstorage.documents"
private const val DEFAULT_MUSIC_DOC_ID = "primary:Music"

/** Points Android's SAF folder picker directly at `Internal Storage / Music` by default. */
internal fun defaultMusicFolderUri(): Uri? =
    runCatching {
        DocumentsContract.buildDocumentUri(EXTERNAL_STORAGE_AUTHORITY, DEFAULT_MUSIC_DOC_ID)
    }.getOrNull()

/** Backup files show up under different types depending on the app that saved or shared them. */
private val BACKUP_MIME_TYPES = arrayOf("application/json", "text/plain", "application/octet-stream")

private fun audioPermissionName(): String =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        Manifest.permission.READ_MEDIA_AUDIO
    } else {
        Manifest.permission.READ_EXTERNAL_STORAGE
    }

private fun isNotificationGranted(context: Context): Boolean =
    Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
        PackageManager.PERMISSION_GRANTED

private fun isAudioGranted(context: Context): Boolean =
    ContextCompat.checkSelfPermission(context, audioPermissionName()) == PackageManager.PERMISSION_GRANTED

private fun isDndGranted(context: Context): Boolean =
    runCatching {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        nm?.isNotificationPolicyAccessGranted == true
    }.getOrDefault(false)

/** First-run setup (new installs only): theme → permissions → local music folder → restore backup. */
@Suppress("FunctionNaming", "LongMethod", "CyclomaticComplexMethod")
@Composable
fun OnboardingScreen(
    currentTheme: CliBeatsThemeMode,
    viewModel: OnboardingViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var step by rememberSaveable { mutableIntStateOf(STEP_THEME) }
    var defaultMusicSelected by rememberSaveable { mutableStateOf(true) }
    var notifGranted by remember { mutableStateOf(isNotificationGranted(context)) }
    var notifPrompted by rememberSaveable { mutableStateOf(false) }
    var advanceAfterNotif by remember { mutableStateOf(false) }
    var audioGranted by remember { mutableStateOf(isAudioGranted(context)) }
    var dndGranted by remember { mutableStateOf(isDndGranted(context)) }

    val extraFolders by viewModel.extraFolders.collectAsStateWithLifecycle()
    val canRestore by viewModel.canRestore.collectAsStateWithLifecycle()
    val restoreMessage by viewModel.restoreMessage.collectAsStateWithLifecycle()

    // Refresh permission badges whenever returning from Android system Settings (e.g. DND access).
    DisposableEffect(lifecycleOwner, context) {
        val observer =
            LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME) {
                    notifGranted = isNotificationGranted(context)
                    audioGranted = isAudioGranted(context)
                    dndGranted = isDndGranted(context)
                }
            }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val notificationLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            notifGranted = granted || isNotificationGranted(context)
            notifPrompted = true
            val shouldAdvance = advanceAfterNotif
            advanceAfterNotif = false
            if (shouldAdvance && step == STEP_PERMISSIONS) step++
        }

    val audioLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            audioGranted = granted || isAudioGranted(context)
        }

    val folderPicker =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            if (uri != null) {
                runCatching {
                    context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                viewModel.onFolderPicked(uri)
            }
        }

    val backupPicker =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) viewModel.restoreFrom(uri)
        }

    BackHandler(enabled = step > STEP_THEME) { step-- }

    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .background(CliBeatsBackground)
                .safeDrawingPadding()
                .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text("> clibeats --setup", style = MaterialTheme.typography.titleMedium, color = CliBeatsAccent)
        Text(
            text = "Step ${step + 1}/$STEP_COUNT  " + "■".repeat(step + 1) + "□".repeat(STEP_COUNT - step - 1),
            style = MaterialTheme.typography.labelMedium,
            color = CliBeatsTextSecondary,
        )

        Column(
            modifier = Modifier.weight(1f).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            when (step) {
                STEP_THEME -> ThemeStep(currentTheme = currentTheme, onSelect = viewModel::setTheme)
                STEP_PERMISSIONS ->
                    PermissionsStep(
                        notifGranted = notifGranted,
                        audioGranted = audioGranted,
                        dndGranted = dndGranted,
                        onRequestNotifications = {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                            }
                        },
                        onRequestAudio = { audioLauncher.launch(audioPermissionName()) },
                        onRequestDnd = {
                            runCatching {
                                context.startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
                            }
                        },
                    )
                STEP_MUSIC_FOLDER ->
                    MusicFolderStep(
                        defaultMusicSelected = defaultMusicSelected,
                        audioGranted = audioGranted,
                        extraFolders = extraFolders,
                        onToggleDefaultMusic = { defaultMusicSelected = !defaultMusicSelected },
                        onAddAnotherFolder = { folderPicker.launch(defaultMusicFolderUri()) },
                    )
                else ->
                    RestoreBackupStep(
                        canRestore = canRestore,
                        restoreMessage = restoreMessage,
                        onRestoreSnapshot = viewModel::restoreSnapshot,
                        onPickBackupFile = { backupPicker.launch(BACKUP_MIME_TYPES) },
                    )
            }
        }

        OnboardingNavRow(
            step = step,
            showSkip = step == STEP_MUSIC_FOLDER || (step == STEP_BACKUP && restoreMessage == null),
            onBack = { step-- },
            onSkip = {
                if (step == STEP_BACKUP) {
                    viewModel.finish()
                } else {
                    step++
                }
            },
            onNext = {
                when (step) {
                    STEP_PERMISSIONS -> {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !notifGranted && !notifPrompted) {
                            advanceAfterNotif = true
                            notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        } else {
                            step++
                        }
                    }
                    STEP_MUSIC_FOLDER -> {
                        if (defaultMusicSelected && audioGranted) {
                            viewModel.enableDefaultMusicFolder()
                        }
                        step++
                    }
                    STEP_BACKUP -> viewModel.finish()
                    else -> step++
                }
            },
        )
    }
}

@Suppress("FunctionNaming")
@Composable
private fun ThemeStep(
    currentTheme: CliBeatsThemeMode,
    onSelect: (CliBeatsThemeMode) -> Unit,
) {
    TuiBlock(title = "Choose a Theme", isActive = true) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            CliBeatsThemeMode.entries.forEach { mode ->
                Choice(
                    label = mode.displayName,
                    selected = mode == currentTheme,
                    onClick = { onSelect(mode) },
                )
            }
            Text(
                "Preview updates live. Change theme, accent palette, and fonts anytime in Settings.",
                style = MaterialTheme.typography.labelSmall,
                color = CliBeatsTextSecondary,
            )
        }
    }
}

@Suppress("FunctionNaming", "LongParameterList")
@Composable
private fun PermissionsStep(
    notifGranted: Boolean,
    audioGranted: Boolean,
    dndGranted: Boolean,
    onRequestNotifications: () -> Unit,
    onRequestAudio: () -> Unit,
    onRequestDnd: () -> Unit,
) {
    TuiBlock(title = "Permissions", isActive = true) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            PermissionRow(
                title = "Notifications & Media Controls",
                tag = if (notifGranted) "GRANTED" else "REQUIRED",
                summary =
                    "Shows the playback bar in your notification shade, lock screen controls, " +
                        "and offline download progress.",
                granted = notifGranted,
                actionLabel = "[ ALLOW NOTIFICATIONS ]",
                onAllow = onRequestNotifications,
            )
            HorizontalDivider(color = CliBeatsDivider)
            PermissionRow(
                title = "Music & Audio Access",
                tag = if (audioGranted) "GRANTED" else "RECOMMENDED",
                summary =
                    "Lets CLIBeats read Internal Storage / Music automatically without making you " +
                        "pick folders in the file manager.",
                granted = audioGranted,
                actionLabel = "[ ALLOW AUDIO ACCESS ]",
                onAllow = onRequestAudio,
            )
            HorizontalDivider(color = CliBeatsDivider)
            PermissionRow(
                title = "Playback Do Not Disturb",
                tag = if (dndGranted) "GRANTED" else "OPTIONAL",
                summary = "Silences chat notification chimes while music is playing (phone calls still ring).",
                granted = dndGranted,
                actionLabel = "[ OPEN DND SETTINGS ]",
                onAllow = onRequestDnd,
            )
        }
    }
}

@Suppress("FunctionNaming", "LongParameterList")
@Composable
private fun PermissionRow(
    title: String,
    tag: String,
    summary: String,
    granted: Boolean,
    actionLabel: String,
    onAllow: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                color = CliBeatsTextPrimary,
                modifier = Modifier.weight(1f).padding(end = 8.dp),
            )
            Text(
                text = if (granted) "[ ✓ $tag ]" else "[ $tag ]",
                style = MaterialTheme.typography.labelSmall,
                color = if (granted) CliBeatsAccent else CliBeatsTextSecondary,
            )
        }
        Text(text = summary, style = MaterialTheme.typography.labelSmall, color = CliBeatsTextSecondary)
        if (!granted) {
            Text(
                text = actionLabel,
                style = MaterialTheme.typography.labelMedium,
                color = CliBeatsAccent,
                modifier =
                    Modifier
                        .border(1.dp, CliBeatsAccent)
                        .clickable(role = Role.Button, onClick = onAllow)
                        .padding(horizontal = 12.dp, vertical = 8.dp),
            )
        }
    }
}

@Suppress("FunctionNaming")
@Composable
private fun MusicFolderStep(
    defaultMusicSelected: Boolean,
    audioGranted: Boolean,
    extraFolders: List<String>,
    onToggleDefaultMusic: () -> Unit,
    onAddAnotherFolder: () -> Unit,
) {
    TuiBlock(title = "Local Music Folder", isActive = true) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                "Internal Storage / Music is selected by default. Audio files (FLAC, MP3, WAV, M4A, OPUS) " +
                    "and .m3u / .m3u8 playlists inside it are indexed automatically.",
                style = MaterialTheme.typography.bodySmall,
                color = CliBeatsTextPrimary,
            )
            Choice(
                label = "Internal Storage / Music  (default)",
                selected = defaultMusicSelected,
                onClick = onToggleDefaultMusic,
            )
            extraFolders.forEach { folder ->
                Text(
                    text = "▸ $folder  (added)",
                    style = MaterialTheme.typography.labelMedium,
                    color = CliBeatsAccent,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }
            Text(
                text = "[ + CHOOSE ANOTHER FOLDER ]",
                style = MaterialTheme.typography.labelMedium,
                color = CliBeatsTextPrimary,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .border(1.dp, CliBeatsBorderInactive)
                        .clickable(role = Role.Button, onClick = onAddAnotherFolder)
                        .padding(12.dp),
            )
            Text(
                text =
                    if (!audioGranted && defaultMusicSelected && extraFolders.isEmpty()) {
                        "Tip: Grant Music & Audio Access in the previous step (or pick a folder above) " +
                            "to scan local files immediately. You can also set folders later in Settings."
                    } else {
                        "Tap [ NEXT > ] to continue. Add or remove folders anytime in Settings → Local Music."
                    },
                style = MaterialTheme.typography.labelSmall,
                color = CliBeatsTextSecondary,
            )
        }
    }
}

@Suppress("FunctionNaming")
@Composable
private fun RestoreBackupStep(
    canRestore: Boolean,
    restoreMessage: String?,
    onRestoreSnapshot: () -> Unit,
    onPickBackupFile: () -> Unit,
) {
    TuiBlock(title = "Restore Backup", isActive = true) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                "Switching phones or reinstalling CLIBeats? Restore your saved backup to bring back:",
                style = MaterialTheme.typography.bodySmall,
                color = CliBeatsTextPrimary,
            )
            Text(
                text =
                    "• Playlists & ♥ Favorites\n" +
                        "• Listening history & play counts\n" +
                        "• Theme, gestures & app settings",
                style = MaterialTheme.typography.labelSmall,
                color = CliBeatsTextSecondary,
            )
            if (canRestore) {
                Text(
                    text = "[ RESTORE PREVIOUS SNAPSHOT ]",
                    style = MaterialTheme.typography.labelMedium,
                    color = CliBeatsAccent,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .border(1.dp, CliBeatsAccent)
                            .clickable(role = Role.Button, onClick = onRestoreSnapshot)
                            .padding(12.dp),
                )
            }
            Text(
                text = "[ IMPORT BACKUP FILE (.json) ]",
                style = MaterialTheme.typography.labelMedium,
                color = if (canRestore) CliBeatsTextPrimary else CliBeatsAccent,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .border(1.dp, if (canRestore) CliBeatsBorderInactive else CliBeatsAccent)
                        .clickable(role = Role.Button, onClick = onPickBackupFile)
                        .padding(12.dp),
            )
            Text(
                text = "Look for clibeats-backup-*.json inside Download/CLIBeats. New user? Just tap [ DONE ].",
                style = MaterialTheme.typography.labelSmall,
                color = CliBeatsTextSecondary,
            )
            restoreMessage?.let { message ->
                Text(
                    text = message,
                    style = MaterialTheme.typography.labelMedium,
                    color = CliBeatsAccent,
                )
            }
        }
    }
}

@Suppress("FunctionNaming")
@Composable
private fun OnboardingNavRow(
    step: Int,
    showSkip: Boolean,
    onBack: () -> Unit,
    onSkip: () -> Unit,
    onNext: () -> Unit,
) {
    val last = step == STEP_COUNT - 1
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        if (step > STEP_THEME) {
            NavButton("[ < BACK ]", onClick = onBack)
        } else {
            Spacer(modifier = Modifier.height(1.dp))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (showSkip) {
                NavButton("[ SKIP ]", onClick = onSkip)
            }
            NavButton(
                text = if (last) "[ DONE ]" else "[ NEXT > ]",
                primary = true,
                onClick = onNext,
            )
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
