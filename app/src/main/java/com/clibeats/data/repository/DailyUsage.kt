package com.clibeats.data.repository

import android.content.Context
import com.clibeats.BuildConfig
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.time.LocalDate
import java.time.ZoneOffset
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class DailyUsage
    @Inject
    constructor(
        @ApplicationContext context: Context,
    ) {
        private val prefs = context.getSharedPreferences("daily_usage", Context.MODE_PRIVATE)
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private val client by lazy {
            OkHttpClient.Builder().followRedirects(false).retryOnConnectionFailure(false).build()
        }

        var enabled: Boolean
            get() = BuildConfig.USAGE_URL.isNotEmpty() && prefs.getBoolean("enabled", false)
            set(value) = prefs.edit().putBoolean("enabled", value).apply()

        @Synchronized
        private fun claim(): Boolean {
            val day = LocalDate.now(ZoneOffset.UTC).toEpochDay()
            if (!enabled || prefs.getLong("day", -1) >= day) return false
            return prefs.edit().putLong("day", day).commit()
        }

        fun onPlay() {
            if (BuildConfig.USAGE_URL.isEmpty()) return
            scope.launch {
                if (!claim()) return@launch
                val request =
                    Request.Builder()
                        .url(BuildConfig.USAGE_URL + "/active")
                        .header("User-Agent", "CLIBeats")
                        .post(byteArrayOf().toRequestBody())
                        .build()
                try {
                    if (enabled) client.newCall(request).execute().close()
                } catch (_: IOException) {
                    // Never retry or interrupt playback.
                }
            }
        }
    }
