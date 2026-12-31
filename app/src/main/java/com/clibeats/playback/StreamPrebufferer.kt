@file:Suppress("ForbiddenImport", "TooGenericExceptionCaught")

package com.clibeats.playback

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.CacheDataSink
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheWriter
import androidx.media3.datasource.okhttp.OkHttpDataSource
import com.clibeats.data.cache.MediaCaches
import com.clibeats.data.network.StreamQualityPolicy
import com.clibeats.di.NetworkModule
import com.clibeats.domain.model.Track
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Named
import javax.inject.Singleton
import kotlin.coroutines.coroutineContext

/**
 * Pre-fetches the first ~256 KB (~15 seconds of audio + container header) of top visible/upcoming
 * tracks directly into Media3's [MediaCaches.songCache] under the quality-scoped cache key.
 *
 * Priority & contention safeguards:
 * - Strictly P3 background work: capped at 1 concurrent prebuffer so it never starves active
 *   playback or seeks.
 * - Tracks a dedicated [CancelableCallFactory] per active [CacheWriter] so [cancelFor] and
 *   [cancelAll] immediately abort the underlying OkHttp socket and release SimpleCache span locks
 *   in < 1 ms instead of blocking active playback or seeks.
 */
@OptIn(UnstableApi::class)
@Singleton
class StreamPrebufferer
    @Inject
    constructor(
        @Named(NetworkModule.MEDIA_STREAMING_QUALIFIER) private val okHttpClient: OkHttpClient,
        private val mediaCaches: dagger.Lazy<MediaCaches>,
        private val streamQualityPolicy: StreamQualityPolicy,
    ) {
        private data class ActivePrebuffer(
            val job: Job,
            val writer: CacheWriter,
            val callFactory: CancelableCallFactory,
        ) {
            fun abort() {
                writer.cancel()
                callFactory.cancelActive()
                job.cancel()
            }
        }

        private val prebufferSemaphore = Semaphore(MAX_CONCURRENT_PREBUFFERS)
        private val activeWriters = ConcurrentHashMap<String, ActivePrebuffer>()

        /** Stops any in-flight head prebuffer for [trackId] so active playback never waits on its cache lock. */
        fun cancelFor(trackId: String) {
            activeWriters.remove(trackId)?.abort()
        }

        /** Aborts all speculative background prebuffers immediately (e.g. when user starts a track or seeks). */
        fun cancelAll() {
            val snapshot = activeWriters.keys.toList()
            snapshot.forEach { key -> activeWriters.remove(key)?.abort() }
        }

        suspend fun prebufferHead(
            track: Track,
            streamUrl: String,
            userAgent: String,
            tier: com.clibeats.domain.model.StreamTier,
        ) {
            if (streamQualityPolicy.isBatterySaver || streamUrl.isBlank() || !streamQualityPolicy.canPrebuffer()) return
            val placeholderUri = TrackUriResolver.placeholderUri(track)
            val cacheKey = streamQualityPolicy.cacheKey(placeholderUri, tier)
            val job = coroutineContext[Job] ?: return
            prebufferSemaphore.withPermit {
                if (!streamQualityPolicy.canPrebuffer()) return@withPermit
                withContext(Dispatchers.IO) {
                    val cache = mediaCaches.get().songCache
                    val alreadyCached =
                        runCatching { cache.getCachedBytes(cacheKey, 0L, PREBUFFER_BYTES) }.getOrDefault(0L)
                    if (alreadyCached >= PREBUFFER_BYTES) return@withContext
                    val callFactory = CancelableCallFactory(okHttpClient)
                    val dataSource =
                        CacheDataSource.Factory()
                            .setCache(cache)
                            .setCacheWriteDataSinkFactory(
                                CacheDataSink.Factory()
                                    .setCache(cache)
                                    .setFragmentSize(ChunkedHttpDataSource.DEFAULT_CHUNK_BYTES),
                            )
                            .setUpstreamDataSourceFactory(OkHttpDataSource.Factory(callFactory))
                            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
                            .createDataSource()
                    val dataSpec =
                        DataSpec.Builder()
                            .setUri(Uri.parse(streamUrl))
                            .setKey(cacheKey)
                            .setPosition(0L)
                            .setLength(PREBUFFER_BYTES)
                            .setHttpRequestHeaders(
                                com.clibeats.data.provider.youtube.YouTubeMediaHeaders.headersFor(
                                    streamUrl,
                                    userAgent,
                                ),
                            )
                            .build()
                    val writer = CacheWriter(dataSource, dataSpec, ByteArray(COPY_BUFFER_BYTES), null)
                    val entry = ActivePrebuffer(job, writer, callFactory)
                    if (activeWriters.putIfAbsent(track.id, entry) != null) return@withContext
                    try {
                        writer.cache()
                    } catch (e: CancellationException) {
                        entry.abort()
                        throw e
                    } catch (_: Exception) {
                        // Best-effort warmup; active playback will fetch directly.
                    } finally {
                        callFactory.cancelActive()
                        activeWriters.remove(track.id, entry)
                    }
                }
            }
        }

        companion object {
            /** ~256 KB covers WebM/MP4 headers + Cues/sidx + ~15 seconds of 128 kbps audio. */
            const val PREBUFFER_BYTES = 262_144L
            private const val MAX_CONCURRENT_PREBUFFERS = 1
            private const val COPY_BUFFER_BYTES = 16_384
        }
    }
