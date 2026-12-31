@file:Suppress(
    "ktlint:standard:function-naming",
    "FunctionNaming",
    "ForbiddenImport",
    "LongMethod",
    "MagicNumber",
)

package com.clibeats.presentation.settings

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import coil.compose.AsyncImage
import com.clibeats.data.auth.YouTubeAccountSession
import com.clibeats.presentation.component.CliConfirmDialog
import com.clibeats.presentation.theme.CliBeatsDivider
import com.clibeats.presentation.theme.CliBeatsSurface
import com.clibeats.presentation.theme.LocalAccentColor

private val YT_MUSIC_RED = Color(0xFFFF0033)
private val GOOGLE_BLUE = Color(0xFF4285F4)

@Composable
internal fun AccountSettingsBlock(
    account: YouTubeAccountSession?,
    onSignedIn: (YouTubeAccountSession) -> Unit,
    onSignOut: () -> Unit,
) {
    val accent = LocalAccentColor.current
    var showBenefitsDialog by remember { mutableStateOf(false) }
    var showSignInWebView by remember { mutableStateOf(false) }
    var confirmSignOut by remember { mutableStateOf(false) }

    if (showBenefitsDialog) {
        GoogleSignInBenefitsDialog(
            isStartupPrompt = false,
            onContinue = {
                showBenefitsDialog = false
                showSignInWebView = true
            },
            onDismiss = { showBenefitsDialog = false },
        )
    }
    if (showSignInWebView) {
        YouTubeSignInDialog(
            onSignedIn = { session ->
                showSignInWebView = false
                onSignedIn(session)
            },
            onDismiss = { showSignInWebView = false },
        )
    }
    if (confirmSignOut) {
        CliConfirmDialog(
            command = "auth --logout youtube-music",
            message =
                "Sign out of YouTube Music (Google account)? Your local playlists, favorites, " +
                    "and downloads stay untouched.",
            confirmLabel = "Sign out",
            onConfirm = onSignOut,
            onDismiss = { confirmSignOut = false },
        )
    }

    SettingsPanel(label = "YouTube Music · Google") {
        if (account != null) {
            SignedInAccountContent(
                account = account,
                accent = accent,
                onSignOutClick = { confirmSignOut = true },
            )
        } else {
            SignedOutAccountContent(
                accent = accent,
                onSignInClick = { showBenefitsDialog = true },
            )
        }
    }
}

@Composable
private fun SignedInAccountContent(
    account: YouTubeAccountSession,
    accent: Color,
    onSignOutClick: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier =
                Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .border(1.dp, accent, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            if (!account.avatarUrl.isNullOrBlank()) {
                AsyncImage(
                    model = account.avatarUrl,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.size(48.dp),
                )
            } else {
                Text(
                    text = (account.accountName ?: "G").take(1).uppercase(),
                    style = MaterialTheme.typography.titleMedium,
                    color = accent,
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = account.accountName ?: "Google Account",
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                YouTubeMusicMark(size = 14.dp)
                Text(
                    text = account.accountHandle ?: "Connected to YouTube Music",
                    style = MaterialTheme.typography.labelSmall,
                    color = accent,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
    Text(
        text =
            "Your YouTube Music playlists appear in Playlists, YouTube Premium accounts get " +
                "256 kbps high-bitrate audio, Spotify Top 50 charts are enabled on Home, and " +
                "signed-in requests avoid mobile-data rate limits.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Spacer(Modifier.height(4.dp))
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.End,
    ) {
        Text(
            text = "[ SIGN OUT ]",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.error,
            modifier =
                Modifier
                    .border(1.dp, MaterialTheme.colorScheme.error, SettingsShape)
                    .clickable(role = Role.Button, onClick = onSignOutClick)
                    .padding(horizontal = 14.dp, vertical = 8.dp),
        )
    }
}

@Composable
private fun SignedOutAccountContent(
    accent: Color,
    onSignInClick: () -> Unit,
) {
    GoogleYouTubeMusicHeader()
    Spacer(Modifier.height(4.dp))
    Text(
        text =
            "Sign in to YouTube Music using your Google account to sync playlists, unlock " +
                "256 kbps Premium audio, and avoid rate limits. Your session stays encrypted " +
                "locally on this device only — we never see your password or collect any data.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Spacer(Modifier.height(6.dp))
    Text(
        text = "[ SIGN IN WITH GOOGLE ]",
        style = MaterialTheme.typography.labelMedium,
        color = readableOn(accent),
        modifier =
            Modifier
                .clip(SettingsShape)
                .background(accent)
                .clickable(role = Role.Button, onClick = onSignInClick)
                .padding(horizontal = 16.dp, vertical = 10.dp),
    )
}

/**
 * Transparent CLI-styled modal shown before launching Google sign-in (and once after updating to v3.0.0
 * for users who haven't signed in yet). Explains the benefits and guarantees zero data collection.
 */
@Composable
fun GoogleSignInBenefitsDialog(
    isStartupPrompt: Boolean,
    onContinue: () -> Unit,
    onDismiss: () -> Unit,
) {
    val accent = LocalAccentColor.current
    Dialog(onDismissRequest = onDismiss) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .background(CliBeatsSurface, RoundedCornerShape(4.dp))
                    .border(1.dp, accent, RoundedCornerShape(4.dp))
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text =
                    if (isStartupPrompt) {
                        "> clibeats v3.0 · auth --youtube-music"
                    } else {
                        "> auth --youtube-music --info"
                    },
                style = MaterialTheme.typography.labelMedium,
                color = accent,
            )
            GoogleYouTubeMusicHeader()
            Text(
                text =
                    if (isStartupPrompt) {
                        "Sign in to YouTube Music with Google for the best CLIBeats experience (optional):"
                    } else {
                        "Why signing in to YouTube Music with Google is recommended:"
                    },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
            BulletPoint(
                prefix = "▸",
                prefixColor = accent,
                text = "Syncs your YouTube Music playlists & Liked Music right inside Playlists",
            )
            BulletPoint(
                prefix = "▸",
                prefixColor = accent,
                text = "Unlocks Spotify Top 50 charts & fuller Home discovery",
            )
            BulletPoint(
                prefix = "▸",
                prefixColor = accent,
                text = "Unlocks 256 kbps high-bitrate audio automatically with YouTube Premium",
            )
            BulletPoint(
                prefix = "▸",
                prefixColor = accent,
                text = "Prevents mobile-data rate limits & YouTube bot-check stream blocks",
            )
            BulletPoint(
                prefix = "▸",
                prefixColor = accent,
                text = "Faster, more reliable search and instant playback",
            )
            HorizontalDivider(thickness = 1.dp, color = CliBeatsDivider)
            Text(
                text = "> PRIVACY & TRANSPARENCY",
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                color = accent,
            )
            BulletPoint(
                prefix = "✓",
                prefixColor = accent,
                text = "We do NOT steal, track, or upload any personal info or passwords.",
            )
            BulletPoint(
                prefix = "✓",
                prefixColor = accent,
                text = "You sign in directly on Google's official page for YouTube Music.",
            )
            BulletPoint(
                prefix = "✓",
                prefixColor = accent,
                text = "Your session is encrypted on your device only. Sign out anytime in 1 tap.",
            )
            Spacer(Modifier.height(4.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = if (isStartupPrompt) "[ MAYBE LATER ]" else "[ NOT NOW ]",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier =
                        Modifier
                            .border(1.dp, CliBeatsDivider, SettingsShape)
                            .clickable(role = Role.Button, onClick = onDismiss)
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                )
                Text(
                    text = if (isStartupPrompt) "[ SIGN IN WITH GOOGLE ]" else "[ CONTINUE ]",
                    style = MaterialTheme.typography.labelMedium,
                    color = readableOn(accent),
                    modifier =
                        Modifier
                            .clip(SettingsShape)
                            .background(accent)
                            .clickable(role = Role.Button, onClick = onContinue)
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                )
            }
        }
    }
}

@Composable
private fun GoogleYouTubeMusicHeader() {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        YouTubeMusicMark(size = 32.dp)
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "YouTube Music",
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Box(
                    modifier =
                        Modifier
                            .size(14.dp)
                            .clip(CircleShape)
                            .background(GOOGLE_BLUE.copy(alpha = 0.16f))
                            .border(1.dp, GOOGLE_BLUE, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "G",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                        color = GOOGLE_BLUE,
                    )
                }
                Text(
                    text = "Sign in with Google",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
        }
    }
}

/** Crisp vector YouTube Music play-in-ring emblem (no bitmap asset needed). */
@Composable
internal fun YouTubeMusicMark(size: Dp = 16.dp) {
    Canvas(modifier = Modifier.size(size)) {
        val radius = this.size.minDimension / 2f
        val center = Offset(radius, radius)
        drawCircle(color = YT_MUSIC_RED, radius = radius, center = center)
        drawCircle(
            color = Color.White,
            radius = radius * 0.62f,
            center = center,
            style = Stroke(width = radius * 0.13f),
        )
        val triSize = radius * 0.36f
        val triangle =
            Path().apply {
                moveTo(center.x - triSize * 0.42f, center.y - triSize * 0.68f)
                lineTo(center.x + triSize * 0.78f, center.y)
                lineTo(center.x - triSize * 0.42f, center.y + triSize * 0.68f)
                close()
            }
        drawPath(triangle, color = Color.White)
    }
}

@Composable
private fun BulletPoint(
    prefix: String,
    prefixColor: Color,
    text: String,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = prefix,
            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Bold),
            color = prefixColor,
        )
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
    }
}
