@file:Suppress("ForbiddenImport")

package com.clibeats.data.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import com.clibeats.data.preferences.AppPreferences
import com.clibeats.domain.model.StreamTier
import com.clibeats.domain.model.streamTierFor
import com.clibeats.playback.TrackUriResolver
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/** Picks the stream tier for the song about to play, from the network in use and Settings → Streaming quality. */
@Singleton
class StreamQualityPolicy
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
        private val appPreferences: AppPreferences,
    ) {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        @Volatile
        private var activeTier: StreamTier = StreamTier.HIGH

        @Volatile
        private var cachedBatterySaver: Boolean = false

        @Volatile
        private var cachedWifi: com.clibeats.domain.model.StreamQualityChoice =
            com.clibeats.domain.model.StreamQualityChoice.HIGH

        @Volatile
        private var cachedMobile: com.clibeats.domain.model.StreamQualityChoice =
            com.clibeats.domain.model.StreamQualityChoice.HIGH

        @Volatile
        private var prefsInitialized: Boolean = false

        @Volatile
        private var observedThroughputKbps: Int? = null

        val isBatterySaver: Boolean
            get() = cachedBatterySaver

        // Cellular plans can advertise NOT_METERED. They should still use the mobile
        // quality preference and leave bandwidth to the current song.
        fun canPrebuffer(): Boolean {
            val manager = context.getSystemService(ConnectivityManager::class.java) ?: return false
            val caps = runCatching { manager.getNetworkCapabilities(manager.activeNetwork) }.getOrNull()
            return caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) &&
                !caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
        }

        /** Records measured streaming throughput (smoothed EMA) so Auto does not blindly trust link speed. */
        fun recordChunkThroughput(
            bytes: Long,
            elapsedMs: Long,
        ) {
            if (bytes <= 0L || elapsedMs <= 0L) return
            val sampleKbps = ((bytes * BITS_PER_BYTE) / elapsedMs).toInt().coerceAtLeast(1)
            val prev = observedThroughputKbps
            observedThroughputKbps =
                if (prev == null) {
                    sampleKbps
                } else {
                    ((prev * EMA_PREV_WEIGHT + sampleKbps * EMA_NEW_WEIGHT) / EMA_TOTAL_WEIGHT).coerceAtLeast(1)
                }
        }

        /** Clears previous-network throughput measurements on validated network handoff. */
        fun resetObservedThroughput() {
            observedThroughputKbps = null
        }

        init {
            scope.launch {
                combine(
                    appPreferences.batterySaver,
                    appPreferences.wifiStreamQuality,
                    appPreferences.mobileStreamQuality,
                ) { batterySaver, wifi, mobile -> Triple(batterySaver, wifi, mobile) }
                    .collect { (batterySaver, wifi, mobile) ->
                        cachedBatterySaver = batterySaver
                        cachedWifi = wifi
                        cachedMobile = mobile
                        prefsInitialized = true
                        activeTier = computeTier(batterySaver, wifi, mobile)
                    }
            }
        }

        suspend fun tierNow(): StreamTier {
            val tier =
                if (prefsInitialized) {
                    computeTier(cachedBatterySaver, cachedWifi, cachedMobile)
                } else {
                    computeTier(
                        batterySaver = appPreferences.batterySaver.first(),
                        wifi = appPreferences.wifiStreamQuality.first(),
                        mobile = appPreferences.mobileStreamQuality.first(),
                    )
                }
            activeTier = tier
            return tier
        }

        /**
         * Canonical SimpleCache key for [uri] scoped to the active [StreamTier], so turning Battery Saver
         * or Low quality off never replays a cached 47 kbps stream when High quality is expected.
         */
        fun cacheKey(
            uri: Uri,
            tier: StreamTier = activeTier,
        ): String {
            val base =
                if (uri.scheme == TrackUriResolver.SCHEME) {
                    val p = uri.getQueryParameter("p").orEmpty()
                    val id = uri.getQueryParameter("id").orEmpty()
                    "${TrackUriResolver.SCHEME}://track?p=$p&id=$id"
                } else {
                    uri.toString()
                }
            return when (tier) {
                StreamTier.HIGH -> base
                StreamTier.MEDIUM -> "$base#medium"
                StreamTier.LOW -> "$base#low"
            }
        }

        private fun computeTier(
            batterySaver: Boolean,
            wifi: com.clibeats.domain.model.StreamQualityChoice,
            mobile: com.clibeats.domain.model.StreamQualityChoice,
        ): StreamTier {
            if (batterySaver) return StreamTier.LOW
            val manager = context.getSystemService(ConnectivityManager::class.java)
            val caps = runCatching { manager?.getNetworkCapabilities(manager.activeNetwork) }.getOrNull()
            val unmetered =
                caps != null && !caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) &&
                    (
                        caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ||
                            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
                    )
            val dataSaver =
                runCatching {
                    manager?.restrictBackgroundStatus == ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED
                }.getOrDefault(false)
            return streamTierFor(
                unmetered = unmetered,
                wifi = wifi,
                mobile = mobile,
                dataSaver = dataSaver,
                downstreamKbps = caps?.linkDownstreamBandwidthKbps,
                observedThroughputKbps = observedThroughputKbps,
            )
        }

        private companion object {
            const val BITS_PER_BYTE = 8L
            const val EMA_PREV_WEIGHT = 7
            const val EMA_NEW_WEIGHT = 3
            const val EMA_TOTAL_WEIGHT = 10
        }
    }
