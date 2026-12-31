@file:Suppress("ForbiddenImport", "ReturnCount", "TooGenericExceptionCaught")

package com.clibeats.data.provider.youtube

import com.clibeats.di.NetworkModule
import com.clibeats.util.DiagnosticLogger
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Named
import javax.inject.Singleton

/**
 * Verifies a resolved `googlevideo.com` URL actually serves real audio bytes past the 1 MiB
 * authorization boundary BEFORE handing it to ExoPlayer or storing it in [StreamCacheManager].
 *
 * Some YouTube clients (notably `ANDROID_VR`) return HTTP 206 for the first megabyte and then
 * refuse every read past 1 MiB with HTTP 403. Probing past [AUTH_BOUNDARY_BYTES] catches these
 * dead-on-arrival URLs in ~100-200 ms so the resolver immediately moves to a client that plays the
 * entire song without mid-track 403s or seek failures.
 */
@Singleton
class StreamProber
    @Inject
    constructor(
        @Named(NetworkModule.MEDIA_STREAMING_QUALIFIER) okHttpClient: OkHttpClient,
    ) {
        enum class Verdict {
            /** Served genuine audio bytes past the auth boundary; safe to play and cache. */
            OK,

            /** Refused with HTTP 403/404/410 or non-audio interstitial; switch client or try IPv4. */
            REFUSED,

            /** Timed out or transport error; inconclusive. */
            UNREACHABLE,
        }

        private val proberClient: OkHttpClient =
            okHttpClient.newBuilder()
                .callTimeout(PROBE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                .build()

        fun probe(
            url: String,
            preferredUserAgent: String? = null,
        ): Verdict {
            val parsed = url.toHttpUrlOrNull() ?: return Verdict.REFUSED
            val length = parsed.queryParameter("clen")?.toLongOrNull()
            val start =
                if (length != null && length > AUTH_BOUNDARY_BYTES + PROBE_READ_BYTES) {
                    AUTH_BOUNDARY_BYTES
                } else {
                    0L
                }
            val range = buildRangeHeader(url, start, length)
            val minReadBytes =
                if (length != null && length > start) {
                    minOf(PROBE_READ_BYTES, (length - start).coerceAtLeast(1L))
                } else {
                    PROBE_READ_BYTES
                }
            val reqBuilder = Request.Builder().url(url).header("Range", range)
            YouTubeMediaHeaders.headersFor(url, preferredUserAgent).forEach(reqBuilder::header)

            return try {
                proberClient.newCall(reqBuilder.build()).execute().use { response ->
                    val verdict = classifyResponse(response, minReadBytes)
                    if (verdict != Verdict.OK) {
                        val client = parsed.queryParameter("c").orEmpty()
                        val itag = parsed.queryParameter("itag").orEmpty()
                        val contentType = response.header("Content-Type")
                        DiagnosticLogger.logError(
                            "probe",
                            "STREAM_PROBE_$verdict",
                            "http=${response.code} type=$contentType range=$range c=$client itag=$itag",
                        )
                    }
                    verdict
                }
            } catch (e: Exception) {
                DiagnosticLogger.logError("probe", "STREAM_PROBE_UNREACHABLE", e.message ?: e.javaClass.simpleName)
                Verdict.UNREACHABLE
            }
        }

        private fun buildRangeHeader(
            url: String,
            start: Long,
            length: Long?,
        ): String {
            val window = YouTubeMediaHeaders.rangeBytesFor(url)
            return when {
                window != Long.MAX_VALUE -> {
                    val end = minOf(start + window, length ?: Long.MAX_VALUE) - 1
                    "bytes=$start-$end"
                }
                length != null -> "bytes=$start-${length - 1}"
                else -> "bytes=$start-"
            }
        }

        private fun classifyResponse(
            response: okhttp3.Response,
            minReadBytes: Long,
        ): Verdict {
            val contentType = response.header("Content-Type")
            return when {
                response.code in REFUSAL_CODES -> Verdict.REFUSED
                response.code !in HTTP_OK_MIN..HTTP_OK_MAX && response.code != HTTP_RANGE_NOT_SATISFIABLE ->
                    Verdict.UNREACHABLE
                contentType?.startsWith("audio/", ignoreCase = true) != true -> Verdict.REFUSED
                response.body?.source()?.request(minReadBytes) != true -> Verdict.UNREACHABLE
                else -> Verdict.OK
            }
        }

        companion object {
            private const val PROBE_TIMEOUT_SECONDS = 5L
            private const val AUTH_BOUNDARY_BYTES = 1_048_576L // 1 MiB
            private const val PROBE_READ_BYTES = 16_384L // 16 KiB
            private const val HTTP_OK_MIN = 200
            private const val HTTP_OK_MAX = 299
            private const val HTTP_RANGE_NOT_SATISFIABLE = 416
            val REFUSAL_CODES = setOf(403, 404, 410)
        }
    }
