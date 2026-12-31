@file:Suppress("ForbiddenImport", "ReturnCount")

package com.clibeats.data.provider.api

import com.clibeats.data.auth.YouTubeAuthStore
import com.clibeats.data.network.awaitText
import com.clibeats.data.provider.dto.UserLocale
import com.clibeats.util.DiagnosticLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.ConnectionPool
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Maintains lightweight, self-healing `WEB_REMIX` InnerTube session state (`visitorData` and live
 * `clientVersion`) plus targeted idle-connection eviction for YouTube Music API calls.
 *
 * - Passively captures `responseContext.visitorData` from search/browse responses.
 * - Bootstraps fresh `visitorData` from YouTube's `sw.js_data` bootstrap (or `music.youtube.com`
 *   shell `ytcfg`, which also updates the live `INNERTUBE_CLIENT_VERSION`), falling back to
 *   `visitor_id` if needed.
 * - On HTTP 403 or a validated network handoff, evicts idle HTTP/2 sockets from the InnerTube
 *   [ConnectionPool] and mints a fresh session so retries never reuse a rejected socket or token.
 */
@Singleton
class InnerTubeSessionManager internal constructor(
    private val visitorIdUrl: String,
    private val customEndpointOnly: Boolean,
    private val authStore: YouTubeAuthStore? = null,
) {
    internal constructor(visitorIdUrl: String) : this(visitorIdUrl, customEndpointOnly = true, authStore = null)

    internal constructor() : this(VISITOR_ID_URL, customEndpointOnly = false, authStore = null)

    @Inject
    constructor(authStore: YouTubeAuthStore) : this(VISITOR_ID_URL, customEndpointOnly = false, authStore = authStore)

    internal data class Session(val generation: Long, val visitor: String?)

    val isSignedIn: Boolean get() = authStore?.isSignedIn == true

    fun currentDataSyncId(): String? = authStore?.currentSession()?.dataSyncId

    fun currentPageId(): String? = authStore?.currentSession()?.pageId

    private var generation = 0L

    @Volatile private var nextBootstrapMs = 0L
    private val refreshMutex = Mutex()
    private val json = Json { ignoreUnknownKeys = true }

    @Volatile
    private var visitorDataValue: String? = null

    @Volatile
    private var visitorExpiresAtMs: Long = 0L

    @Volatile
    private var liveClientVersion: String = WEB_REMIX_CLIENT_VERSION

    @Volatile
    private var innerTubeClient: OkHttpClient? = null

    @Volatile
    private var innerTubePool: ConnectionPool? = null

    internal fun attachClient(client: OkHttpClient) {
        innerTubeClient = client
        innerTubePool = client.connectionPool
    }

    fun currentClientVersion(): String = authStore?.currentSession()?.clientVersion ?: liveClientVersion

    /** Client version for anonymous requests (never uses signed-in WebView session state). */
    val anonymousClientVersion: String get() = liveClientVersion

    @Synchronized
    fun currentVisitorData(
        nowMs: Long = System.currentTimeMillis(),
        includeAuth: Boolean = true,
    ): String? {
        if (includeAuth) {
            authStore?.currentSession()?.visitorData?.takeIf { it.isNotBlank() }?.let { return it }
        }
        val current = visitorDataValue
        return if (current == null || nowMs >= visitorExpiresAtMs) {
            visitorDataValue = null
            null
        } else {
            current
        }
    }

    @Synchronized
    fun recordVisitorData(
        visitorData: String?,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        val clean = visitorData?.trim()?.takeIf { it.isNotEmpty() } ?: return
        visitorDataValue = clean
        visitorExpiresAtMs = nowMs + VISITOR_TTL_MS
    }

    @Synchronized
    fun invalidateSessionAndConnections(reason: String) {
        visitorDataValue = null
        visitorExpiresAtMs = 0L
        generation++
        nextBootstrapMs = 0L
        runCatching { innerTubePool?.evictAll() }
        DiagnosticLogger.logRecovery("INNERTUBE_RESET", "reason=$reason")
    }

    @Synchronized
    private fun snapshot(anonymousOnly: Boolean = false): Session {
        return Session(generation, currentVisitorData(includeAuth = !anonymousOnly))
    }

    @Synchronized
    internal fun accept(
        session: Session,
        visitor: String?,
    ) {
        if (session.generation == generation) recordVisitorData(visitor)
    }

    /** Waiters reuse the result of an earlier refresh, even when the service issued the same ID. */
    internal suspend fun searchSession(
        rejected: Session? = null,
        anonymousOnly: Boolean = false,
    ): Session =
        refreshMutex.withLock {
            val before = snapshot(anonymousOnly)
            if (rejected != null && rejected.generation == before.generation) {
                invalidateSessionAndConnections("search_403")
            }
            val current = snapshot(anonymousOnly)
            val client = innerTubeClient
            val ready = current.visitor != null || System.currentTimeMillis() < nextBootstrapMs
            if (ready || client == null) return@withLock current
            val fresh =
                withContext(Dispatchers.IO) {
                    withTimeoutOrNull(VISITOR_FETCH_TIMEOUT_MS) { fetchFreshSession(client) }
                }
            synchronized(this) {
                if (generation == current.generation) {
                    recordVisitorData(fresh)
                    nextBootstrapMs = System.currentTimeMillis() + BOOTSTRAP_COOLDOWN_MS
                }
                snapshot(anonymousOnly)
            }
        }

    private suspend fun fetchFreshSession(client: OkHttpClient): String? {
        if (customEndpointOnly) return fetchFromVisitorIdEndpoint(client)
        // Prefer music.youtube.com shell first so both live clientVersion and music-scoped visitorData stay aligned.
        fetchFromMusicShell(client)?.let { return it }
        fetchFromSwJsData(client)?.let { return it }
        return fetchFromVisitorIdEndpoint(client)
    }

    private suspend fun fetchFromSwJsData(client: OkHttpClient): String? =
        runCatching {
            val req =
                Request.Builder()
                    .url(SW_JS_DATA_URL)
                    .header("User-Agent", WEB_REMIX_USER_AGENT)
                    .get()
                    .build()
            val raw = client.newCall(req).awaitText() ?: return@runCatching null
            VISITOR_DATA_REGEX.find(raw)?.value
        }.onFailure { if (it is CancellationException) throw it }.getOrNull()

    private suspend fun fetchFromMusicShell(client: OkHttpClient): String? =
        runCatching {
            val req =
                Request.Builder()
                    .url("$MUSIC_ORIGIN/")
                    .header(InnerTubeHeaderInterceptor.ANONYMOUS_HEADER, "1")
                    .header("User-Agent", WEB_REMIX_USER_AGENT)
                    .header("Accept-Language", with(UserLocale) { "$hl-$gl,$hl;q=0.9,en;q=0.8" })
                    .get()
                    .build()
            val html = client.newCall(req).awaitText() ?: return@runCatching null
            CONFIG_CLIENT_VERSION.find(html)?.groupValues?.getOrNull(1)
                ?.takeIf { it.isNotBlank() }
                ?.let { liveClientVersion = it }
            CONFIG_VISITOR_DATA.find(html)?.groupValues?.getOrNull(1)?.takeIf { it.isNotBlank() }
        }.onFailure { if (it is CancellationException) throw it }.getOrNull()

    private suspend fun fetchFromVisitorIdEndpoint(client: OkHttpClient): String? =
        runCatching {
            val cver = currentClientVersion()
            val payload =
                buildJsonObject {
                    putJsonObject("context") {
                        putJsonObject("client") {
                            put("clientName", WEB_REMIX_CLIENT_NAME)
                            put("clientVersion", cver)
                            put("osName", WEB_REMIX_OS_NAME)
                            put("osVersion", WEB_REMIX_OS_VERSION)
                            put("hl", UserLocale.hl)
                            put("gl", UserLocale.gl)
                        }
                    }
                }.toString()
            val req =
                Request.Builder()
                    .url(visitorIdUrl)
                    .header("User-Agent", WEB_REMIX_USER_AGENT)
                    .header("Content-Type", JSON_CONTENT_TYPE)
                    .header("Origin", MUSIC_ORIGIN)
                    .header("X-Origin", MUSIC_ORIGIN)
                    .header("Referer", MUSIC_REFERER)
                    .header("X-YouTube-Client-Name", WEB_REMIX_CLIENT_ID)
                    .header("X-YouTube-Client-Version", cver)
                    .post(payload.toRequestBody(JSON_MEDIA_TYPE))
                    .build()
            val raw = client.newCall(req).awaitText() ?: return@runCatching null
            val root = json.parseToJsonElement(raw).jsonObject
            root["responseContext"]?.jsonObject?.get("visitorData")?.jsonPrimitive?.contentOrNull
        }.onFailure { if (it is CancellationException) throw it }.getOrNull()

    companion object {
        const val WEB_REMIX_CLIENT_NAME = "WEB_REMIX"
        const val WEB_REMIX_CLIENT_ID = "67"
        const val WEB_REMIX_CLIENT_VERSION = "1.20261213.16.00"
        const val WEB_REMIX_OS_NAME = "Windows"
        const val WEB_REMIX_OS_VERSION = "10.0"
        const val WEB_REMIX_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/141.0.0.0 Safari/537.36"
        const val MUSIC_ORIGIN = "https://music.youtube.com"
        const val MUSIC_REFERER = "https://music.youtube.com/"
        private const val JSON_CONTENT_TYPE = "application/json"
        private const val SW_JS_DATA_URL = "https://www.youtube.com/sw.js_data"
        private const val VISITOR_ID_URL = "https://music.youtube.com/youtubei/v1/visitor_id?prettyPrint=false"
        private const val VISITOR_TTL_MS = 25 * 60 * 1000L
        private const val VISITOR_FETCH_TIMEOUT_MS = 2_500L
        private const val BOOTSTRAP_COOLDOWN_MS = 10_000L
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val VISITOR_DATA_REGEX = Regex("""Cg[A-Za-z0-9_%-]{40,}""")
        private val CONFIG_VISITOR_DATA = Regex(""""VISITOR_DATA"\s*:\s*"([^"]+)"""")
        private val CONFIG_CLIENT_VERSION = Regex(""""INNERTUBE_CLIENT_VERSION"\s*:\s*"([^"]+)"""")
    }
}
