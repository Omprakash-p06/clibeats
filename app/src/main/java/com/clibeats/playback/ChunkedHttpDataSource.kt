@file:Suppress("ForbiddenImport", "TooManyFunctions")

package com.clibeats.playback

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.HttpUtil
import androidx.media3.datasource.TransferListener
import com.clibeats.data.provider.youtube.StreamProber
import com.clibeats.data.provider.youtube.YouTubeMediaHeaders
import com.clibeats.util.DiagnosticLogger
import okhttp3.Call
import java.io.IOException
import java.io.InterruptedIOException
import kotlin.math.min

/**
 * Splits unbounded YouTube `googlevideo.com` progressive HTTP requests into bounded byte-range
 * chunks (512 KB–1 MB depending on client) over the pooled HTTP/2 connection.
 *
 * Designed for instant, reliable seeking and long-running playback:
 * - Tracks exact [currentPosition] advanced only by bytes actually delivered (never skipping bytes
 *   on short/truncated chunk reads or mid-chunk retries).
 * - Immediately cancels any in-flight OkHttp call on [close] and aborts backoff sleeps when
 *   interrupted so ExoPlayer seeks into uncached regions never freeze behind stale reads.
 * - Reopens unchunked when a server ignores Range (HTTP 200) instead of poisoning cache length
 *   with a single chunk, and treats HTTP 416 at/past EOF cleanly as end-of-input.
 * - Reports HTTP 403/404/410 refusals via [onPlaybackRefused] so the resolver immediately excludes
 *   the failing client profile before ExoPlayer's retry opens a fresh stream.
 */
@OptIn(UnstableApi::class)
class ChunkedHttpDataSource(
    private val upstream: DataSource,
    private val chunkBytes: Long = DEFAULT_CHUNK_BYTES,
    private val onCancelUpstream: (() -> Unit)? = null,
    private val onChunkMeasured: ((bytes: Long, elapsedMs: Long) -> Unit)? = null,
    private val onPlaybackRefused: ((url: String, responseCode: Int) -> Unit)? = null,
) : DataSource {
    private val listeners = mutableListOf<TransferListener>()
    private var baseSpec: DataSpec? = null
    private var chunked = false
    private var effectiveChunkBytes = chunkBytes
    private var currentPosition = 0L
    private var totalRemaining = C.LENGTH_UNSET.toLong()
    private var chunkRemaining = 0L
    private var chunkOpen = false
    private var prematureEofRetries = 0
    private var chunkOpenedAtMs = 0L
    private var chunkBytesDelivered = 0L

    @Volatile
    private var closed = false

    override fun addTransferListener(transferListener: TransferListener) {
        listeners += transferListener
        upstream.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        closeQuietly()
        closed = false
        baseSpec = dataSpec
        prematureEofRetries = 0
        effectiveChunkBytes = min(chunkBytes, YouTubeMediaHeaders.rangeBytesFor(dataSpec.uri.toString()))
        chunked = shouldChunk(dataSpec, effectiveChunkBytes)
        if (!chunked) {
            chunkOpen = true
            return try {
                upstream.open(dataSpec)
            } catch (http: HttpDataSource.InvalidResponseCodeException) {
                reportRefusal(dataSpec, http)
                throw http
            }
        }
        return openChunked(dataSpec)
    }

    @Suppress("ReturnCount")
    private fun openChunked(dataSpec: DataSpec): Long {
        currentPosition = dataSpec.position
        val requested = dataSpec.length
        val firstSize =
            if (requested == C.LENGTH_UNSET.toLong()) effectiveChunkBytes else min(effectiveChunkBytes, requested)
        val opened =
            try {
                openChunkWithRetry(dataSpec, currentPosition, firstSize)
            } catch (http: HttpDataSource.InvalidResponseCodeException) {
                if (http.responseCode == HTTP_RANGE_NOT_SATISFIABLE && isAtOrPastEnd(http, currentPosition)) {
                    closeQuietly()
                    DiagnosticLogger.logChunkRange(
                        currentPosition,
                        effectiveChunkBytes,
                        HTTP_RANGE_NOT_SATISFIABLE,
                        0L,
                        "eof",
                    )
                    totalRemaining = 0L
                    chunkRemaining = 0L
                    return 0L
                }
                reportRefusal(dataSpec, http)
                throw http
            }
        val documentLength = parseDocumentSize(upstream.responseHeaders)
        if (documentLength == C.LENGTH_UNSET.toLong()) {
            // Server ignored Range and returned HTTP 200. If upstream clamped length to `firstSize`
            // (OkHttpDataSource caps reads to DataSpec.length) while caller wanted more, reopen
            // unchunked with the original DataSpec so we never truncate or poison SimpleCache `exo_len`.
            val wantsMoreThanChunk = requested == C.LENGTH_UNSET.toLong() || requested > firstSize
            if (wantsMoreThanChunk && opened == firstSize) {
                closeQuietly()
                chunked = false
                chunkOpen = true
                val full = upstream.open(dataSpec)
                totalRemaining = full
                chunkRemaining = full
                DiagnosticLogger.logChunkRange(currentPosition, firstSize, HTTP_OK, full, "reopened_unchunked_200")
                return full
            }
            chunked = false
            totalRemaining = opened
            chunkRemaining = opened
            return opened
        }
        if (documentLength <= currentPosition) {
            closeQuietly()
            totalRemaining = 0L
            chunkRemaining = 0L
            return 0L
        }
        val available = documentLength - currentPosition
        totalRemaining = if (requested == C.LENGTH_UNSET.toLong()) available else min(requested, available)
        chunkRemaining = if (opened == C.LENGTH_UNSET.toLong()) firstSize else min(opened, totalRemaining)
        if (currentPosition > 0L) {
            DiagnosticLogger.logChunkRange(currentPosition, firstSize, HTTP_PARTIAL, totalRemaining, "seek_open")
        }
        return totalRemaining
    }

    @Suppress("ReturnCount")
    override fun read(
        buffer: ByteArray,
        offset: Int,
        length: Int,
    ): Int {
        if (length == 0) return 0
        if (closed) throw InterruptedIOException("DataSource closed")
        if (!chunked) return upstream.read(buffer, offset, length)
        return readChunked(buffer, offset, length)
    }

    @Suppress("ReturnCount")
    private fun readChunked(
        buffer: ByteArray,
        offset: Int,
        length: Int,
    ): Int {
        while (totalRemaining > 0L) {
            if (closed) throw InterruptedIOException("DataSource closed")
            if (chunkRemaining == 0L) {
                advanceChunk()
                if (chunkRemaining == 0L) return C.RESULT_END_OF_INPUT
            }
            val toRead = min(length.toLong(), min(chunkRemaining, totalRemaining)).toInt()
            val read = readWithSingleChunkRetry(buffer, offset, toRead)
            if (read != C.RESULT_END_OF_INPUT) {
                prematureEofRetries = 0
                currentPosition += read
                chunkRemaining -= read
                totalRemaining -= read
                chunkBytesDelivered += read
                if (chunkRemaining == 0L) {
                    reportMeasuredChunk(onChunkMeasured, chunkBytesDelivered, chunkOpenedAtMs)
                    chunkBytesDelivered = 0L
                }
                return read
            }
            if (!recoverFromChunkEof()) return C.RESULT_END_OF_INPUT
        }
        return C.RESULT_END_OF_INPUT
    }

    private fun recoverFromChunkEof(): Boolean {
        if (chunkRemaining > 0L && totalRemaining > 0L) {
            if (prematureEofRetries >= MAX_PREMATURE_EOF_RETRIES) {
                DiagnosticLogger.logChunkRange(currentPosition, chunkRemaining, 0, 0L, "premature_eof_limit")
                // Never let SimpleCache record a truncated song as complete.
                throw java.io.EOFException("Truncated audio range at byte $currentPosition")
            }
            prematureEofRetries++
            DiagnosticLogger.logChunkRange(currentPosition, chunkRemaining, 0, 0L, "premature_eof_reopen")
        }
        reportMeasuredChunk(onChunkMeasured, chunkBytesDelivered, chunkOpenedAtMs)
        chunkBytesDelivered = 0L
        chunkRemaining = 0L
        return true
    }

    override fun getUri(): Uri? = upstream.uri

    override fun getResponseHeaders(): Map<String, List<String>> = upstream.responseHeaders

    override fun close() {
        closed = true
        onCancelUpstream?.invoke()
        baseSpec = null
        chunked = false
        currentPosition = 0L
        totalRemaining = 0L
        chunkRemaining = 0L
        prematureEofRetries = 0
        chunkBytesDelivered = 0L
        closeQuietly()
    }

    private fun advanceChunk() {
        closeQuietly()
        val spec = baseSpec
        if (closed) throw InterruptedIOException("DataSource closed")
        if (spec == null || totalRemaining <= 0L) {
            chunkRemaining = 0L
            return
        }
        val size = min(effectiveChunkBytes, totalRemaining)
        val opened =
            try {
                openChunkWithRetry(spec, currentPosition, size)
            } catch (http: HttpDataSource.InvalidResponseCodeException) {
                if (http.responseCode == HTTP_RANGE_NOT_SATISFIABLE && isAtOrPastEnd(http, currentPosition)) {
                    totalRemaining = 0L
                    0L
                } else {
                    reportRefusal(spec, http)
                    throw http
                }
            }
        chunkRemaining = if (opened == C.LENGTH_UNSET.toLong()) size else min(opened, totalRemaining)
    }

    private fun reportRefusal(
        spec: DataSpec,
        http: HttpDataSource.InvalidResponseCodeException,
    ) {
        if (http.responseCode in StreamProber.REFUSAL_CODES) {
            onPlaybackRefused?.invoke(spec.uri.toString(), http.responseCode)
        }
    }

    private fun openChunkWithRetry(
        spec: DataSpec,
        position: Long,
        length: Long,
    ): Long {
        var lastError: IOException? = null
        for (attempt in 0..MAX_CHUNK_RETRIES) {
            val error =
                if (closed || Thread.currentThread().isInterrupted) {
                    InterruptedIOException("Chunk open cancelled")
                } else {
                    try {
                        return openChunk(spec, position, length)
                    } catch (e: IOException) {
                        closeQuietly()
                        e
                    }
                }
            if (closed || !isTransientChunkError(error) || attempt == MAX_CHUNK_RETRIES) throw error
            lastError = error
            sleepChunkBackoff(RETRY_BACKOFF_MS) { closed }
        }
        throw lastError ?: IOException("Chunk open failed")
    }

    private fun readWithSingleChunkRetry(
        buffer: ByteArray,
        offset: Int,
        length: Int,
    ): Int {
        return try {
            upstream.read(buffer, offset, length)
        } catch (e: IOException) {
            val spec = baseSpec
            val canRetry = !closed && !Thread.currentThread().isInterrupted && isTransientChunkError(e)
            if (!canRetry || spec == null) throw e
            // Re-open only the unread tail of the active chunk from exact `currentPosition`.
            val tailSize = min(chunkRemaining, totalRemaining)
            closeQuietly()
            sleepChunkBackoff(RETRY_BACKOFF_MS) { closed }
            val reopened = openChunk(spec, currentPosition, tailSize)
            chunkRemaining = if (reopened == C.LENGTH_UNSET.toLong()) tailSize else min(reopened, totalRemaining)
            if (chunkRemaining <= 0L) return C.RESULT_END_OF_INPUT
            upstream.read(buffer, offset, min(length.toLong(), chunkRemaining).toInt())
        }
    }

    private fun openChunk(
        spec: DataSpec,
        position: Long,
        length: Long,
    ): Long {
        val chunkSpec =
            spec.buildUpon()
                .setPosition(position)
                .setLength(length)
                .build()
        chunkOpenedAtMs = System.currentTimeMillis()
        chunkBytesDelivered = 0L
        chunkOpen = true
        return upstream.open(chunkSpec)
    }

    private fun closeQuietly() {
        if (!chunkOpen) return
        chunkOpen = false
        runCatching { upstream.close() }
    }

    class Factory(
        private val upstreamFactory: DataSource.Factory,
        private val chunkBytes: Long = DEFAULT_CHUNK_BYTES,
        private val onChunkMeasured: ((bytes: Long, elapsedMs: Long) -> Unit)? = null,
        private val onPlaybackRefused: ((url: String, responseCode: Int) -> Unit)? = null,
    ) : DataSource.Factory {
        override fun createDataSource(): DataSource =
            ChunkedHttpDataSource(
                upstream = upstreamFactory.createDataSource(),
                chunkBytes = chunkBytes,
                onChunkMeasured = onChunkMeasured,
                onPlaybackRefused = onPlaybackRefused,
            )
    }

    /** Factory wiring a dedicated [CancelableCallFactory] into each created [ChunkedHttpDataSource]. */
    class CancelableFactory(
        private val callFactory: Call.Factory,
        private val createUpstream: (Call.Factory) -> DataSource,
        private val chunkBytes: Long = DEFAULT_CHUNK_BYTES,
        private val onChunkMeasured: ((bytes: Long, elapsedMs: Long) -> Unit)? = null,
        private val onPlaybackRefused: ((url: String, responseCode: Int) -> Unit)? = null,
    ) : DataSource.Factory {
        override fun createDataSource(): DataSource {
            val cancelable = CancelableCallFactory(callFactory)
            return ChunkedHttpDataSource(
                upstream = createUpstream(cancelable),
                chunkBytes = chunkBytes,
                onCancelUpstream = cancelable::cancelActive,
                onChunkMeasured = onChunkMeasured,
                onPlaybackRefused = onPlaybackRefused,
            )
        }
    }

    companion object {
        const val DEFAULT_CHUNK_BYTES = 524_288L // 512 KB
        private const val MAX_CHUNK_RETRIES = 1
        private const val MAX_PREMATURE_EOF_RETRIES = 2
        private const val RETRY_BACKOFF_MS = 200L
        private const val HTTP_OK = 200
        private const val HTTP_PARTIAL = 206
        private const val HTTP_CLIENT_ERROR_MIN = 400
        private const val HTTP_RANGE_NOT_SATISFIABLE = 416
        private const val HTTP_SERVER_ERROR_MIN = 500

        internal fun shouldChunk(
            spec: DataSpec,
            chunkBytes: Long,
        ): Boolean {
            val scheme = spec.uri.scheme?.lowercase()
            val isHttp = scheme == "http" || scheme == "https"
            val isGoogleVideo = spec.uri.host?.lowercase().orEmpty().endsWith("googlevideo.com")
            // A small hole between cached spans needs the same retry path as a full chunk.
            val wantsChunking = spec.length == C.LENGTH_UNSET.toLong() || spec.length > 0L
            val ranged = spec.uri.getQueryParameter("range") != null
            return chunkBytes > 0 && isHttp && isGoogleVideo && !ranged && wantsChunking
        }

        internal fun parseDocumentSize(headers: Map<String, List<String>>): Long {
            val rangeHeader =
                headers.entries
                    .firstOrNull { it.key.equals("Content-Range", ignoreCase = true) }
                    ?.value
                    ?.firstOrNull()
            return HttpUtil.getDocumentSize(rangeHeader)
        }

        internal fun isAtOrPastEnd(
            http: HttpDataSource.InvalidResponseCodeException,
            position: Long,
        ): Boolean {
            val size = parseDocumentSize(http.headerFields)
            return size != C.LENGTH_UNSET.toLong() && position >= size
        }

        internal fun isTransientChunkError(error: IOException): Boolean =
            when (error) {
                is java.net.SocketTimeoutException -> true
                is InterruptedIOException -> false
                is HttpDataSource.InvalidResponseCodeException ->
                    error.responseCode !in HTTP_CLIENT_ERROR_MIN until HTTP_SERVER_ERROR_MIN
                else -> true
            }
    }
}

private const val MIN_MEASURED_CHUNK_BYTES = 65_536L

private fun reportMeasuredChunk(
    callback: ((bytes: Long, elapsedMs: Long) -> Unit)?,
    bytes: Long,
    openedAtMs: Long,
) {
    if (callback == null || bytes < MIN_MEASURED_CHUNK_BYTES) return
    val elapsedMs = (System.currentTimeMillis() - openedAtMs).coerceAtLeast(1L)
    callback(bytes, elapsedMs)
}

private fun sleepChunkBackoff(
    ms: Long,
    isClosed: () -> Boolean,
) {
    val interrupted =
        try {
            if (!isClosed()) Thread.sleep(ms)
            null
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            e
        }
    if (isClosed() || interrupted != null) {
        throw InterruptedIOException("Chunk backoff cancelled").apply { interrupted?.let(::initCause) }
    }
}
