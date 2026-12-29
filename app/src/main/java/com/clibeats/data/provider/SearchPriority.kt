package com.clibeats.data.provider

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

internal object PlaylistMatching : AbstractCoroutineContextElement(Key) {
    object Key : CoroutineContext.Key<PlaylistMatching>
}

/** Only two automatic matches can occupy network slots. New matches wait for interactive searches. */
internal class SearchPriority {
    private val foreground = MutableStateFlow(0)
    private val background = Semaphore(2)

    @Volatile
    private var resumeAtMs = 0L

    suspend fun <T> run(request: suspend () -> T): T {
        if (currentCoroutineContext()[PlaylistMatching.Key] != null) {
            return background.withPermit {
                kotlinx.coroutines.delay((resumeAtMs - System.currentTimeMillis()).coerceAtLeast(0L))
                foreground.first { it == 0 }
                try {
                    request()
                } catch (http: retrofit2.HttpException) {
                    if (http.code() == java.net.HttpURLConnection.HTTP_FORBIDDEN || http.code() == RATE_LIMITED) {
                        resumeAtMs = System.currentTimeMillis() + COOLDOWN_MS
                    }
                    throw http
                }
            }
        }
        foreground.update { it + 1 }
        return try {
            request()
        } finally {
            foreground.update { it - 1 }
        }
    }

    private companion object {
        const val RATE_LIMITED = 429
        const val COOLDOWN_MS = 10_000L
    }
}
