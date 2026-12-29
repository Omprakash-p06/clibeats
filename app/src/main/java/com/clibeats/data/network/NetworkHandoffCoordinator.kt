@file:Suppress("ForbiddenImport", "LongParameterList")

package com.clibeats.data.network

import com.clibeats.data.provider.api.InnerTubeSessionManager
import com.clibeats.data.provider.youtube.StreamCacheManager
import com.clibeats.data.provider.youtube.VisionOsStreamResolver
import com.clibeats.di.NetworkModule
import com.clibeats.util.DiagnosticLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Named
import javax.inject.Singleton

/**
 * Coordinates clean runtime recovery whenever Android validates a new default network
 * (e.g. Mobile -> Wi-Fi, Wi-Fi -> Mobile, Wi-Fi A -> Wi-Fi B, or Offline -> Online).
 *
 * Only evicts IDLE pooled sockets (`ConnectionPool.evictAll()` leaves active healthy streams
 * untouched), drops IP-bound signed stream URLs (preserving cached audio bytes in SimpleCache),
 * and resets stale InnerTube session state so subsequent search and streaming calls immediately
 * use the newly validated network without requiring an app restart.
 */
@Singleton
class NetworkHandoffCoordinator
    @Inject
    constructor(
        private val networkMonitor: NetworkMonitor,
        private val defaultClient: OkHttpClient,
        @Named(NetworkModule.INNERTUBE_OKHTTP_QUALIFIER) private val innerTubeClient: OkHttpClient,
        @Named(NetworkModule.MEDIA_STREAMING_QUALIFIER) private val streamingClient: OkHttpClient,
        @Named(NetworkModule.STREAM_RESOLVE_QUALIFIER) private val resolveClient: OkHttpClient,
        private val innerTubeSessionManager: InnerTubeSessionManager,
        private val streamCacheManager: StreamCacheManager,
        private val visionOsStreamResolver: VisionOsStreamResolver,
        private val streamQualityPolicy: StreamQualityPolicy,
    ) {
        private val started = AtomicBoolean(false)
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        fun start() {
            if (!started.compareAndSet(false, true)) return
            scope.launch {
                networkMonitor.connections.drop(1).collect { generation ->
                    handleNetworkTransition(generation)
                }
            }
        }

        internal fun handleNetworkTransition(generation: Long) {
            DiagnosticLogger.logRecovery("NETWORK_HANDOFF", "generation=$generation")
            // Evict idle sockets only; healthy active streams are never interrupted.
            runCatching { defaultClient.connectionPool.evictAll() }
            runCatching { innerTubeClient.connectionPool.evictAll() }
            runCatching { streamingClient.connectionPool.evictAll() }
            runCatching { resolveClient.connectionPool.evictAll() }

            // Refresh session and IP-locked googlevideo URLs while preserving SimpleCache audio bytes.
            innerTubeSessionManager.invalidateSessionAndConnections("handoff:$generation")
            streamCacheManager.clear()
            visionOsStreamResolver.invalidateVisitorData()
            streamQualityPolicy.resetObservedThroughput()
        }
    }
