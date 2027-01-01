package com.clibeats.data.repository

import android.content.Context
import android.content.SharedPreferences
import com.clibeats.BuildConfig
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class DailyUsage
    internal constructor(
        private val prefs: SharedPreferences,
        private val endpointUrl: String,
        private val nowMs: () -> Long,
        private val epochDay: () -> Long,
        private val clientProvider: () -> OkHttpClient,
    ) {
        @Inject
        constructor(
            @ApplicationContext context: Context,
        ) : this(
            prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE),
            endpointUrl = BuildConfig.USAGE_URL,
            nowMs = { System.currentTimeMillis() },
            epochDay = { LocalDate.now(ZoneOffset.UTC).toEpochDay() },
            clientProvider = { defaultClient },
        )

        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private val inFlight = AtomicBoolean(false)

        val isAvailable: Boolean get() = endpointUrl.isNotEmpty()

        private val _enabledFlow = MutableStateFlow(readEnabled())
        val enabledFlow: StateFlow<Boolean> = _enabledFlow.asStateFlow()

        private val _shouldPrompt = MutableStateFlow(computeShouldPrompt())
        val shouldPrompt: StateFlow<Boolean> = _shouldPrompt.asStateFlow()

        var enabled: Boolean
            get() = readEnabled()
            set(value) {
                val editor = prefs.edit().putBoolean(KEY_ENABLED, value)
                if (value) {
                    editor.putBoolean(KEY_PROMPT_NEVER, true).remove(KEY_PROMPT_NEXT_AT)
                }
                editor.apply()
                _enabledFlow.value = isAvailable && value
                _shouldPrompt.value = computeShouldPrompt()
            }

        private fun readEnabled(): Boolean = isAvailable && prefs.getBoolean(KEY_ENABLED, false)

        private fun computeShouldPrompt(): Boolean =
            isAvailable &&
                !readEnabled() &&
                !prefs.getBoolean(KEY_PROMPT_NEVER, false) &&
                nowMs() >= prefs.getLong(KEY_PROMPT_NEXT_AT, 0L)

        fun refreshPromptState() {
            _shouldPrompt.value = computeShouldPrompt()
        }

        /** User accepted sharing in the consent dialog. */
        fun acceptFromPrompt() {
            enabled = true
        }

        /** User chose "Ask me later": hide prompt for 3 days. */
        fun askLaterFromPrompt() {
            val nextAt = nowMs() + ASK_LATER_INTERVAL_MS
            prefs.edit()
                .putLong(KEY_PROMPT_NEXT_AT, nextAt)
                .apply()
            _shouldPrompt.value = false
        }

        /** User chose "Never": disable sharing and never show the prompt again. */
        fun declineForeverFromPrompt() {
            prefs.edit()
                .putBoolean(KEY_ENABLED, false)
                .putBoolean(KEY_PROMPT_NEVER, true)
                .remove(KEY_PROMPT_NEXT_AT)
                .apply()
            _enabledFlow.value = false
            _shouldPrompt.value = false
        }

        fun onPlay() {
            if (!isAvailable || !readEnabled()) return
            scope.launch { sendIfDue() }
        }

        @Suppress("TooGenericExceptionCaught", "ReturnCount")
        internal fun sendIfDue(): Boolean {
            if (!isAvailable || !readEnabled()) return false
            val day = epochDay()
            if (prefs.getLong(KEY_DAY, -1L) >= day) return false
            if (!inFlight.compareAndSet(false, true)) return false
            return try {
                if (!readEnabled() || prefs.getLong(KEY_DAY, -1L) >= day) return false
                val request =
                    Request.Builder()
                        .url("$endpointUrl/active")
                        .header("User-Agent", "CLIBeats")
                        .post(byteArrayOf().toRequestBody())
                        .build()
                val ok =
                    clientProvider().newCall(request).execute().use { response ->
                        response.isSuccessful
                    }
                if (ok) {
                    prefs.edit().putLong(KEY_DAY, day).commit()
                }
                ok
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Never interrupt playback or crash on offline/firewall errors; retry on a later play.
                false
            } finally {
                inFlight.set(false)
            }
        }

        companion object {
            private const val PREFS_NAME = "daily_usage"
            private const val KEY_ENABLED = "enabled"
            private const val KEY_DAY = "day"
            private const val KEY_PROMPT_NEVER = "prompt_never"
            private const val KEY_PROMPT_NEXT_AT = "prompt_next_at"
            private const val TIMEOUT_SECONDS = 5L
            const val ASK_LATER_INTERVAL_MS = 3L * 24 * 60 * 60 * 1000L

            private val defaultClient: OkHttpClient by lazy {
                OkHttpClient.Builder()
                    .connectTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
                    .readTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
                    .writeTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
                    .followRedirects(false)
                    .retryOnConnectionFailure(false)
                    .build()
            }
        }
    }
