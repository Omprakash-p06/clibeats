@file:Suppress(
    "ForbiddenImport",
    "MaxLineLength",
    "MagicNumber",
    "TooManyFunctions",
    "TooGenericExceptionCaught",
    "ReturnCount",
)

package com.clibeats.data.provider.youtube

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.webkit.ConsoleMessage
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.annotation.MainThread
import androidx.annotation.RequiresApi
import com.clibeats.util.DiagnosticLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.Headers.Companion.toHeaders
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.Continuation
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Reusable BotGuard PO-token minter (backed by [BotGuardWebViewMinter] on Android or fakes in tests). */
internal interface PoTokenMinter {
    val isExpired: Boolean
    val isDead: Boolean

    suspend fun generatePoToken(identifier: String): String

    fun close()
}

/**
 * Runs YouTube's BotGuard VM inside an offline (`blockNetworkLoads = true`) Android [WebView],
 * fetches the challenge + integrity token via OkHttp (sharing [com.clibeats.data.network.YouTubeAddressFamily]),
 * and keeps the resulting JS minter alive to produce session & video-bound PO tokens in <50 ms.
 */
@SuppressLint("SetJavaScriptEnabled")
internal class BotGuardWebViewMinter private constructor(
    context: Context,
    private val okHttpClient: OkHttpClient,
    private val initContinuation: Continuation<BotGuardWebViewMinter>,
) : PoTokenMinter {
    private val webView = WebView(context)
    private val scope = MainScope()
    private val initResumed = AtomicBoolean(false)
    private val requestCounter = AtomicLong(0L)
    private val pendingTokens = ConcurrentHashMap<String, Continuation<String>>()

    @Volatile
    private var closed = false

    @Volatile
    override var isDead: Boolean = false
        private set

    @Volatile
    private var expiresAtMs: Long = 0L

    override val isExpired: Boolean
        get() = expiresAtMs <= System.currentTimeMillis()

    private val exceptionHandler =
        CoroutineExceptionHandler { _, error ->
            failInitialization(error)
        }

    init {
        WebView.setWebContentsDebuggingEnabled(false)
        webView.settings.apply {
            javaScriptEnabled = true
            blockNetworkLoads = true
            allowFileAccess = false
            allowContentAccess = false
            userAgentString = BOTGUARD_USER_AGENT
        }
        webView.addJavascriptInterface(this, JS_INTERFACE)
        webView.webChromeClient = buildChromeClient()
        webView.webViewClient = buildWebViewClient()
    }

    private fun buildChromeClient(): WebChromeClient =
        object : WebChromeClient() {
            override fun onConsoleMessage(m: ConsoleMessage): Boolean {
                val msg = m.message()
                if (msg.contains("Uncaught")) {
                    val detail = "\"$msg\" (${m.sourceId()}:${m.lineNumber()})"
                    if (initResumed.get()) {
                        isDead = true
                        val err = PoTokenException(detail)
                        close()
                        failAllPending(err)
                    } else {
                        val err = BadWebViewException(detail)
                        failInitialization(err)
                        failAllPending(err)
                    }
                }
                return true
            }
        }

    private fun buildWebViewClient(): WebViewClient =
        object : WebViewClient() {
            @RequiresApi(Build.VERSION_CODES.O)
            override fun onRenderProcessGone(
                view: WebView,
                detail: RenderProcessGoneDetail,
            ): Boolean {
                isDead = true
                val err = PoTokenException("PoToken WebView renderer gone")
                failInitialization(err)
                failAllPending(err)
                return true
            }
        }

    private fun start() {
        scope.launch(exceptionHandler) {
            val html =
                BotGuardPoTokenUtil.PO_TOKEN_HTML.replaceFirst(
                    "</script>",
                    "\n$JS_INTERFACE.downloadAndRunBotguard()</script>",
                )
            webView.loadDataWithBaseURL(YOUTUBE_ORIGIN, html, "text/html", "utf-8", null)
        }
    }

    @JavascriptInterface
    fun downloadAndRunBotguard() {
        postBotGuard(
            url = CREATE_URL,
            payload = """[ "$REQUEST_KEY" ]""",
        ) { responseBody ->
            val challengeJson = BotGuardPoTokenUtil.parseChallengeData(responseBody)
            webView.evaluateJavascript(
                """try {
                    var data = $challengeJson;
                    runBotGuard(data).then(function(result) {
                        window.webPoSignalOutput = result.webPoSignalOutput;
                        $JS_INTERFACE.onRunBotguardResult(result.botguardResponse);
                    }, function(error) {
                        $JS_INTERFACE.onJsInitializationError(String(error));
                    });
                } catch (error) {
                    $JS_INTERFACE.onJsInitializationError(String(error));
                }""",
                null,
            )
        }
    }

    @JavascriptInterface
    fun onRunBotguardResult(botguardResponse: String) {
        postBotGuard(
            url = GENERATE_IT_URL,
            payload = """[ "$REQUEST_KEY", "$botguardResponse" ]""",
        ) { responseBody ->
            try {
                val (integrityTokenJs, ttlSec) = BotGuardPoTokenUtil.parseIntegrityTokenData(responseBody)
                val safeTtlSec = (ttlSec - EXPIRY_MARGIN_SEC).coerceAtLeast(MIN_TTL_SEC)
                expiresAtMs = System.currentTimeMillis() + safeTtlSec * 1_000L
                webView.evaluateJavascript(
                    """try {
                        window.integrityToken = $integrityTokenJs;
                        createPoTokenMinter(window.webPoSignalOutput, window.integrityToken).then(function() {
                            $JS_INTERFACE.onMinterCreated();
                        }).catch(function(error) {
                            $JS_INTERFACE.onJsInitializationError(String(error));
                        });
                    } catch (error) {
                        $JS_INTERFACE.onJsInitializationError(String(error));
                    }""",
                    null,
                )
            } catch (e: Exception) {
                failInitialization(PoTokenException("parseIntegrityTokenData failed: ${e.message}"))
            }
        }
    }

    @JavascriptInterface
    fun onMinterCreated() {
        if (initResumed.compareAndSet(false, true)) {
            initContinuation.resume(this)
        }
    }

    @JavascriptInterface
    fun onJsInitializationError(error: String) {
        failInitialization(buildExceptionForJsError(error))
    }

    override suspend fun generatePoToken(identifier: String): String {
        if (isDead || closed) {
            throw PoTokenException("PoToken WebView is dead or closed")
        }
        val requestKey = "$identifier#${requestCounter.incrementAndGet()}"
        return try {
            withTimeout(GENERATE_TIMEOUT_MS) {
                mintInWebView(identifier, requestKey)
            }
        } catch (e: TimeoutCancellationException) {
            isDead = true
            pendingTokens.remove(requestKey)
            throw PoTokenException("PO token mint timed out after ${GENERATE_TIMEOUT_MS}ms", e)
        }
    }

    private suspend fun mintInWebView(
        identifier: String,
        requestKey: String,
    ): String =
        withContext(Dispatchers.Main) {
            suspendCancellableCoroutine { cont ->
                pendingTokens[requestKey] = cont
                cont.invokeOnCancellation { pendingTokens.remove(requestKey) }
                val u8 = BotGuardPoTokenUtil.stringToU8(identifier)
                val escapedKey = requestKey.replace("\\", "\\\\").replace("\"", "\\\"")
                webView.evaluateJavascript(
                    """(function() {
                        var requestKey = "$escapedKey";
                        try {
                            var u8Id = $u8;
                            obtainPoToken(u8Id).then(function(poTokenU8) {
                                $JS_INTERFACE.onObtainPoTokenResult(requestKey, poTokenU8.join(","));
                            }).catch(function(error) {
                                $JS_INTERFACE.onObtainPoTokenError(requestKey, String(error));
                            });
                        } catch (error) {
                            $JS_INTERFACE.onObtainPoTokenError(requestKey, String(error));
                        }
                    })();""",
                    null,
                )
            }
        }

    @JavascriptInterface
    fun onObtainPoTokenResult(
        requestKey: String,
        poTokenU8: String,
    ) {
        val cont = pendingTokens.remove(requestKey) ?: return
        runCatching { BotGuardPoTokenUtil.u8ToBase64(poTokenU8) }
            .onSuccess { cont.resume(it) }
            .onFailure { cont.resumeWithException(it) }
    }

    @JavascriptInterface
    fun onObtainPoTokenError(
        requestKey: String,
        error: String,
    ) {
        pendingTokens.remove(requestKey)?.resumeWithException(PoTokenException(error))
    }

    private fun postBotGuard(
        url: String,
        payload: String,
        onSuccess: (String) -> Unit,
    ) {
        scope.launch(exceptionHandler) {
            val request =
                Request.Builder()
                    .url(url)
                    .post(payload.toRequestBody())
                    .headers(
                        mapOf(
                            "User-Agent" to BOTGUARD_USER_AGENT,
                            "Accept" to "application/json",
                            "Content-Type" to "application/json+protobuf",
                            "x-goog-api-key" to GOOGLE_API_KEY,
                            "x-user-agent" to "grpc-web-javascript/0.1",
                        ).toHeaders(),
                    ).build()
            val (code, body) =
                withContext(Dispatchers.IO) {
                    okHttpClient.newCall(request).execute().use { resp ->
                        resp.code to if (resp.code == HTTP_OK) resp.body?.string() else null
                    }
                }
            if (body.isNullOrEmpty()) {
                failInitialization(PoTokenException("BotGuard HTTP $code (empty body)"))
            } else {
                onSuccess(body)
            }
        }
    }

    private fun failInitialization(error: Throwable) {
        close()
        if (initResumed.compareAndSet(false, true)) {
            runCatching { initContinuation.resumeWithException(error) }
        }
    }

    private fun failAllPending(error: Throwable) {
        val snapshot = pendingTokens.toMap()
        pendingTokens.clear()
        snapshot.values.forEach { cont -> runCatching { cont.resumeWithException(error) } }
    }

    override fun close() {
        if (closed) return
        closed = true
        scope.cancel()
        if (Looper.myLooper() == Looper.getMainLooper()) {
            destroyWebView()
        } else {
            Handler(Looper.getMainLooper()).post { destroyWebView() }
        }
    }

    @MainThread
    private fun destroyWebView() {
        runCatching {
            webView.stopLoading()
            webView.removeJavascriptInterface(JS_INTERFACE)
            webView.clearHistory()
            webView.loadUrl("about:blank")
            webView.onPause()
            webView.removeAllViews()
            webView.destroy()
        }.onFailure {
            DiagnosticLogger.logError("potoken", "PO_TOKEN_TEARDOWN", it.javaClass.simpleName)
        }
    }

    companion object {
        private const val YOUTUBE_ORIGIN = "https://www.youtube.com"
        private const val CREATE_URL = "https://www.youtube.com/api/jnn/v1/Create"
        private const val GENERATE_IT_URL = "https://www.youtube.com/api/jnn/v1/GenerateIT"
        private const val GOOGLE_API_KEY = "AIzaSyDyT5W0Jh49F30Pqqtyfdf7pDLFKLJoAnw"
        private const val REQUEST_KEY = "O43z0dpjhgX20SCx4KAo"
        private const val BOTGUARD_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
        private const val JS_INTERFACE = "CliBeatsBotGuard"
        private const val INIT_TIMEOUT_MS = 10_000L
        private const val GENERATE_TIMEOUT_MS = 6_000L
        private const val EXPIRY_MARGIN_SEC = 600L
        private const val MIN_TTL_SEC = 60L
        private const val HTTP_OK = 200

        suspend fun create(
            context: Context,
            okHttpClient: OkHttpClient,
        ): BotGuardWebViewMinter {
            var created: BotGuardWebViewMinter? = null
            return try {
                withTimeout(INIT_TIMEOUT_MS) {
                    withContext(Dispatchers.Main) {
                        suspendCancellableCoroutine { cont ->
                            val minter = BotGuardWebViewMinter(context, okHttpClient, cont)
                            created = minter
                            minter.start()
                        }
                    }
                }
            } catch (e: TimeoutCancellationException) {
                closeQuietly(created)
                throw PoTokenException("BotGuard init timed out after ${INIT_TIMEOUT_MS}ms", e)
            } catch (e: CancellationException) {
                closeQuietly(created)
                throw e
            }
        }

        private suspend fun closeQuietly(minter: BotGuardWebViewMinter?) {
            if (minter == null) return
            withContext(NonCancellable + Dispatchers.Main) {
                minter.initResumed.set(true)
                minter.close()
            }
        }
    }
}
