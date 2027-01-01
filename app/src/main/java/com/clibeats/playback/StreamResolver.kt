@file:Suppress("ForbiddenImport", "TooManyFunctions")

package com.clibeats.playback

import com.clibeats.data.cache.MediaCaches
import com.clibeats.data.network.NetworkMonitor
import com.clibeats.data.network.StreamQualityPolicy
import com.clibeats.data.provider.YouTubeMusicProvider
import com.clibeats.data.provider.youtube.PoTokenGenerator
import com.clibeats.data.provider.youtube.VisionOsStreamResolver
import com.clibeats.domain.model.PlaybackException
import com.clibeats.domain.model.StreamTier
import com.clibeats.domain.model.Track
import com.clibeats.domain.provider.ProviderRegistry
import com.clibeats.domain.provider.ProviderResult
import com.clibeats.util.DiagnosticLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class StreamResolver
    @Inject
    constructor(
        private val providerRegistry: ProviderRegistry,
        private val mediaCaches: dagger.Lazy<MediaCaches>,
        private val poTokenGenerator: PoTokenGenerator? = null,
        private val networkMonitor: NetworkMonitor? = null,
        private val streamQualityPolicy: StreamQualityPolicy? = null,
        private val streamPrebufferer: StreamPrebufferer? = null,
    ) {
        private val warmSemaphore = Semaphore(MAX_PARALLEL_WARMUPS)
        private val inFlight = ConcurrentHashMap<String, CompletableDeferred<Track>>()

        /** True while a single-flight remote stream lookup for [trackId] is currently running. */
        fun isResolving(trackId: String): Boolean = inFlight.keys.any { it.contains(":$trackId:") }

        suspend fun resolve(
            track: Track,
            traceId: String = DiagnosticLogger.generateTraceId(),
            forceRefresh: Boolean = false,
        ): Track = resolveInternal(track, traceId, forceRefresh, forDownload = false, tier = null)

        internal suspend fun resolveAtTier(
            track: Track,
            tier: StreamTier?,
        ): Track {
            if (tier == null) return resolve(track)
            return resolveInternal(track, DiagnosticLogger.generateTraceId(), false, false, tier)
        }

        /** The stream for a download: always the best quality (Opus at the highest bitrate), even with Data saver. */
        suspend fun resolveForDownload(
            track: Track,
            traceId: String = DiagnosticLogger.generateTraceId(),
            forceRefresh: Boolean = false,
        ): Track = resolveInternal(track, traceId, forceRefresh, forDownload = true, tier = null)

        @Suppress("ReturnCount", "TooGenericExceptionCaught")
        private suspend fun resolveInternal(
            track: Track,
            traceId: String,
            forceRefresh: Boolean,
            forDownload: Boolean,
            tier: StreamTier?,
        ): Track {
            val existing = track.streamUrl
            if (!forceRefresh && !existing.isNullOrBlank() && !isStreamExpired(existing)) {
                return track
            }

            // Coalesce concurrent requests for the same track (e.g. user taps while warmTracks is mid-flight)
            // so ExoPlayer awaits the already-running InnerTube request instead of starting a duplicate POST.
            val dedupeKey = if (!forceRefresh && !forDownload) "${track.providerId}:${track.id}:$tier" else null
            if (dedupeKey != null) {
                val created = CompletableDeferred<Track>()
                val active = inFlight.putIfAbsent(dedupeKey, created)
                if (active != null) return awaitShared(active, dedupeKey, track, traceId, tier)
                return try {
                    val resolved = resolveUncoalesced(track, traceId, false, false, tier)
                    created.complete(resolved)
                    resolved
                } catch (t: Throwable) {
                    created.completeExceptionally(t)
                    throw t
                } finally {
                    inFlight.remove(dedupeKey, created)
                }
            }
            return resolveUncoalesced(track, traceId, forceRefresh, forDownload, tier)
        }

        private suspend fun awaitShared(
            active: CompletableDeferred<Track>,
            key: String,
            track: Track,
            traceId: String,
            tier: StreamTier?,
        ): Track =
            try {
                track.copy(streamUrl = active.await().streamUrl)
            } catch (cancelled: CancellationException) {
                // The screen that started warming may have closed while playback was waiting.
                currentCoroutineContext().ensureActive()
                if (!active.isCancelled) throw cancelled
                inFlight.remove(key, active)
                resolveInternal(track, traceId, false, false, tier)
            }

        @Suppress("ReturnCount")
        private suspend fun resolveUncoalesced(
            track: Track,
            traceId: String,
            forceRefresh: Boolean,
            forDownload: Boolean,
            tier: StreamTier?,
        ): Track {
            val provider =
                providerRegistry.getProvider(track.providerId)
                    ?: providerRegistry.defaultProvider()
            if (forceRefresh) (provider as? YouTubeMusicProvider)?.invalidateCache(track.id)

            val result =
                if (forDownload) {
                    provider.streamForDownload(track.id)
                } else if (tier != null && provider is YouTubeMusicProvider) {
                    provider.streamAtTier(track.id, tier)
                } else {
                    provider.stream(track.id)
                }
            return when (result) {
                is ProviderResult.Success -> {
                    track.copy(streamUrl = result.data)
                }
                is ProviderResult.Error -> {
                    // Never multiply an IP bot-check block into 3 more search + stream walks.
                    if (result.cause !is PlaybackException.BotCheckFailed && !forDownload && track.title.isNotBlank()) {
                        resolveFallbackByMetadata(track)?.let { fallbackUrl ->
                            return track.copy(streamUrl = fallbackUrl)
                        }
                    }
                    throw buildResolutionFailure(traceId, result)
                }
                else -> {
                    val msg = "Provider result is loading or unhandled"
                    DiagnosticLogger.logError(traceId, "STREAM_RESOLUTION_FAILED", msg)
                    throw PlaybackException.StreamResolutionFailed(msg)
                }
            }
        }

        private fun buildResolutionFailure(
            traceId: String,
            result: ProviderResult.Error,
        ): PlaybackException =
            if (result.cause is PlaybackException.BotCheckFailed) {
                DiagnosticLogger.logError(traceId, "BOT_CHECK_FAILED", result.message)
                PlaybackException.BotCheckFailed(result.message, result.cause)
            } else {
                DiagnosticLogger.logError(traceId, "STREAM_RESOLUTION_FAILED", result.message)
                PlaybackException.StreamResolutionFailed(result.message, result.cause)
            }

        /**
         * Matches a deleted local/downloaded song to its playable online YouTube Music equivalent
         * using [com.clibeats.data.importer.TrackMatcher] (title, artist, album, and duration).
         * Returns the matched online [Track] (with clean YouTube ID, artwork, and metadata) or null.
         */
        @Suppress("ReturnCount")
        suspend fun resolveOnlineEquivalent(track: Track): Track? {
            val cleanTitle = track.title.trim()
            if (cleanTitle.isBlank() || networkMonitor?.isOnline?.value == false) return null
            val yt = providerRegistry.getProvider(YOUTUBE_PROVIDER_ID) ?: return null
            val cleanArtist = cleanPlaceholderTag(track.artist, "Unknown Artist")
            val cleanAlbum = cleanPlaceholderTag(track.album, "Unknown Album")
            val query = listOf(cleanTitle, cleanArtist).filter(String::isNotBlank).joinToString(" ")
            val candidates =
                (runCatching { yt.search(query, FALLBACK_SEARCH_LIMIT) }.getOrNull() as? ProviderResult.Success)
                    ?.data
                    .orEmpty()
                    .filter { it.id != track.id && it.providerId != LOCAL_PROVIDER_ID }
            if (candidates.isEmpty()) return null

            val ordered = rankOnlineCandidates(cleanTitle, cleanArtist, cleanAlbum, track.durationMs, candidates)
            for (candidate in ordered.take(MAX_FALLBACK_CANDIDATES)) {
                val stream = runCatching { yt.stream(candidate.id) }.getOrNull()
                if (stream is ProviderResult.Success && stream.data.isNotBlank()) {
                    return candidate.copy(streamUrl = null)
                }
                if (stream is ProviderResult.Error && stream.cause is PlaybackException.BotCheckFailed) break
            }
            return null
        }

        private fun cleanPlaceholderTag(
            value: String,
            placeholder: String,
        ): String = value.trim().takeUnless { it.isBlank() || it.equals(placeholder, ignoreCase = true) }.orEmpty()

        private fun rankOnlineCandidates(
            title: String,
            artist: String,
            album: String,
            durationMs: Long,
            candidates: List<Track>,
        ): List<Track> {
            val querySong =
                com.clibeats.data.importer.SpotifySong(
                    title = title,
                    artists = artist.split(",").map(String::trim).filter(String::isNotEmpty),
                    album = album,
                    durationMs = durationMs,
                )
            val best =
                com.clibeats.data.importer.TrackMatcher.pick(querySong, candidates, allowClosest = false)
                    ?: com.clibeats.data.importer.TrackMatcher.pick(querySong, candidates, allowClosest = true)
            return buildList {
                if (best != null) add(best)
                candidates.forEach { if (it.id != best?.id) add(it) }
            }
        }

        /**
         * Ultimate fallback when a track's original ID or local file fails to open: searches
         * YouTube Music by `"<title> <artist>"` and resolves an alternate playable stream so
         * previously played or saved songs don't get skipped.
         */
        @Suppress("ReturnCount")
        suspend fun resolveFallbackByMetadata(track: Track): String? {
            val matched = resolveOnlineEquivalent(track) ?: return null
            val yt = providerRegistry.getProvider(YOUTUBE_PROVIDER_ID) ?: return null
            val stream = runCatching { yt.stream(matched.id) }.getOrNull()
            return (stream as? ProviderResult.Success)?.data?.takeIf { it.isNotBlank() }
        }

        fun knownBitrateKbps(
            track: Track,
            durationMs: Long = 0L,
        ): Int? {
            val uri = TrackUriResolver.placeholderUri(track)
            val key = streamQualityPolicy?.cacheKey(uri) ?: uri.toString()
            return mediaCaches.get().cachedBitrateKbps(key, durationMs)
        }

        internal fun rememberPlaybackBitrate(
            track: Track,
            streamUrl: String,
            tier: StreamTier? = null,
        ): Boolean {
            val yt = providerRegistry.getProvider(track.providerId) as? YouTubeMusicProvider
            val bitrate = yt?.cachedBitrateKbps(track.id, streamUrl)
            val uri = TrackUriResolver.placeholderUri(track)
            val key = if (tier == null) streamQualityPolicy?.cacheKey(uri) else streamQualityPolicy?.cacheKey(uri, tier)
            val itag = android.net.Uri.parse(streamUrl).getQueryParameter("itag")?.toLongOrNull()
            return mediaCaches.get().rememberBitrate(key ?: uri.toString(), bitrate, itag)
        }

        internal fun userAgentFor(
            track: Track,
            streamUrl: String,
        ): String {
            val yt = providerRegistry.getProvider(track.providerId) as? YouTubeMusicProvider
            return yt?.cachedUserAgent(track.id, streamUrl) ?: VisionOsStreamResolver.currentUserAgent()
        }

        internal fun mediaHeadersFor(
            track: Track,
            streamUrl: String,
        ): Map<String, String> {
            val yt = providerRegistry.getProvider(track.providerId) as? YouTubeMusicProvider
            return yt?.mediaHeadersFor(track.id, streamUrl)
                ?: com.clibeats.data.provider.youtube.YouTubeMediaHeaders.headersFor(streamUrl)
        }

        fun onPlaybackRefused(
            url: String,
            responseCode: Int,
        ) {
            (providerRegistry.getProvider(YOUTUBE_PROVIDER_ID) as? YouTubeMusicProvider)
                ?.onPlaybackRefused(url, responseCode)
        }

        internal fun cancelPrebuffer(trackId: String) {
            streamPrebufferer?.cancelFor(trackId)
        }

        internal fun cancelAllPrebuffers() {
            streamPrebufferer?.cancelAll()
        }

        internal suspend fun evictFailedStream(id: String) {
            withContext(Dispatchers.IO) { runCatching { mediaCaches.get().evictTrackStream(id) } }
        }

        fun preferFallback(
            providerId: String,
            trackId: String,
        ) {
            (providerRegistry.getProvider(providerId) as? YouTubeMusicProvider)?.preferFallback(trackId)
        }

        /** Drops any cached URL so the next resolve hits the provider (used after HTTP 403). */
        fun invalidate(
            providerId: String,
            trackId: String,
        ) {
            (providerRegistry.getProvider(providerId) as? YouTubeMusicProvider)?.invalidateCache(trackId)
            // A 403 usually means the PO token went stale too; force a fresh one on the retry.
            if (providerId == YOUTUBE_PROVIDER_ID) poTokenGenerator?.invalidate()
        }

        /** Drops cached URL and tries PRIMARY's alternate MP4/AAC container (~200ms) before slow NewPipe. */
        fun preferAlternateFormat(
            providerId: String,
            trackId: String,
        ) {
            (providerRegistry.getProvider(providerId) as? YouTubeMusicProvider)?.preferAlternateFormat(trackId)
        }

        /**
         * Pre-resolves up to [count] upcoming tracks in the background so tapping a visible result
         * skips the InnerTube round trip, and pre-buffers the first ~96 KB of the top [prebufferCount]
         * tracks directly into [MediaCaches.songCache] for sub-200 ms start and warm CDN TLS/HTTP2.
         */
        suspend fun warmTracks(
            tracks: List<Track>,
            count: Int = DEFAULT_WARM_COUNT,
            prebufferCount: Int = DEFAULT_PREBUFFER_COUNT,
        ) {
            if (networkMonitor?.isOnline?.value == false) return
            val safeCount = count.coerceAtMost(MAX_WARM_TRACKS)
            val safePrebuffer = prebufferCount.coerceAtMost(MAX_WARM_PREBUFFER)
            coroutineScope {
                tracks
                    .asSequence()
                    .filter { track ->
                        track.providerId != LOCAL_PROVIDER_ID &&
                            (track.streamUrl.isNullOrBlank() || isStreamExpired(track.streamUrl))
                    }.distinctBy { it.id }
                    .take(safeCount)
                    .forEachIndexed { index, track ->
                        launch {
                            warmSemaphore.withPermit {
                                val tier = streamQualityPolicy?.tierNow()
                                val resolved =
                                    runCatching { resolveAtTier(track, tier) }.getOrNull()
                                        ?: return@withPermit
                                val url = resolved.streamUrl ?: return@withPermit
                                if (index < safePrebuffer && tier != null) {
                                    if (!rememberPlaybackBitrate(track, url, tier)) return@withPermit
                                    val ua = userAgentFor(track, url)
                                    runCatching { streamPrebufferer?.prebufferHead(track, url, ua, tier) }
                                }
                            }
                        }
                    }
            }
        }

        companion object {
            private const val EXPIRY_SAFETY_MS = 60_000L
            private const val DEFAULT_WARM_COUNT = 1
            private const val DEFAULT_PREBUFFER_COUNT = 0
            private const val MAX_WARM_TRACKS = 1
            private const val MAX_WARM_PREBUFFER = 0
            private const val MAX_PARALLEL_WARMUPS = 1
            private const val FALLBACK_SEARCH_LIMIT = 5
            private const val MAX_FALLBACK_CANDIDATES = 2
            private const val LOCAL_PROVIDER_ID = "local"
            private const val YOUTUBE_PROVIDER_ID = "youtube_music"
            private val EXPIRE_PARAM = Regex("""[?&/]expire[=/](\d+)""")

            /** True when a signed URL's `expire=` epoch-seconds is past (or within 60s). */
            fun isStreamExpired(
                url: String,
                nowMs: Long = System.currentTimeMillis(),
            ): Boolean {
                val expireSec = EXPIRE_PARAM.find(url)?.groupValues?.get(1)?.toLongOrNull() ?: return false
                return expireSec * 1000L <= nowMs + EXPIRY_SAFETY_MS
            }
        }
    }
