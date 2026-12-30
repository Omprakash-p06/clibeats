@file:Suppress(
    "ktlint:standard:function-naming",
    "FunctionNaming",
    "ForbiddenImport",
    "LongMethod",
    "MagicNumber",
)

package com.clibeats.presentation.settings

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
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.clibeats.data.auth.YouTubeAccountSession
import com.clibeats.presentation.component.CliConfirmDialog
import com.clibeats.presentation.theme.LocalAccentColor

@Composable
internal fun AccountSettingsBlock(
    account: YouTubeAccountSession?,
    onSignedIn: (YouTubeAccountSession) -> Unit,
    onSignOut: () -> Unit,
) {
    val accent = LocalAccentColor.current
    var showSignIn by remember { mutableStateOf(false) }
    var confirmSignOut by remember { mutableStateOf(false) }

    if (showSignIn) {
        YouTubeSignInDialog(
            onSignedIn = { session ->
                showSignIn = false
                onSignedIn(session)
            },
            onDismiss = { showSignIn = false },
        )
    }
    if (confirmSignOut) {
        CliConfirmDialog(
            command = "auth --logout youtube",
            message =
                "Sign out of YouTube Music? Your local playlists, favorites, and downloads stay untouched.",
            confirmLabel = "Sign out",
            onConfirm = onSignOut,
            onDismiss = { confirmSignOut = false },
        )
    }

    SettingsPanel(label = "YouTube Music") {
        if (account != null) {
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
                            text = (account.accountName ?: "Y").take(1).uppercase(),
                            style = MaterialTheme.typography.titleMedium,
                            color = accent,
                        )
                    }
                }
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = account.accountName ?: "YouTube Music account",
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = account.accountHandle ?: "● Signed in",
                        style = MaterialTheme.typography.labelSmall,
                        color = accent,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Text(
                text =
                    "Your YouTube Music playlists appear in the Playlists tab below local playlists, " +
                        "Spotify Top 50 charts are enabled on Home, and signed-in requests avoid " +
                        "mobile-data rate limits.",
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
                            .clickable(role = Role.Button) { confirmSignOut = true }
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                )
            }
        } else {
            Text(
                text = "Sign in with Google (Optional)",
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text =
                    "• Shows your YouTube Music playlists & Liked Music in the Playlists tab\n" +
                        "• Unlocks Spotify Top 50 charts & fuller Explore discovery on Home\n" +
                        "• Prevents anonymous mobile-data rate limits and bot checks\n" +
                        "• Session is encrypted locally on your device only",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = "[ SIGN IN WITH GOOGLE ]",
                style = MaterialTheme.typography.labelMedium,
                color = readableOn(accent),
                modifier =
                    Modifier
                        .clip(SettingsShape)
                        .background(accent)
                        .clickable(role = Role.Button) { showSignIn = true }
                        .padding(horizontal = 16.dp, vertical = 10.dp),
            )
        }
    }
}
