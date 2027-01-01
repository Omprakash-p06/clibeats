// ForbiddenImport: playback engine implementation imports are legitimate
@file:Suppress("ForbiddenImport", "TooManyFunctions", "ReturnCount", "LargeClass")

package com.clibeats.playback

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.PowerManager
import androidx.core.content.ContextCompat
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.exoplayer.ExoPlayer
import com.clibeats.data.local.dao.DownloadedTrackDao
import com.clibeats.data.network.NetworkMonitor
import com.clibeats.domain.model.PlaybackState
import com.clibeats.domain.model.RepeatMode
import com.clibeats.domain.model.Track
import com.clibeats.playback.service.PlaybackService
import com.clibeats.util.DiagnosticLogger
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Singleton
class PlayerAdapter
    @Suppress("LongParameterList")
    @Inject
    constructor(
        private val player: ExoPlayer,
        private val streamResolver: StreamResolver,
        @ApplicationContext private val context: Context,
        /** Offline downloads: queued songs that are downloaded play from the file, not the network. */
        private val downloadedTrackDao: dagger.Lazy<DownloadedTrackDao>? = null,
        private val precision: PrecisionController? = null,
        private val pcmEqualizer: PcmEqualizer? = null,
        private val networkMonitor: NetworkMonitor? = null,
    ) {
        private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
        private val queueController = QueueController()
        private val sleepTimer =
            SleepTimerController(
                scope = scope,
                setPauseAtEndOfMediaItems = { enabled -> player.pauseAtEndOfMediaItems = enabled },
                onCountdownExpired = ::pause,
            )
        private val formatResolver =
            TrackFormatResolver(
                context = context,
                streamResolver = streamResolver,
                scope = scope,
                onBitrateResolved = ::updateState,
            )

        private val _playbackState =
            MutableStateFlow(
                PlaybackState(
                    currentTrack = null,
                    isPlaying = false,
                    positionMs = 0L,
                    bufferedPositionMs = 0L,
                    repeatMode = RepeatMode.OFF,
                    shuffleEnabled = false,
                ),
            )
        val playbackState: StateFlow<PlaybackState> = _playbackState.asStateFlow()

        private val _volume = MutableStateFlow(player.volume)
        val volume: StateFlow<Float> = _volume.asStateFlow()

        private val _volumeBoost = MutableStateFlow(0f)

        /** Extra post-100% boost in 0..1 (maps linearly to 0..+[PcmEqualizer.MAX_VOLUME_BOOST_DB] dB). */
        val volumeBoost: StateFlow<Float> = _volumeBoost.asStateFlow()

        fun setVolume(value: Float) {
            val clamped = value.coerceIn(0f, 1f)
            if (clamped < 1f && _volumeBoost.value > 0f) {
                _volumeBoost.value = 0f
                pcmEqualizer?.setVolumeBoostDb(0f)
            }
            player.volume = clamped
        }

        fun setVolumeBoost(boost: Float) {
            val clamped = boost.takeIf(Float::isFinite)?.coerceIn(0f, 1f) ?: 0f
            if (clamped > 0f && player.volume < 1f) {
                player.volume = 1f
            }
            _volumeBoost.value = clamped
            pcmEqualizer?.setVolumeBoostDb(clamped * PcmEqualizer.MAX_VOLUME_BOOST_DB)
        }

        fun resetVolumeBoost() {
            _volumeBoost.value = 0f
            pcmEqualizer?.setVolumeBoostDb(0f)
            player.volume = 1f
        }

        val queueFlow: StateFlow<List<Track>> = queueController.queueFlow

        /** The radio songs, for the Queue screen's "from radio" divider. */
        val radioTrackIds: StateFlow<Set<String>> = queueController.radioTrackIds

        val queueGeneration: Int get() = queueController.queueGeneration

        /** One-off messages for the UI, e.g. a song that couldn't be played and was skipped. */
        private val _messages = MutableSharedFlow<String>(extraBufferCapacity = MESSAGE_BUFFER)
        val messages: SharedFlow<String> = _messages

        val pauseAtEndOfTrack: StateFlow<Boolean> = sleepTimer.pauseAtEndOfTrack
        val sleepTimerCountdown: StateFlow<Int?> = sleepTimer.sleepTimerCountdown

        private var retriedMediaId: String? = null
        private var retryAttemptCount = 0
        private var failedMediaId: String? = null
        private var seekGeneration = 0
        private var stallRecoveriesForItem = 0
        private var bufferingStartedAtMs = 0L
        private var stallWatchdogJob: Job? = null
        private val recovery = StreamRecovery(player, scope, streamResolver, queueController) { seekGeneration }
        private var tickerJob: Job? = null

        /** Song id -> downloaded file path, kept in step with the downloads table. */
        private val downloadedFiles = ConcurrentHashMap<String, String>()
        private val queueExecutor =
            PlayerQueueExecutor(
                player = player,
                queueController = queueController,
                startPlaybackService = ::startPlaybackService,
                updateState = ::updateState,
                toMediaItem = { it.toMediaItem() },
            )

        private val powerManager: PowerManager? =
            context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        private var currentWakeMode: Int = C.WAKE_MODE_LOCAL

        init {
            registerScreenReceiver()
            watchDownloads()
            watchNetworkHandoffs()
            player.addListener(
                object : Player.Listener {
                    override fun onIsPlayingChanged(isPlaying: Boolean) {
                        if (isPlaying) {
                            DiagnosticLogger.logMediaPlaying("player")
                            DiagnosticLogger.logFirstAudio(player.currentMediaItem?.mediaId)
                            startPositionTicker()
                        } else {
                            stopPositionTicker()
                        }
                        updateState()
                    }

                    override fun onPlaybackStateChanged(playbackState: Int) {
                        if (playbackState == Player.STATE_READY) {
                            cancelStallWatchdog()
                            recovery.cancel()
                            retriedMediaId = null
                            retryAttemptCount = 0
                            failedMediaId = null
                            stallRecoveriesForItem = 0
                            DiagnosticLogger.logMediaReady("player")
                        } else if (playbackState == Player.STATE_BUFFERING && player.playWhenReady) {
                            armStallWatchdog()
                        } else {
                            cancelStallWatchdog()
                        }
                        if (playbackState == Player.STATE_ENDED) sleepTimer.setPauseAtEndOfTrack(false)
                        updateState()
                    }

                    override fun onPlayWhenReadyChanged(
                        playWhenReady: Boolean,
                        reason: Int,
                    ) {
                        if (!playWhenReady) {
                            cancelStallWatchdog()
                            recovery.cancel()
                        } else if (player.playbackState == Player.STATE_BUFFERING) {
                            armStallWatchdog()
                        }
                        updateState()
                        if (reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM) {
                            sleepTimer.setPauseAtEndOfTrack(false)
                        }
                    }

                    override fun onPlaybackSuppressionReasonChanged(playbackSuppressionReason: Int) {
                        updateState()
                    }

                    override fun onPlayerError(error: PlaybackException) {
                        cancelStallWatchdog()
                        recovery.record(error, retryAttemptCount)
                        if (precision?.fallback(error) == true) {
                            player.prepare()
                            return
                        }
                        if (retryAfterStreamError(error)) return
                        reportPlaybackFailure(error)
                        updateState()
                    }

                    override fun onTracksChanged(tracks: Tracks) = updateState()

                    override fun onMediaItemTransition(
                        mediaItem: MediaItem?,
                        reason: Int,
                    ) {
                        val sameRecoveryItem = mediaItem?.mediaId != null && mediaItem.mediaId == retriedMediaId
                        if (!sameRecoveryItem) {
                            cancelStallWatchdog()
                            recovery.cancel()
                            retriedMediaId = null
                            retryAttemptCount = 0
                            failedMediaId = null
                            stallRecoveriesForItem = 0
                        }
                        updateWakeMode()
                        updateState()
                    }

                    override fun onPositionDiscontinuity(
                        oldPosition: Player.PositionInfo,
                        newPosition: Player.PositionInfo,
                        reason: Int,
                    ) = updateState()

                    override fun onRepeatModeChanged(repeatMode: Int) = updateState()

                    override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) = updateState()

                    override fun onVolumeChanged(volume: Float) {
                        _volume.value = volume.coerceIn(0f, 1f)
                    }
                },
            )
        }

        private fun startPlaybackService() {
            runCatching { context.startService(Intent(context, PlaybackService::class.java)) }
        }

        /** Where [trackId] was played from, or null when that isn't known. */
        fun sourceOf(trackId: String): String? = queueController.sourceOf(trackId)

        private fun registerScreenReceiver() {
            val filter =
                IntentFilter().apply {
                    addAction(Intent.ACTION_SCREEN_ON)
                    addAction(Intent.ACTION_SCREEN_OFF)
                }
            runCatching {
                ContextCompat.registerReceiver(
                    context,
                    object : BroadcastReceiver() {
                        override fun onReceive(
                            ctx: Context?,
                            intent: Intent?,
                        ) {
                            when (intent?.action) {
                                Intent.ACTION_SCREEN_ON -> {
                                    updateState()
                                    if (player.isPlaying) startPositionTicker()
                                }
                                Intent.ACTION_SCREEN_OFF -> {
                                    stopPositionTicker()
                                    updateWakeMode()
                                }
                            }
                        }
                    },
                    filter,
                    ContextCompat.RECEIVER_NOT_EXPORTED,
                )
            }
        }

        private fun isScreenInteractive(): Boolean = powerManager?.isInteractive != false

        private fun startPositionTicker() {
            tickerJob?.cancel()
            // With the screen off, Media3's MediaSession animates lock-screen progress natively from
            // playback speed + position; skip 500ms main-thread wakeups until ACTION_SCREEN_ON arrives.
            if (!isScreenInteractive()) {
                tickerJob = null
                return
            }
            tickerJob =
                scope.launch {
                    while (player.isPlaying && isScreenInteractive()) {
                        updateState()
                        updateWakeMode()
                        delay(POLL_INTERVAL_MS)
                    }
                }
        }

        private fun stopPositionTicker() {
            tickerJob?.cancel()
            tickerJob = null
        }

        private fun watchDownloads() {
            val dao = downloadedTrackDao ?: return
            scope.launch {
                val flow = withContext(Dispatchers.IO) { dao.get().getAllFlow() }
                flow.collect { list -> onDownloadsChanged(list.associate { it.songId to it.filePath }) }
            }
        }

        private fun onDownloadsChanged(files: Map<String, String>) =
            synchronized(queueController) {
                val changed =
                    (downloadedFiles.keys + files.keys).filter { downloadedFiles[it] != files[it] }.toSet()
                if (changed.isEmpty()) return@synchronized
                val removed = changed.filter { it !in files }.toSet()
                downloadedFiles.clear()
                downloadedFiles.putAll(files)
                val current = player.currentMediaItemIndex
                queueController.snapshot().forEachIndexed { index, track ->
                    if (track.id !in changed || index >= player.mediaItemCount) return@forEachIndexed
                    if (index != current) {
                        player.replaceMediaItem(index, track.toMediaItem())
                    } else if (track.id in removed && PlayerMediaBridge.isLocalMediaItem(player.currentMediaItem)) {
                        val position = player.currentPosition.coerceAtLeast(0L)
                        val playWhenReady = player.playWhenReady
                        player.replaceMediaItem(index, track.toMediaItem())
                        player.seekTo(index, position)
                        player.prepare()
                        player.playWhenReady = playWhenReady
                    }
                }
            }

        fun playTrack(track: Track) {
            cancelStallWatchdog()
            recovery.cancel()
            streamResolver.cancelAllPrebuffers()
            queueExecutor.playTrack(track)
        }

        fun setQueue(
            tracks: List<Track>,
            startIndex: Int = 0,
            source: String? = null,
        ) {
            cancelStallWatchdog()
            recovery.cancel()
            streamResolver.cancelAllPrebuffers()
            queueExecutor.setQueue(tracks, startIndex, source)
        }

        fun addToQueue(
            track: Track,
            beforeRadio: Boolean = true,
        ) = queueExecutor.addToQueue(track, beforeRadio)

        /** Autoplay's related songs: queued at the end and remembered as the radio. */
        fun addAutoplayTracks(tracks: List<Track>) = queueExecutor.addAutoplayTracks(tracks)

        /** Drops the radio songs still to come; autoplay then starts over from the current song. */
        fun removeUpcomingRadio() = queueExecutor.removeUpcomingRadio()

        fun addAllToQueue(tracks: List<Track>) = queueExecutor.addAllToQueue(tracks)

        fun playNext(track: Track) = queueExecutor.playNext(track)

        @Suppress("LongParameterList")
        fun restoreQueue(
            tracks: List<Track>,
            startIndex: Int = 0,
            positionMs: Long = 0L,
            repeatMode: RepeatMode = RepeatMode.OFF,
            shuffleEnabled: Boolean = false,
            radioIds: Set<String> = emptySet(),
        ) {
            queueExecutor.restoreQueue(tracks, startIndex, positionMs, repeatMode, shuffleEnabled, radioIds)
            warmCurrent()
        }

        /**
         * Fetches the restored song's stream link in the background, so the first tap on play only has to start
         * the audio (finding the link can take a few seconds when YouTube's quick method is refused).
         */
        private fun warmCurrent() {
            val track = queueController.getOrNull(player.currentMediaItemIndex) ?: return
            if (downloadedFiles.containsKey(track.id)) return
            val fresh = track.copy(streamUrl = null)
            scope.launch(Dispatchers.IO) { runCatching { streamResolver.warmTracks(listOf(fresh), 1) } }
        }

        fun play() {
            cancelStallWatchdog()
            recovery.cancel()
            if (player.playbackState == Player.STATE_ENDED) player.seekToDefaultPosition()
            val index = player.currentMediaItemIndex
            val track = queueController.getOrNull(index)
            if (player.playbackState == Player.STATE_IDLE && player.mediaItemCount > 0) {
                retryAttemptCount = 0
                stallRecoveriesForItem = 0
                if (track != null && failedMediaId == track.id) {
                    failedMediaId = null
                    if (track.providerId == "local") {
                        startPlaybackService()
                        player.playWhenReady = true
                        recovery.rescue(
                            track = track,
                            index = index,
                            failed = ::reportPlaybackFailure,
                            onRescued = { online ->
                                _messages.tryEmit("Playing online version of \"${online.title}\"")
                                updateState()
                            },
                        )
                        return
                    }
                    recovery.retryConnectionAtCurrentPosition(track, index, evictCache = true)
                    startPlaybackService()
                    player.play()
                    return
                }
                player.prepare()
            } else if (isStalledWhileBuffering(track)) {
                // Tapping Play while visibly stalled in STATE_BUFFERING forces a clean recovery at current position.
                stallRecoveriesForItem = 0
                recovery.recoverAtCurrentPosition(track!!, index, reason = "manual_play_while_buffering")
                return
            }
            if (player.mediaItemCount > 0) startPlaybackService()
            player.play()
        }

        private fun isStalledWhileBuffering(track: Track?): Boolean {
            val remoteBuffering =
                player.playbackState == Player.STATE_BUFFERING &&
                    player.playWhenReady &&
                    track != null &&
                    track.providerId != "local"
            val stalledLongEnough =
                bufferingStartedAtMs > 0L &&
                    System.currentTimeMillis() - bufferingStartedAtMs >= MANUAL_UNSTUCK_THRESHOLD_MS
            return remoteBuffering && stalledLongEnough
        }

        fun pause() {
            cancelStallWatchdog()
            recovery.cancel()
            player.pause()
        }

        fun seekTo(positionMs: Long) {
            val clamped = positionMs.coerceAtLeast(0L)
            val index = player.currentMediaItemIndex
            val track = queueController.getOrNull(index)
            seekGeneration++
            cancelStallWatchdog()
            recovery.cancel()
            streamResolver.cancelAllPrebuffers()
            DiagnosticLogger.logStreamSeek(
                posMs = player.currentPosition.coerceAtLeast(0L),
                targetMs = clamped,
                bufMs = player.bufferedPosition.coerceAtLeast(0L),
                reason = if (player.playbackState == Player.STATE_IDLE) "seek_from_idle" else "user_seek",
            )
            player.seekTo(clamped)
            if (player.playbackState == Player.STATE_IDLE && player.mediaItemCount > 0 && track != null) {
                retryAttemptCount = 0
                stallRecoveriesForItem = 0
                if (failedMediaId == track.id && track.providerId != "local") {
                    failedMediaId = null
                    recovery.retryConnectionAtCurrentPosition(track, index, evictCache = false)
                    return
                }
                player.prepare()
            } else if (player.playbackState == Player.STATE_BUFFERING && player.playWhenReady) {
                armStallWatchdog()
            }
        }

        fun skipToIndex(index: Int) = queueExecutor.skipToIndex(index)

        fun skipToNext() = queueExecutor.skipToNext()

        fun nextTrack(): Track? = queueController.getOrNull(player.nextMediaItemIndex)

        fun previousTrack(): Track? = queueController.getOrNull(player.previousMediaItemIndex)

        fun playForward(track: Track) = queueExecutor.playForward(track)

        fun skipToPrevious() = queueExecutor.skipToPrevious()

        fun currentPositionMs(): Long = player.currentPosition.coerceAtLeast(0L)

        fun currentIndex(): Int = if (queueController.isEmpty()) -1 else player.currentMediaItemIndex

        fun playBeforeCurrent(track: Track) = queueExecutor.playBeforeCurrent(track)

        fun setRepeatMode(mode: RepeatMode) {
            player.repeatMode =
                when (mode) {
                    RepeatMode.OFF -> Player.REPEAT_MODE_OFF
                    RepeatMode.ONE -> Player.REPEAT_MODE_ONE
                    RepeatMode.ALL -> Player.REPEAT_MODE_ALL
                }
            updateState()
        }

        fun toggleShuffle() = queueExecutor.toggleShuffle()

        fun moveTrack(
            fromIndex: Int,
            toIndex: Int,
        ) = queueExecutor.moveTrack(fromIndex, toIndex)

        fun removeFromQueue(index: Int) = queueExecutor.removeFromQueue(index)

        fun refreshTracks(fresh: Map<String, Track>) = queueExecutor.refreshTracks(fresh)

        fun insertAt(
            index: Int,
            track: Track,
        ) = queueExecutor.insertAt(index, track)

        fun clearQueue() = queueExecutor.clearQueue()

        fun setPauseAtEndOfTrack(enabled: Boolean) = sleepTimer.setPauseAtEndOfTrack(enabled)

        fun startSleepTimer(minutes: Int) = sleepTimer.startSleepTimer(minutes)

        fun cancelSleepTimer() = sleepTimer.cancelSleepTimer()

        private fun updateWakeMode() {
            val local = PlayerMediaBridge.isLocalMediaItem(player.currentMediaItem)
            val fullyBuffered = player.duration > 0L && player.bufferedPercentage >= FULLY_BUFFERED_PCT
            val desired = if (local || fullyBuffered) C.WAKE_MODE_LOCAL else C.WAKE_MODE_NETWORK
            if (desired != currentWakeMode) {
                currentWakeMode = desired
                player.setWakeMode(desired)
            }
        }

        private fun updateState() {
            val state = PlayerMediaBridge.buildPlaybackState(player, queueController, formatResolver)
            _playbackState.value = state
        }

        private fun reportPlaybackFailure(error: PlaybackException? = null) {
            val track = queueController.getOrNull(player.currentMediaItemIndex)
            val botCheckMessage = PlayerMediaBridge.botCheckFailureMessage(error)
            if (botCheckMessage != null) {
                retryAttemptCount = 0
                failedMediaId = track?.id
                _messages.tryEmit(botCheckMessage)
                return
            }
            if (recovery.defer(track)) return
            val title = track?.title ?: "this song"
            // Stay on the current song instead of skipping away to a different track; allow immediate retry on tap.
            retryAttemptCount = 0
            failedMediaId = track?.id
            _messages.tryEmit("Couldn't play \"$title\" — tap play to retry")
        }

        private fun watchNetworkHandoffs() {
            val connections = networkMonitor?.connections ?: return
            scope.launch {
                connections.drop(1).collect { generation ->
                    onValidatedNetworkChanged(generation)
                }
            }
        }

        /**
         * Event-driven recovery on validated network transition (e.g. poor mobile -> Wi-Fi):
         * resets exhausted retry budgets and immediately recovers failed or stalled playback at
         * the exact current/seek position while leaving healthy playing or paused playback untouched.
         */
        internal fun onValidatedNetworkChanged(generation: Long) {
            retryAttemptCount = 0
            stallRecoveriesForItem = 0
            recovery.resetBudget()
            val index = player.currentMediaItemIndex
            val track = queueController.getOrNull(index) ?: return
            if (track.providerId == "local" || !player.playWhenReady) return
            val failed = player.playbackState == Player.STATE_IDLE && (failedMediaId == track.id || recovery.isPending)
            val stalled =
                player.playbackState == Player.STATE_BUFFERING &&
                    !PlayerMediaBridge.isLocalMediaItem(player.currentMediaItem)
            if (failed || stalled) {
                failedMediaId = null
                retriedMediaId = track.id
                recovery.recoverAtCurrentPosition(track, index, reason = "network_handoff:$generation")
            }
        }

        private fun armStallWatchdog(preserveStartTime: Boolean = false) {
            val previousStart = if (preserveStartTime) bufferingStartedAtMs else 0L
            cancelStallWatchdog()
            val index = player.currentMediaItemIndex
            val track = queueController.getOrNull(index) ?: return
            if (track.providerId == "local" || PlayerMediaBridge.isLocalMediaItem(player.currentMediaItem)) return
            bufferingStartedAtMs = if (previousStart > 0L) previousStart else System.currentTimeMillis()
            val startBuf = player.bufferedPosition
            val startPos = player.currentPosition
            val expectedItem = player.currentMediaItem
            val expectedSeekGen = seekGeneration
            stallWatchdogJob =
                scope.launch {
                    delay(STALL_WATCHDOG_MS)
                    if (!isSameBufferingLoad(expectedItem, index, expectedSeekGen)) return@launch
                    handleBufferingWatchdogTick(track, index, startPos, startBuf)
                }
        }

        private fun isSameBufferingLoad(
            expectedItem: MediaItem?,
            expectedIndex: Int,
            expectedSeekGen: Int,
        ): Boolean =
            player.playWhenReady &&
                player.playbackState == Player.STATE_BUFFERING &&
                player.currentMediaItem == expectedItem &&
                player.currentMediaItemIndex == expectedIndex &&
                expectedSeekGen == seekGeneration

        private fun handleBufferingWatchdogTick(
            track: Track,
            index: Int,
            startPos: Long,
            startBuf: Long,
        ) {
            if (player.bufferedPosition > startBuf || player.currentPosition != startPos) {
                armStallWatchdog(preserveStartTime = false)
                return
            }
            if (shouldWaitForActiveResolve(track.id, startPos, startBuf)) {
                armStallWatchdog(preserveStartTime = true)
                return
            }
            if (stallRecoveriesForItem >= MAX_STALL_RECOVERIES) {
                player.stop()
                reportPlaybackFailure()
                updateState()
                return
            }
            stallRecoveriesForItem++
            retriedMediaId = track.id
            recovery.recoverAtCurrentPosition(track, index, reason = "buffering_stall_$stallRecoveriesForItem")
        }

        private fun shouldWaitForActiveResolve(
            trackId: String,
            startPos: Long,
            startBuf: Long,
        ): Boolean {
            if (startPos != 0L || startBuf != 0L) return false
            val waitedMs = System.currentTimeMillis() - bufferingStartedAtMs
            return streamResolver.isResolving(trackId) && waitedMs < MAX_INITIAL_RESOLVE_WAIT_MS
        }

        private fun cancelStallWatchdog() {
            stallWatchdogJob?.cancel()
            stallWatchdogJob = null
            bufferingStartedAtMs = 0L
        }

        private fun retryAfterStreamError(error: PlaybackException): Boolean =
            synchronized(queueController) {
                val retryable = PlayerMediaBridge.isRetryableError(error)
                val index = player.currentMediaItemIndex
                val track = queueController.getOrNull(index)
                if (!retryable || track == null) return@synchronized false
                if (retriedMediaId != track.id) {
                    retriedMediaId = track.id
                    retryAttemptCount = 0
                }
                if (retryAttemptCount >= MAX_TRACK_RETRIES) return@synchronized false
                retryAttemptCount++

                if (track.providerId == "local") {
                    rescueLocalTrack(track, index)
                } else if (isMissingDownloadError(error)) {
                    recoverMissingDownload(track, index)
                } else if (retryAttemptCount == 1 && PlayerMediaBridge.isConnectionError(error)) {
                    // Sequential invalidation before prepare; preserve valid cached spans on first transient error.
                    recovery.retryConnectionAtCurrentPosition(track, index, evictCache = false)
                } else if (retryAttemptCount == 1) {
                    recovery.retryFormat(track, index, error, retryAttemptCount)
                } else {
                    val attempt = retryAttemptCount
                    recovery.retry(track, attempt) {
                        if (attempt >= MAX_TRACK_RETRIES) {
                            recovery.rescue(track, index, ::reportPlaybackFailure)
                        } else {
                            recovery.retryFormat(track, index, error, attempt)
                        }
                    }
                }
                true
            }

        private fun rescueLocalTrack(
            track: Track,
            index: Int,
        ) {
            recovery.rescue(
                track = track,
                index = index,
                failed = ::reportPlaybackFailure,
                onRescued = { online ->
                    _messages.tryEmit("Playing online version of \"${online.title}\"")
                    updateState()
                },
            )
        }

        private fun isMissingDownloadError(error: PlaybackException): Boolean {
            if (!PlayerMediaBridge.isLocalMediaItem(player.currentMediaItem)) return false
            return error.errorCode == PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND ||
                error.errorCode == PlaybackException.ERROR_CODE_IO_NO_PERMISSION ||
                error.errorCode == PlaybackException.ERROR_CODE_IO_UNSPECIFIED
        }

        private fun recoverMissingDownload(
            track: Track,
            index: Int,
        ) {
            // Downloaded file was deleted from disk: drop stale record and switch seamlessly to online stream.
            downloadedFiles.remove(track.id)
            downloadedTrackDao?.let { dao ->
                scope.launch(Dispatchers.IO) { runCatching { dao.get().deleteById(track.id) } }
            }
            val online = track.copy(streamUrl = null)
            queueController.replaceTrackAt(index, online)
            PlayerMediaBridge.retryAtCurrentPosition(
                player,
                index,
                PlayerMediaBridge.buildMediaItem(online, downloadedPath = null),
            )
            _messages.tryEmit("Download removed — streaming \"${online.title}\" online")
            updateState()
        }

        private fun Track.toMediaItem(): MediaItem {
            val path = downloadedFiles[id]
            val validPath =
                if (path != null && !isDownloadPathAvailable(path)) {
                    downloadedFiles.remove(id)
                    downloadedTrackDao?.let { dao ->
                        scope.launch(Dispatchers.IO) { runCatching { dao.get().deleteById(id) } }
                    }
                    null
                } else {
                    path
                }
            return PlayerMediaBridge.buildMediaItem(this, validPath)
        }

        private fun isDownloadPathAvailable(path: String): Boolean =
            if (path.startsWith("content://")) {
                runCatching {
                    context.contentResolver
                        .openAssetFileDescriptor(android.net.Uri.parse(path), "r")
                        ?.use { it.length != 0L } == true
                }.getOrDefault(false)
            } else {
                val file = java.io.File(path)
                file.isFile && file.canRead() && file.length() > 0L
            }

        companion object {
            private const val POLL_INTERVAL_MS = 500L
            private const val FULLY_BUFFERED_PCT = 99
            private const val MESSAGE_BUFFER = 4
            private const val MAX_TRACK_RETRIES = 3
            private const val MAX_STALL_RECOVERIES = 2
            private const val STALL_WATCHDOG_MS = 12_000L
            private const val MAX_INITIAL_RESOLVE_WAIT_MS = 24_000L
            private const val MANUAL_UNSTUCK_THRESHOLD_MS = 3_000L

            fun codecLabel(mime: String): String = TrackFormatResolver.codecLabel(mime)

            fun bitDepthOf(pcmEncoding: Int): Int? = TrackFormatResolver.bitDepthOf(pcmEncoding)
        }
    }

internal const val QUEUED_SOURCE = "Queue"
internal const val HISTORY_SOURCE = "Recently played"
