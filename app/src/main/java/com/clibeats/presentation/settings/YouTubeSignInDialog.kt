@file:Suppress(
    "ktlint:standard:function-naming",
    "FunctionNaming",
    "ForbiddenImport",
    "SetJavaScriptEnabled",
    "LongMethod",
    "MagicNumber",
)

package com.clibeats.presentation.settings

import android.annotation.SuppressLint
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.clibeats.data.auth.SapisidAuth
import com.clibeats.data.auth.YouTubeAccountSession
import com.clibeats.presentation.theme.LocalAccentColor
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.concurrent.atomic.AtomicBoolean

private const val GOOGLE_SIGN_IN_URL =
    "https://accounts.google.com/ServiceLogin?service=youtube&uilel=3&continue=https%3A%2F%2Fmusic.youtube.com%2F"
private const val MUSIC_HOST = "music.youtube.com"
private const val MUSIC_ORIGIN = "https://music.youtube.com"

// Standard Chrome mobile UA without "; wv" so Google Sign-In never blocks the embedded WebView.
private const val SIGN_IN_USER_AGENT =
    "Mozilla/5.0 (Linux; Android 15; Pixel 9 Pro) AppleWebKit/537.36 " +
        "(KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

private const val READ_YTCFG_JS =
    "(function(){try{var c=window.ytcfg;" +
        "return JSON.stringify({" +
        "loggedIn:c&&c.get('LOGGED_IN')," +
        "visitorData:c&&c.get('VISITOR_DATA')," +
        "dataSyncId:c&&c.get('DATASYNC_ID')," +
        "pageId:c&&c.get('DELEGATED_SESSION_ID')," +
        "authUser:c&&String(c.get('SESSION_INDEX')||'0')," +
        "clientVersion:c&&c.get('INNERTUBE_CLIENT_VERSION')" +
        "});}catch(e){return '{}';}})()"

/**
 * Full-screen in-app Google / YouTube Music sign-in dialog.
 * Captures the authenticated `music.youtube.com` cookie + `ytcfg` account scope once sign-in completes.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun YouTubeSignInDialog(
    onSignedIn: (YouTubeAccountSession) -> Unit,
    onDismiss: () -> Unit,
) {
    val accent = LocalAccentColor.current
    var loading by remember { mutableStateOf(true) }
    val captured = remember { AtomicBoolean(false) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.background),
        ) {
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surface)
                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant)
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "> SIGN IN WITH GOOGLE · YOUTUBE MUSIC",
                    style = MaterialTheme.typography.labelLarge,
                    color = accent,
                )
                Text(
                    text = "[ CLOSE ]",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier =
                        Modifier
                            .clickable(role = Role.Button, onClick = onDismiss)
                            .padding(horizontal = 6.dp, vertical = 4.dp),
                )
            }
            if (loading) {
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth(),
                    color = accent,
                )
            }
            Box(modifier = Modifier.fillMaxSize()) {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx ->
                        WebView(ctx).apply {
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            settings.userAgentString = SIGN_IN_USER_AGENT
                            val cm = CookieManager.getInstance()
                            cm.setAcceptCookie(true)
                            cm.setAcceptThirdPartyCookies(this, true)
                            webViewClient =
                                object : WebViewClient() {
                                    override fun shouldOverrideUrlLoading(
                                        view: WebView?,
                                        request: WebResourceRequest?,
                                    ): Boolean = false

                                    override fun onPageFinished(
                                        view: WebView?,
                                        url: String?,
                                    ) {
                                        loading = false
                                        if (url == null || MUSIC_HOST !in url || captured.get()) return
                                        val cookie =
                                            CookieManager.getInstance().getCookie(MUSIC_ORIGIN).orEmpty()
                                        if (SapisidAuth.sapisidFrom(cookie) == null) return
                                        view?.evaluateJavascript(READ_YTCFG_JS) { raw ->
                                            if (captured.compareAndSet(false, true)) {
                                                onSignedIn(parseCapturedSession(cookie, raw))
                                            }
                                        }
                                    }
                                }
                            loadUrl(GOOGLE_SIGN_IN_URL)
                        }
                    },
                    onRelease = { webView ->
                        webView.stopLoading()
                        webView.destroy()
                    },
                )
            }
        }
    }
}

private val signInJson = Json { ignoreUnknownKeys = true }

internal fun parseCapturedSession(
    cookie: String,
    rawJsResult: String?,
): YouTubeAccountSession {
    val unquoted =
        runCatching {
            val trimmed = rawJsResult?.trim().orEmpty()
            if (trimmed.startsWith("\"") && trimmed.endsWith("\"")) {
                signInJson.decodeFromString<String>(trimmed)
            } else {
                trimmed
            }
        }.getOrDefault("{}")
    val obj = runCatching { signInJson.parseToJsonElement(unquoted).jsonObject }.getOrNull()
    val loggedIn = obj?.get("loggedIn")?.jsonPrimitive?.contentOrNull == "true"
    val pageId = if (loggedIn) obj?.get("pageId")?.jsonPrimitive?.contentOrNull else null
    val dataSyncId =
        if (loggedIn) {
            pageId ?: SapisidAuth.normalizeDataSyncId(obj?.get("dataSyncId")?.jsonPrimitive?.contentOrNull)
        } else {
            null
        }
    val authUser =
        if (loggedIn) {
            obj?.get("authUser")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: "0"
        } else {
            "0"
        }
    val visitorData = obj?.get("visitorData")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
    val clientVersion = obj?.get("clientVersion")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
    return YouTubeAccountSession(
        cookie = cookie,
        dataSyncId = dataSyncId,
        pageId = pageId,
        authUser = authUser,
        visitorData = visitorData,
        clientVersion = clientVersion,
    )
}
