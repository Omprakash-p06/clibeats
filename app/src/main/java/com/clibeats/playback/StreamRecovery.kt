@file:Suppress("ForbiddenImport", "MagicNumber")

package com.clibeats.playback

import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.clibeats.domain.model.Track
import com.clibeats.util.DiagnosticLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Coordinates bounded playback recovery for one [ExoPlayer]:
 * - Guards every async retry/rescue against both queue generation AND manual seek generation so
 *   an obsolete retry can never override a newer seek, skip, or explicit pause.
 * - Evicts failed cache spans sequentially BEFORE calling `player.prepare()` / `replaceMediaItem`
 *   so eviction never races against active ExoPlayer reads/writes.
 * - Supports immediate recovery on validated network handoff or buffering stall without polling.
 */
internal class StreamRecovery(
    private val player: ExoPlayer,
    private val scope: CoroutineScope,
    private val resolver: StreamResolver,
    private val queue: QueueController,
    private val seekGenerationProvider: () -> Int = { 0 },
) {
    private var pending: Job? = null
    private var round = 0
    private var transient = false
    private val waits = longArrayOf(10_000, 20_000, 40_000, 60_000)

    val isPending: Boolean
        get() = pending?.isActive == true

    fun record(
        error: PlaybackException,
        attempt: Int,
    ) {
        val http = error.cause as? androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException
        transient = PlayerMediaBridge.isConnectionError(error) || http?.responseCode == 429 ||
            (http?.responseCode ?: 0) >= 500 ||
            error.errorCode == PlaybackException.ERROR_CODE_IO_UNSPECIFIED
        DiagnosticLogger.logError(
            "player",
            "MEDIA_ERROR",
            "code=${error.errorCodeName} http=${http?.responseCode ?: -1} " +
                "cause=${error.cause?.javaClass?.simpleName} " +
                "pos=${player.currentPosition} buf=${player.bufferedPosition} attempt=$attempt round=$round",
        )
    }

    fun resetBudget() {
        round = 0
        transient = false
    }

    fun cancel() {
        pending?.cancel()
        pending = null
        round = 0
        transient = false
    }

    /**
     * Retries a transient connection error at the exact current position without racing cache
     * eviction against ExoPlayer: invalidates stale URL, optionally evicts partial cache spans
     * BEFORE preparing, and preserves play/pause intent.
     */
    fun retryConnectionAtCurrentPosition(
        track: Track,
        index: Int,
        evictCache: Boolean = false,
    ) {
        pending?.cancel()
        if (!evictCache) {
            resolver.invalidate(track.providerId, track.id)
            DiagnosticLogger.logRecovery(
                "STREAM_RETRY_CONN",
                "track=${track.id} pos=${player.currentPosition} evict=false",
            )
            player.prepare()
            return
        }
        val failedItem = player.currentMediaItem
        val generation = queue.queueGeneration
        val seekGen = seekGenerationProvider()
        pending =
            scope.launch {
                resolver.invalidate(track.providerId, track.id)
                resolver.evictFailedStream(track.id)
                if (!stillMatches(failedItem, index, generation, seekGen)) return@launch
                DiagnosticLogger.logRecovery(
                    "STREAM_RETRY_CONN",
                    "track=${track.id} pos=${player.currentPosition} evict=true",
                )
                player.prepare()
            }
    }

    /** Recovers a stream stuck in buffering or failed after a validated network change, keeping exact position. */
    fun recoverAtCurrentPosition(
        track: Track,
        index: Int,
        reason: String,
    ) {
        pending?.cancel()
        val targetItem = player.currentMediaItem
        val generation = queue.queueGeneration
        val seekGen = seekGenerationProvider()
        pending =
            scope.launch {
                resolver.cancelAllPrebuffers()
                resolver.invalidate(track.providerId, track.id)
                if (!stillMatches(targetItem, index, generation, seekGen)) return@launch
                if (!player.playWhenReady) return@launch
                val fresh = track.copy(streamUrl = null)
                queue.replaceTrackAt(index, fresh)
                val item = PlayerMediaBridge.buildMediaItem(fresh, null, recovery = true)
                DiagnosticLogger.logRecovery(
                    "STREAM_RECOVER_POS",
                    "track=${track.id} pos=${player.currentPosition} reason=$reason",
                )
                PlayerMediaBridge.retryAtCurrentPosition(player, index, item)
            }
    }

    fun defer(track: Track?): Boolean {
        val canResume = transient && round < waits.size && player.playWhenReady
        if (track == null || track.providerId == "local" || !canResume) {
            return false
        }
        val waitMs = waits[round++]
        DiagnosticLogger.logRecovery("STREAM_DEFER", "track=${track.id} waitMs=$waitMs round=$round")
        schedule(track, waitMs, evictBeforeResume = true) {
            resolver.invalidate(track.providerId, track.id)
            player.prepare()
        }
        return true
    }

    fun retry(
        track: Track,
        attempt: Int,
        resume: () -> Unit,
    ) {
        schedule(track, (attempt - 1) * 2_000L, evictBeforeResume = true, resume = resume)
    }

    fun rescue(
        track: Track,
        index: Int,
        failed: () -> Unit,
        onRescued: (Track) -> Unit = {},
    ) {
        pending?.cancel()
        val failedItem = player.currentMediaItem
        val generation = queue.queueGeneration
        val seekGen = seekGenerationProvider()
        pending =
            scope.launch {
                val online = withContext(Dispatchers.IO) { resolver.resolveOnlineEquivalent(track) }
                // A slow search must never take over from a skip, seek, queue change or manual retry.
                if (!stillMatches(failedItem, index, generation, seekGen)) return@launch
                if (online != null) {
                    val swapped = online.copy(streamUrl = null)
                    queue.replaceTrackAt(index, swapped)
                    val item = PlayerMediaBridge.buildMediaItem(swapped, null)
                    DiagnosticLogger.logRecovery(
                        "STREAM_RESCUE_OK",
                        "track=${track.id}->${swapped.id} pos=${player.currentPosition}",
                    )
                    PlayerMediaBridge.retryAtCurrentPosition(player, index, item)
                    onRescued(swapped)
                } else {
                    failed()
                }
            }
    }

    private fun isFormatFailure(code: Int): Boolean =
        when (code) {
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
            PlaybackException.ERROR_CODE_DECODING_FAILED,
            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
            -> true
            else -> false
        }

    fun retryFormat(
        track: Track,
        index: Int,
        error: PlaybackException,
        attempt: Int,
    ) {
        pending?.cancel()
        if (attempt == 1 && isFormatFailure(error.errorCode)) {
            resolver.preferAlternateFormat(track.providerId, track.id)
        } else {
            resolver.invalidate(track.providerId, track.id)
            if (error.errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS) {
                resolver.preferFallback(track.providerId, track.id)
            }
        }
        // Recovery bypasses SimpleCache. A rejected URL alone says nothing about cached audio.
        if (isFormatFailure(error.errorCode) || error.cause is StreamVariantChanged) {
            scope.launch(Dispatchers.IO) { runCatching { resolver.evictFailedStream(track.id) } }
        }
        val fresh = track.copy(streamUrl = null)
        queue.replaceTrackAt(index, fresh)
        val item = PlayerMediaBridge.buildMediaItem(fresh, null, recovery = true)
        DiagnosticLogger.logRecovery(
            "STREAM_RETRY_FORMAT",
            "track=${track.id} attempt=$attempt pos=${player.currentPosition}",
        )
        PlayerMediaBridge.retryAtCurrentPosition(player, index, item)
    }

    private fun schedule(
        track: Track,
        waitMs: Long,
        evictBeforeResume: Boolean,
        resume: () -> Unit,
    ) {
        pending?.cancel()
        val failed = player.currentMediaItem
        val index = player.currentMediaItemIndex
        val generation = queue.queueGeneration
        val seekGen = seekGenerationProvider()
        pending =
            scope.launch {
                delay(waitMs)
                if (!stillMatches(failed, index, generation, seekGen) || !player.playWhenReady) return@launch
                if (evictBeforeResume) resolver.evictFailedStream(track.id)
                if (!stillMatches(failed, index, generation, seekGen)) return@launch
                if (player.playWhenReady && player.playbackState == Player.STATE_IDLE) {
                    resume()
                }
            }
    }

    private fun stillMatches(
        expectedItem: androidx.media3.common.MediaItem?,
        expectedIndex: Int,
        expectedQueueGen: Int,
        expectedSeekGen: Int,
    ): Boolean =
        expectedQueueGen == queue.queueGeneration &&
            expectedSeekGen == seekGenerationProvider() &&
            player.currentMediaItemIndex == expectedIndex &&
            player.currentMediaItem === expectedItem
}
