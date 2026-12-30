@file:Suppress("ForbiddenImport", "ReturnCount", "TooGenericExceptionCaught", "MagicNumber")

package com.clibeats.data.provider.youtube

import com.clibeats.data.network.awaitText
import com.clibeats.data.provider.dto.UserLocale
import com.clibeats.di.NetworkModule
import com.clibeats.domain.model.StreamTier
import com.clibeats.util.DiagnosticLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.security.SecureRandom
import javax.inject.Inject
import javax.inject.Named
import javax.inject.Singleton

/**
 * Direct YouTube InnerTube `VISIONOS` stream resolver supporting both `VISIONOS 1.04` (NewPipe
 * v0.27.1 native profile) and `VISIONOS 0.1` (BitChord / InnerTubeX anonymous fallback profile).
 *
 * Resolves full-song HTTP 206 audio URLs past the 1 MiB CDN auth boundary in a single ~180 ms POST.
 */
@Singleton
class VisionOsStreamResolver
    @Inject
    constructor(
        @Named(NetworkModule.STREAM_RESOLVE_QUALIFIER) private val okHttpClient: OkHttpClient,
        private val json: Json,
    ) {
        enum class Profile(val id: String) {
            NATIVE_1_04("VISIONOS_1_04"),
            LEGACY_0_1("VISIONOS_0_1"),
        }

        private val warmScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private val visitorMutex = Mutex()
        private val random = SecureRandom()

        @Volatile
        private var cachedVisitorData: String? = null

        @Volatile
        private var visitorExpiresAtMs: Long = 0L

        init {
            warmScope.launch { runCatching { ensureVisitorData(forceRefresh = false) } }
        }

        data class ResolveResult(
            val stream: ExtractedStreamInfo?,
            val isBotCheck: Boolean = false,
            val reason: String? = null,
        )

        fun invalidateVisitorData() {
            cachedVisitorData = null
            visitorExpiresAtMs = 0L
        }

        /** Returns a cached or freshly bootstrapped YouTube `visitorData` token (preferring `sw.js_data`). */
        suspend fun freshVisitorData(): String? =
            withContext(Dispatchers.IO) {
                ensureVisitorData(forceRefresh = false)
            }

        suspend fun resolveStream(
            rawId: String,
            traceId: String,
            tier: StreamTier = StreamTier.HIGH,
            preferMp4Container: Boolean = false,
            profile: Profile = Profile.NATIVE_1_04,
        ): ExtractedStreamInfo? = resolveStreamDetailed(rawId, traceId, tier, preferMp4Container, profile).stream

        suspend fun resolveStreamDetailed(
            rawId: String,
            traceId: String,
            tier: StreamTier = StreamTier.HIGH,
            preferMp4Container: Boolean = false,
            profile: Profile = Profile.NATIVE_1_04,
        ): ResolveResult =
            withContext(Dispatchers.IO) {
                val first =
                    fetchPlayerStream(
                        rawId = rawId,
                        traceId = traceId,
                        tier = tier,
                        preferMp4Container = preferMp4Container,
                        profile = profile,
                        forceFreshVisitor = false,
                    )
                if (first.stream != null || !first.retryWithFreshVisitor) {
                    return@withContext ResolveResult(first.stream, first.isBotCheck, first.reason)
                }
                invalidateVisitorData()
                val second =
                    fetchPlayerStream(
                        rawId = rawId,
                        traceId = traceId,
                        tier = tier,
                        preferMp4Container = preferMp4Container,
                        profile = profile,
                        forceFreshVisitor = true,
                    )
                ResolveResult(second.stream, second.isBotCheck, second.reason)
            }

        @Suppress("LongParameterList")
        private suspend fun fetchPlayerStream(
            rawId: String,
            traceId: String,
            tier: StreamTier,
            preferMp4Container: Boolean,
            profile: Profile,
            forceFreshVisitor: Boolean,
        ): VisionOsAttempt {
            val visitorData = ensureVisitorData(forceRefresh = forceFreshVisitor) ?: return VisionOsAttempt(null, false)
            val ua = userAgentFor(profile)
            val cpn = randomToken(CPN_LENGTH)
            val tParam = randomToken(T_PARAM_LENGTH)
            val bodyJson = buildPlayerBody(rawId, cpn, visitorData, profile)

            DiagnosticLogger.logPlayerRequest(traceId, profile.id, rawId)
            val responseText =
                runCatching {
                    val req =
                        Request.Builder()
                            .url("$PLAYER_BASE_URL?t=$tParam&id=$rawId&prettyPrint=false")
                            .header("User-Agent", ua)
                            .apply {
                                if (profile == Profile.NATIVE_1_04) {
                                    header("X-Goog-Api-Format-Version", "2")
                                }
                            }
                            .post(bodyJson.toRequestBody(JSON_MEDIA_TYPE))
                            .build()
                    okHttpClient.newCall(req).awaitText()
                }.onFailure { if (it is CancellationException) throw it }.getOrNull()

            if (responseText.isNullOrBlank()) {
                DiagnosticLogger.logPlayerResponse(traceId, profile.id, "HTTP_ERROR")
                return VisionOsAttempt(null, false)
            }

            val root =
                runCatching { json.parseToJsonElement(responseText).jsonObject }.getOrNull()
                    ?: return VisionOsAttempt(null, false)
            val playability = root["playabilityStatus"]?.jsonObject
            val status = playability?.get("status")?.jsonPrimitive?.contentOrNull ?: "OK"
            val reason = playability?.get("reason")?.jsonPrimitive?.contentOrNull
            DiagnosticLogger.logPlayerResponse(traceId, profile.id, status)
            if (status == "LOGIN_REQUIRED") {
                return VisionOsAttempt(
                    stream = null,
                    retryWithFreshVisitor = !forceFreshVisitor,
                    isBotCheck = true,
                    reason = reason ?: "Sign in to confirm you're not a bot",
                )
            }
            if (status == "UNPLAYABLE" || status == "ERROR") {
                return VisionOsAttempt(null, retryWithFreshVisitor = false, reason = reason ?: status)
            }

            val streamingData = root["streamingData"] ?: return VisionOsAttempt(null, false)
            val extracted =
                StreamUrlDeobfuscator.extractAudioStream(
                    streamingData = streamingData,
                    traceId = traceId,
                    tier = tier,
                    preferMp4Container = preferMp4Container,
                )
            return VisionOsAttempt(extracted?.copy(userAgent = ua, clientId = profile.id), false)
        }

        private suspend fun ensureVisitorData(forceRefresh: Boolean): String? {
            val now = System.currentTimeMillis()
            val existing = cachedVisitorData
            if (!forceRefresh && !existing.isNullOrBlank() && now < visitorExpiresAtMs) {
                return existing
            }
            return visitorMutex.withLock {
                val again = cachedVisitorData
                if (!forceRefresh && !again.isNullOrBlank() && System.currentTimeMillis() < visitorExpiresAtMs) {
                    return@withLock again
                }
                // On a forced refresh (after LOGIN_REQUIRED), bootstrap from sw.js_data first so
                // we switch away from a bot-flagged /visitor_id token.
                val fetched =
                    if (forceRefresh) {
                        fetchVisitorDataFromSwJs() ?: fetchVisitorDataFromEndpoint()
                    } else {
                        fetchVisitorDataFromEndpoint() ?: fetchVisitorDataFromSwJs()
                    }
                if (!fetched.isNullOrBlank()) {
                    cachedVisitorData = fetched
                    visitorExpiresAtMs = System.currentTimeMillis() + VISITOR_TTL_MS
                }
                fetched
            }
        }

        private suspend fun fetchVisitorDataFromEndpoint(): String? =
            runCatching {
                val bodyJson =
                    buildJsonObject {
                        putJsonObject("context") {
                            put("client", buildClientObject(visitorData = null, profile = Profile.NATIVE_1_04))
                        }
                    }.toString()
                val req =
                    Request.Builder()
                        .url(VISITOR_ID_URL)
                        .header("User-Agent", currentUserAgent())
                        .header("X-Goog-Api-Format-Version", "2")
                        .post(bodyJson.toRequestBody(JSON_MEDIA_TYPE))
                        .build()
                val raw = okHttpClient.newCall(req).awaitText() ?: return@runCatching null
                val root = json.parseToJsonElement(raw).jsonObject
                root["responseContext"]?.jsonObject?.get("visitorData")?.jsonPrimitive?.contentOrNull
            }.onFailure { if (it is CancellationException) throw it }.getOrNull()

        private suspend fun fetchVisitorDataFromSwJs(): String? =
            runCatching {
                val req =
                    Request.Builder()
                        .url(SW_JS_DATA_URL)
                        .header("User-Agent", YouTubeMediaHeaders.WEB_USER_AGENT)
                        .get()
                        .build()
                val raw = okHttpClient.newCall(req).awaitText() ?: return@runCatching null
                VISITOR_DATA_REGEX.find(raw)?.value
            }.onFailure { if (it is CancellationException) throw it }.getOrNull()

        private fun buildPlayerBody(
            videoId: String,
            cpn: String,
            visitorData: String,
            profile: Profile,
        ): String =
            buildJsonObject {
                putJsonObject("context") {
                    put("client", buildClientObject(visitorData, profile))
                }
                put("videoId", videoId)
                put("cpn", cpn)
                put("contentCheckOk", true)
                put("racyCheckOk", true)
            }.toString()

        private fun buildClientObject(
            visitorData: String?,
            profile: Profile,
        ): JsonObject =
            buildJsonObject {
                put("clientName", CLIENT_NAME)
                if (profile == Profile.LEGACY_0_1) {
                    put("clientVersion", LEGACY_CLIENT_VERSION)
                    put("deviceMake", DEVICE_MAKE)
                    put("deviceModel", LEGACY_DEVICE_MODEL)
                    put("osName", OS_NAME)
                    put("osVersion", LEGACY_OS_VERSION)
                } else {
                    put("clientVersion", CLIENT_VERSION)
                    put("clientScreen", CLIENT_SCREEN)
                    put("platform", CLIENT_PLATFORM)
                    put("deviceMake", DEVICE_MAKE)
                    put("deviceModel", DEVICE_MODEL)
                    put("osName", OS_NAME)
                    put("osVersion", OS_VERSION)
                }
                put("hl", UserLocale.hl)
                put("gl", UserLocale.gl)
                if (!visitorData.isNullOrBlank()) {
                    put("visitorData", JsonPrimitive(visitorData))
                }
            }

        private fun userAgentFor(profile: Profile): String =
            when (profile) {
                Profile.NATIVE_1_04 -> currentUserAgent()
                Profile.LEGACY_0_1 -> YouTubeMediaHeaders.VISIONOS_LEGACY_USER_AGENT
            }

        private fun randomToken(length: Int): String =
            buildString(length) {
                repeat(length) {
                    append(TOKEN_ALPHABET[random.nextInt(TOKEN_ALPHABET.length)])
                }
            }

        private data class VisionOsAttempt(
            val stream: ExtractedStreamInfo?,
            val retryWithFreshVisitor: Boolean,
            val isBotCheck: Boolean = false,
            val reason: String? = null,
        )

        companion object {
            const val CLIENT_NAME = "VISIONOS"
            private const val CLIENT_VERSION = "1.04"
            private const val CLIENT_SCREEN = "WATCH"
            private const val CLIENT_PLATFORM = "MOBILE"
            private const val DEVICE_MAKE = "Apple"
            private const val DEVICE_MODEL = "RealityDevice17,1"
            private const val OS_NAME = "visionOS"
            private const val OS_VERSION = "26.6.0.23O770"
            private const val UA_OS_VERSION = "26_6_0"
            private const val LEGACY_CLIENT_VERSION = "0.1"
            private const val LEGACY_DEVICE_MODEL = "RealityDevice14,1"
            private const val LEGACY_OS_VERSION = "1.3.21O771"
            private const val VISITOR_ID_URL = "https://www.youtube.com/youtubei/v1/visitor_id?prettyPrint=false"
            private const val SW_JS_DATA_URL = "https://www.youtube.com/sw.js_data"
            private const val PLAYER_BASE_URL = "https://www.youtube.com/youtubei/v1/player"
            private const val VISITOR_TTL_MS = 25 * 60 * 1000L
            private const val CPN_LENGTH = 16
            private const val T_PARAM_LENGTH = 12
            private const val TOKEN_ALPHABET = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789-_"
            private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
            private val VISITOR_DATA_REGEX = Regex("""Cg[A-Za-z0-9_%-]{40,}""")

            fun currentUserAgent(): String =
                "com.google.ios.youtube/$CLIENT_VERSION " +
                    "($DEVICE_MODEL; U; CPU OS $UA_OS_VERSION like Mac OS X; ${UserLocale.hl}_${UserLocale.gl})"
        }
    }
