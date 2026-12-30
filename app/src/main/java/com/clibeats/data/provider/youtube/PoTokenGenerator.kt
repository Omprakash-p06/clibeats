@file:Suppress(
    "ForbiddenImport",
    "ReturnCount",
    "MaxLineLength",
    "MagicNumber",
    "TooGenericExceptionCaught",
)

package com.clibeats.data.provider.youtube

import android.content.Context
import com.clibeats.di.NetworkModule
import com.clibeats.util.DiagnosticLogger
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import javax.inject.Inject
import javax.inject.Named
import javax.inject.Singleton

data class PoTokenResult(
    val poToken: String,
    val visitorData: String,
    val expiresAtMs: Long,
    /** Video-bound PO token appended as `&pot=` to web streaming URLs (falls back to [poToken]). */
    val streamingDataPoToken: String? = null,
)

/**
 * Mints real YouTube BotGuard PO tokens using a persistent offline [BotGuardWebViewMinter].
 *
 * - Keeps ONE loaded BotGuard minter per session (`dataSyncId` when signed in, `visitorData`
 *   when anonymous), so the ~700 ms VM bootstrap happens at most once every ~12 hours and each
 *   subsequent track mints its video-bound token in <50 ms.
 * - Enforces a failure cooldown ([FAILURE_COOLDOWN_MS]) so a network outage or broken WebView
 *   never causes repeated 10-second WebView stalls across playback retries.
 */
@Singleton
class PoTokenGenerator internal constructor(
    private val createMinter: suspend () -> PoTokenMinter,
    private val clockMs: () -> Long = System::currentTimeMillis,
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        @Named(NetworkModule.STREAM_RESOLVE_QUALIFIER) okHttpClient: OkHttpClient,
    ) : this(
        createMinter = { BotGuardWebViewMinter.create(context, okHttpClient) },
        clockMs = System::currentTimeMillis,
    )

    private val generationMutex = Mutex()

    @Volatile
    private var webViewBroken = false

    @Volatile
    private var cooldownUntilMs = 0L

    private var activeMinter: PoTokenMinter? = null
    private var activeSessionId: String? = null
    private var cachedSessionPot: String? = null
    private var sessionPotExpiresAtMs: Long = 0L

    suspend fun getPoToken(
        traceId: String,
        videoOrVisitorHint: String? = null,
        sessionId: String? = null,
        visitorData: String? = null,
    ): PoTokenResult? {
        val now = clockMs()
        if (webViewBroken || now < cooldownUntilMs) return null

        val effectiveVisitor = visitorData?.takeIf { it.isNotBlank() } ?: ""
        val effectiveSession =
            sessionId?.takeIf { it.isNotBlank() }
                ?: effectiveVisitor.takeIf { it.isNotBlank() }
                ?: videoOrVisitorHint?.takeIf { it.isNotBlank() }
                ?: return null
        val contentId = videoOrVisitorHint?.takeIf { it.isNotBlank() } ?: effectiveSession

        DiagnosticLogger.logPoTokenStarted(traceId)
        return try {
            val result =
                withTimeout(OVERALL_TIMEOUT_MS) {
                    mintTokens(
                        sessionId = effectiveSession,
                        contentId = contentId,
                        visitorData = effectiveVisitor,
                        forceRecreate = false,
                    )
                }
            DiagnosticLogger.logPoTokenSuccess(traceId)
            result
        } catch (e: TimeoutCancellationException) {
            cooldownUntilMs = clockMs() + FAILURE_COOLDOWN_MS
            clearMinter()
            DiagnosticLogger.logError(traceId, "PO_TOKEN_FAILED", e.message ?: "BotGuard PO token timed out")
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: BadWebViewException) {
            webViewBroken = true
            clearMinter()
            DiagnosticLogger.logError(traceId, "PO_TOKEN_FAILED", "WebView unavailable: ${e.message}")
            null
        } catch (e: Exception) {
            cooldownUntilMs = clockMs() + FAILURE_COOLDOWN_MS
            DiagnosticLogger.logError(
                traceId,
                "PO_TOKEN_FAILED",
                e.message ?: "Failed to generate PO token via BotGuard",
            )
            null
        }
    }

    private suspend fun mintTokens(
        sessionId: String,
        contentId: String,
        visitorData: String,
        forceRecreate: Boolean,
    ): PoTokenResult {
        val (minter, sessionPot, recreated) = acquireSessionMinter(sessionId, forceRecreate)
        val streamingPot =
            if (contentId == sessionId) {
                sessionPot
            } else {
                mintContentToken(minter, contentId, recreated)
                    ?: return mintTokens(sessionId, contentId, visitorData, forceRecreate = true)
            }
        return PoTokenResult(
            poToken = sessionPot,
            visitorData = visitorData,
            expiresAtMs = sessionPotExpiresAtMs,
            streamingDataPoToken = streamingPot,
        )
    }

    private suspend fun acquireSessionMinter(
        sessionId: String,
        forceRecreate: Boolean,
    ): Triple<PoTokenMinter, String, Boolean> =
        generationMutex.withLock {
            val now = clockMs()
            val existing = activeMinter
            val needsMinter = forceRecreate || existing == null || existing.isExpired || existing.isDead
            val targetMinter =
                if (needsMinter) {
                    resetActiveMinterLocked()
                    createMinter().also { activeMinter = it }
                } else {
                    existing!!
                }
            val playerPot =
                cachedValidSessionPotLocked(needsMinter, sessionId, now)
                    ?: mintSessionPotLocked(targetMinter, sessionId, closeOnFailure = needsMinter)
            Triple(targetMinter, playerPot, needsMinter)
        }

    private fun resetActiveMinterLocked() {
        runCatching { activeMinter?.close() }
        activeMinter = null
        activeSessionId = null
        cachedSessionPot = null
        sessionPotExpiresAtMs = 0L
    }

    private fun cachedValidSessionPotLocked(
        needsMinter: Boolean,
        sessionId: String,
        now: Long,
    ): String? =
        if (!needsMinter && activeSessionId == sessionId && sessionPotExpiresAtMs > now) {
            cachedSessionPot?.takeIf { it.isNotBlank() }
        } else {
            null
        }

    private suspend fun mintSessionPotLocked(
        minter: PoTokenMinter,
        sessionId: String,
        closeOnFailure: Boolean,
    ): String =
        try {
            minter.generatePoToken(sessionId).also { minted ->
                activeSessionId = sessionId
                cachedSessionPot = minted
                sessionPotExpiresAtMs = clockMs() + SESSION_TOKEN_TTL_MS
            }
        } catch (t: Throwable) {
            if (closeOnFailure) {
                runCatching { minter.close() }
                activeMinter = null
            }
            throw t
        }

    private suspend fun mintContentToken(
        minter: PoTokenMinter,
        contentId: String,
        alreadyRecreated: Boolean,
    ): String? =
        try {
            minter.generatePoToken(contentId)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            if (alreadyRecreated) throw t
            null
        }

    private suspend fun clearMinter() {
        generationMutex.withLock {
            runCatching { activeMinter?.close() }
            activeMinter = null
            activeSessionId = null
            cachedSessionPot = null
            sessionPotExpiresAtMs = 0L
        }
    }

    fun invalidate() {
        cooldownUntilMs = 0L
        activeSessionId = null
        cachedSessionPot = null
        sessionPotExpiresAtMs = 0L
    }

    companion object {
        private const val OVERALL_TIMEOUT_MS = 8_000L
        private const val SESSION_TOKEN_TTL_MS = 6 * 60 * 60 * 1000L
        internal const val FAILURE_COOLDOWN_MS = 60_000L
    }
}
