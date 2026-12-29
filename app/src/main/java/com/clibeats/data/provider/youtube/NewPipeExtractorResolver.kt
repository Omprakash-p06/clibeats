@file:Suppress(
    "ForbiddenImport",
    "ReturnCount",
    "TooGenericExceptionCaught",
    "SwallowedException",
    "MagicNumber",
    "MaxLineLength",
)

package com.clibeats.data.provider.youtube

import com.clibeats.di.NetworkModule
import com.clibeats.domain.model.MEDIUM_MAX_BPS
import com.clibeats.domain.model.StreamTier
import com.clibeats.domain.model.Track
import com.clibeats.util.DiagnosticLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import org.schabi.newpipe.extractor.services.youtube.extractors.YoutubeStreamExtractor
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Named
import javax.inject.Singleton
import okhttp3.Request as OkHttpRequest
import org.schabi.newpipe.extractor.downloader.Request as NPRequest
import org.schabi.newpipe.extractor.downloader.Response as NPResponse

@Singleton
class NewPipeExtractorResolver
    @Inject
    constructor(
        @Named(NetworkModule.STREAM_RESOLVE_QUALIFIER) okHttpClient: OkHttpClient,
    ) {
        private val isInitialized = AtomicBoolean(false)

        /**
         * Serializes NewPipe's Rhino player-JS execution process-wide so concurrent calls never
         * contend on static JS parser state (BitChord measured 1.8s serialized vs 30.3s concurrent).
         */
        private val extractionGate = Mutex()

        /**
         * Dedicated short-keepalive HTTP/2 pool + 6s call timeout so hung watch-page fetches fail
         * fast instead of stalling for 20-30s behind an idle socket.
         */
        private val extractorClient: OkHttpClient =
            okHttpClient.newBuilder()
                .connectionPool(ConnectionPool(EXTRACTOR_POOL_SIZE, EXTRACTOR_KEEPALIVE_SECONDS, TimeUnit.SECONDS))
                .pingInterval(EXTRACTOR_PING_SECONDS, TimeUnit.SECONDS)
                .callTimeout(EXTRACTOR_CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                .build()

        private fun ensureInitialized() {
            if (isInitialized.compareAndSet(false, true)) {
                NewPipe.init(
                    object : Downloader() {
                        override fun execute(request: NPRequest): NPResponse {
                            // `fetchPage()` requests `/youtubei/v1/next` unconditionally for related
                            // videos we never read, and it is the single endpoint that regularly hangs
                            // 7-12s. Return a valid >=50-char empty JSON envelope (NewPipe rejects <50).
                            if (NEXT_ENDPOINT in request.url()) {
                                return NPResponse(HTTP_OK, "OK", emptyMap(), EMPTY_NEXT_RESPONSE, request.url())
                            }
                            val okRequest = buildOkHttpRequest(request)
                            extractorClient.newCall(okRequest).execute().use { response ->
                                if (response.code == HTTP_TOO_MANY_REQUESTS) {
                                    throw ReCaptchaException("reCaptcha Challenge requested", request.url())
                                }
                                return NPResponse(
                                    response.code,
                                    response.message,
                                    response.headers.toMultimap(),
                                    response.body?.string() ?: "",
                                    response.request.url.toString(),
                                )
                            }
                        }
                    },
                )
            }
        }

        private fun buildOkHttpRequest(request: NPRequest): OkHttpRequest {
            val reqBuilder = OkHttpRequest.Builder().url(request.url())
            var hasUserAgent = false
            var hasAcceptLanguage = false
            request.headers().forEach { (k, values) ->
                if (k.equals("User-Agent", ignoreCase = true) && values.isNotEmpty()) hasUserAgent = true
                if (k.equals("Accept-Language", ignoreCase = true) && values.isNotEmpty()) hasAcceptLanguage = true
                when {
                    values.size > 1 -> {
                        reqBuilder.removeHeader(k)
                        values.forEach { v -> reqBuilder.addHeader(k, v) }
                    }
                    values.size == 1 -> reqBuilder.header(k, values[0])
                }
            }
            if (!hasUserAgent) reqBuilder.header("User-Agent", YouTubeMediaHeaders.WEB_USER_AGENT)
            if (!hasAcceptLanguage) reqBuilder.header("Accept-Language", "en-US,en;q=0.9")

            val dataToSend = request.dataToSend()
            if (dataToSend != null) {
                val contentType =
                    request.headers().entries
                        .firstOrNull { it.key.equals("Content-Type", ignoreCase = true) }
                        ?.value
                        ?.firstOrNull()
                        ?: "application/json"
                reqBuilder.method(request.httpMethod(), dataToSend.toRequestBody(contentType.toMediaType()))
            } else {
                reqBuilder.method(request.httpMethod(), null)
            }
            return reqBuilder.build()
        }

        suspend fun resolveStream(
            rawId: String,
            traceId: String,
            /** Downloads: the best stream even when Data saver is on. */
            tier: StreamTier = StreamTier.HIGH,
        ): ExtractedStreamInfo? =
            extractionGate.withLock {
                withContext(Dispatchers.IO) {
                    ensureInitialized()
                    try {
                        DiagnosticLogger.logPlayerRequest(traceId, "NEWPIPE_EXTRACTOR", rawId)
                        val watchUrl = "https://www.youtube.com/watch?v=$rawId"
                        val extractor = ServiceList.YouTube.getStreamExtractor(watchUrl) as YoutubeStreamExtractor
                        extractor.fetchPage()

                        val audioStreams =
                            extractor.audioStreams.filter {
                                !it.content.isNullOrBlank() && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP
                            }
                        if (audioStreams.isEmpty()) {
                            DiagnosticLogger.logPlayerResponse(traceId, "NEWPIPE_EXTRACTOR", "NO_AUDIO_STREAMS")
                            return@withContext null
                        }

                        val selectedStream = selectAudioStream(audioStreams, tier)
                        val streamUrl = selectedStream.content
                        if (streamUrl.isBlank()) {
                            DiagnosticLogger.logPlayerResponse(traceId, "NEWPIPE_EXTRACTOR", "EMPTY_STREAM_URL")
                            return@withContext null
                        }

                        DiagnosticLogger.logPlayerResponse(traceId, "NEWPIPE_EXTRACTOR", "OK")

                        val mimeType = selectedStream.format?.mimeType ?: "audio/mp4"
                        val uriHost = runCatching { java.net.URI(streamUrl).host }.getOrNull() ?: "googlevideo.com"
                        val expiresAtMs = parseExpiryFromUrl(streamUrl)

                        ExtractedStreamInfo(
                            url = streamUrl,
                            mimeType = mimeType,
                            bitrate = streamAverageBitrate(selectedStream),
                            itag = selectedStream.itag,
                            host = uriHost,
                            expiresAtMs = expiresAtMs,
                            userAgent = YouTubeMediaHeaders.userAgentFor(streamUrl),
                            clientId = "NEWPIPE",
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        DiagnosticLogger.logPlayerResponse(traceId, "NEWPIPE_EXTRACTOR", "ERROR: ${e.message}")
                        null
                    }
                }
            }

        /**
         * Fallback search through NewPipeExtractor when `music.youtube.com` InnerTube search is
         * rejected (e.g. HTTP 403), guaranteeing search stays operational without login.
         */
        suspend fun searchMusic(
            query: String,
            limit: Int,
            songsOnly: Boolean = true,
        ): List<Track>? =
            withContext(Dispatchers.IO) {
                ensureInitialized()
                val filters =
                    if (songsOnly) {
                        listOf(listOf("music_songs"), listOf("music_videos"), emptyList())
                    } else {
                        listOf(listOf("music_videos"), emptyList())
                    }
                for (filter in filters) {
                    val found =
                        runCatching {
                            val extractor = ServiceList.YouTube.getSearchExtractor(query, filter, "")
                            extractor.fetchPage()
                            extractor.initialPage.items
                                .filterIsInstance<StreamInfoItem>()
                                .mapNotNull { item -> item.toDomainTrack(isVideo = filter != listOf("music_songs")) }
                                .distinctBy { it.id }
                                .take(limit)
                        }.onFailure { if (it is CancellationException) throw it }.getOrNull()
                    if (!found.isNullOrEmpty()) return@withContext found
                }
                null
            }

        private fun StreamInfoItem.toDomainTrack(isVideo: Boolean): Track? {
            val videoId = extractVideoId(url) ?: return null
            val titleText = name?.trim().orEmpty()
            if (titleText.isBlank()) return null
            val artistText = uploaderName?.trim().orEmpty().removeSuffix(" - Topic")
            val artwork = thumbnails.maxByOrNull { it.width }?.url ?: thumbnails.lastOrNull()?.url
            val durationMs = if (duration > 0L) duration * 1_000L else 0L
            return Track(
                id = videoId,
                title = titleText,
                artist = artistText,
                album = "",
                durationMs = durationMs,
                artworkUrl = artwork,
                streamUrl = null,
                providerId = YOUTUBE_PROVIDER_ID,
                isVideo = isVideo,
            )
        }

        private fun extractVideoId(url: String?): String? {
            if (url.isNullOrBlank()) return null
            return VIDEO_ID_PARAM.find(url)?.groupValues?.getOrNull(1)
                ?: SHORT_VIDEO_ID.find(url)?.groupValues?.getOrNull(1)
        }

        private fun streamAverageBitrate(stream: AudioStream): Int =
            stream.itagItem?.let { averageAudioBitrate(it.contentLength, it.approxDurationMs) } ?: 0

        private fun selectAudioStream(
            streams: List<AudioStream>,
            tier: StreamTier,
        ): AudioStream {
            fun rank(stream: AudioStream): Int {
                val average = streamAverageBitrate(stream)
                return average.takeIf { it > 0 } ?: stream.averageBitrate * 1000
            }
            val known = streams.filter { rank(it) > 0 }.ifEmpty { streams }
            return when (tier) {
                StreamTier.HIGH -> known.maxByOrNull(::rank)
                StreamTier.LOW -> known.minByOrNull(::rank)
                StreamTier.MEDIUM ->
                    known.filter { rank(it) in 1..MEDIUM_MAX_BPS }.maxByOrNull(::rank) ?: known.minByOrNull(::rank)
            } ?: streams.first()
        }

        private fun parseExpiryFromUrl(url: String): Long {
            val now = System.currentTimeMillis()
            val defaultExpiry = now + 5 * 60 * 60 * 1000L
            return try {
                val expireParam = url.substringAfter("expire=", "").substringBefore("&")
                if (expireParam.isNotBlank()) {
                    expireParam.toLong() * 1000L
                } else {
                    defaultExpiry
                }
            } catch (e: Exception) {
                defaultExpiry
            }
        }

        private companion object {
            const val YOUTUBE_PROVIDER_ID = "youtube_music"
            const val NEXT_ENDPOINT = "/youtubei/v1/next"
            const val EMPTY_NEXT_RESPONSE =
                """{"responseContext":{},"contents":{},"currentVideoEndpoint":{},"trackingParams":""}"""
            const val HTTP_OK = 200
            const val HTTP_TOO_MANY_REQUESTS = 429
            const val EXTRACTOR_POOL_SIZE = 4
            const val EXTRACTOR_KEEPALIVE_SECONDS = 30L
            const val EXTRACTOR_PING_SECONDS = 5L
            const val EXTRACTOR_CALL_TIMEOUT_SECONDS = 6L
            val VIDEO_ID_PARAM = Regex("""[?&]v=([A-Za-z0-9_-]{11})""")
            val SHORT_VIDEO_ID = Regex("""youtu\.be/([A-Za-z0-9_-]{11})""")
        }
    }
