@file:Suppress("ForbiddenImport", "TooManyFunctions", "LongParameterList")

package com.clibeats.presentation.settings

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.clibeats.data.backup.LibrarySnapshotManager
import com.clibeats.data.cache.CacheUsage
import com.clibeats.data.cache.MediaCaches
import com.clibeats.data.download.TrackDownloadManager
import com.clibeats.data.local.dao.DownloadedSongItem
import com.clibeats.data.playlist.PlaylistExchangeManager
import com.clibeats.data.preferences.AppPreferences
import com.clibeats.data.scan.LocalMusicScanner
import com.clibeats.data.scan.ScanStatus
import com.clibeats.domain.repository.PlaybackRepository
import com.clibeats.domain.repository.SongRepository
import com.clibeats.presentation.component.Notices
import com.clibeats.presentation.component.attempt
import com.clibeats.presentation.theme.Accent
import com.clibeats.presentation.theme.AccentColor
import com.clibeats.presentation.theme.CliBeatsThemeMode
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.File
import javax.inject.Inject

@Suppress("LargeClass")
@HiltViewModel
class SettingsViewModel
    @Inject
    constructor(
        private val appPreferences: AppPreferences,
        private val playlistExchangeManager: PlaylistExchangeManager,
        private val songRepository: SongRepository,
        private val snapshotManager: LibrarySnapshotManager? = null,
        private val localMusicScanner: LocalMusicScanner? = null,
        private val mediaCaches: MediaCaches? = null,
        private val playbackRepository: PlaybackRepository? = null,
        private val downloadManager: TrackDownloadManager? = null,
        private val onlineLyrics: com.clibeats.data.lyrics.online.OnlineLyricsRepository? = null,
        private val storageInspector: com.clibeats.data.cache.AppStorageInspector? = null,
        private val playbackDndController: com.clibeats.playback.PlaybackDndController? = null,
        private val notices: Notices = Notices(),
        private val youTubeAuthStore: com.clibeats.data.auth.YouTubeAuthStore? = null,
        private val youTubeMusicProvider: com.clibeats.data.provider.YouTubeMusicProvider? = null,
        val dailyUsage: com.clibeats.data.repository.DailyUsage? = null,
        private val homeFeedRepository: com.clibeats.data.home.HomeFeedRepository? = null,
        private val historyRepository: com.clibeats.domain.repository.HistoryRepository? = null,
    ) : ViewModel() {
        val historyTotalCount: StateFlow<Int> =
            (historyRepository?.getHistoryCountAsFlow() ?: flowOf(0))
                .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), 0)

        val historyOnlineCount: StateFlow<Int> =
            (historyRepository?.getOnlineHistoryCountAsFlow() ?: flowOf(0))
                .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), 0)

        val historyLocalCount: StateFlow<Int> =
            (historyRepository?.getLocalHistoryCountAsFlow() ?: flowOf(0))
                .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), 0)

        val recentSearchCount: StateFlow<Int> =
            appPreferences.recentSearchTracks
                .map { it.size }
                .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), 0)

        fun clearAllPlaybackHistory() {
            viewModelScope.launch {
                notices.confirm("Playback history cleared") {
                    val now = System.currentTimeMillis()
                    historyRepository?.clearAllHistory()
                    appPreferences.setHomeRecentsClearedAt(now)
                    appPreferences.setLibraryHistoryClearedAt(now)
                    appPreferences.clearMostPlayed(now)
                    playbackRepository?.clearPlayedHistoryBackStack()
                }
            }
        }

        fun clearOnlinePlaybackHistory() {
            viewModelScope.launch {
                notices.confirm("Online playback history cleared") {
                    historyRepository?.clearOnlineHistory()
                    appPreferences.setLibraryHistoryClearedAt(System.currentTimeMillis())
                }
            }
        }

        fun clearLocalPlaybackHistory() {
            viewModelScope.launch {
                notices.confirm("Local playback history cleared") {
                    historyRepository?.clearLocalHistory()
                }
            }
        }

        fun clearRecentlyPlayed() {
            viewModelScope.launch {
                notices.confirm("Recently played cleared") {
                    appPreferences.setHomeRecentsClearedAt(System.currentTimeMillis())
                }
            }
        }

        fun clearRecentSearches() {
            viewModelScope.launch {
                notices.confirm("Search history cleared") {
                    appPreferences.clearRecentSearchTracks()
                }
            }
        }

        val shareAnonymizedData: StateFlow<Boolean> =
            dailyUsage?.enabledFlow ?: MutableStateFlow(false)

        val isAnonymizedDataAvailable: Boolean
            get() = dailyUsage?.isAvailable == true

        fun setShareAnonymizedData(enabled: Boolean) {
            dailyUsage?.enabled = enabled
        }

        val youTubeAccount: StateFlow<com.clibeats.data.auth.YouTubeAccountSession?> =
            youTubeAuthStore?.session ?: MutableStateFlow(null)

        fun onYouTubeSignedIn(session: com.clibeats.data.auth.YouTubeAccountSession) {
            val store = youTubeAuthStore ?: return
            if (!store.save(session)) {
                notices.error("Sign-in session incomplete — please try again")
                return
            }
            youTubeMusicProvider?.onAuthChanged()
            homeFeedRepository?.clearDayCache()
            notices.show("Signed in to YouTube Music")
            viewModelScope.launch {
                val profile = runCatching { youTubeMusicProvider?.fetchAccountProfile() }.getOrNull()
                if (profile != null) {
                    store.updateProfile(profile.first, profile.second, profile.third)
                }
            }
        }

        fun signOutYouTube() {
            youTubeAuthStore?.clear()
            runCatching {
                android.webkit.CookieManager.getInstance().removeAllCookies(null)
                android.webkit.CookieManager.getInstance().flush()
            }
            youTubeMusicProvider?.onAuthChanged()
            homeFeedRepository?.clearDayCache()
            notices.show("Signed out of YouTube Music")
        }

        private val _appStorage = MutableStateFlow<com.clibeats.data.cache.AppStorage?>(null)

        /** Everything the app takes on the phone (Android's App info total, split up); null until measured. */
        val appStorage: StateFlow<com.clibeats.data.cache.AppStorage?> = _appStorage.asStateFlow()

        /** Measures the app's storage again (opening Storage & cache, after clearing something). */
        fun refreshStorage() {
            val inspector = storageInspector ?: return
            viewModelScope.launch {
                runCatching { mediaCaches?.refreshUsage() }
                _appStorage.value = runCatching { inspector.measure(lyricsBytes.value) }.getOrNull()
            }
        }

        /** Deletes covers taken from local files and rescans, which reads them again (smaller). */
        fun clearLocalCovers() {
            viewModelScope.launch {
                storageInspector?.clearLocalCovers()
                refreshStorage()
                // Songs whose cover file is gone have it read again from the file.
                scanAllFolders()
                refreshStorage()
            }
        }

        fun clearTempFiles() {
            viewModelScope.launch {
                storageInspector?.clearTempFiles()
                refreshStorage()
            }
        }

        /** Saved lyrics: songs, bytes, and the most kept (downloaded songs always keep theirs). */
        val lyricsCount: StateFlow<Int> =
            (onlineLyrics?.savedCount ?: flowOf(0)).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), 0)
        val lyricsBytes: StateFlow<Long> =
            (onlineLyrics?.savedBytes ?: flowOf(0L))
                .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), 0L)
        val lyricsLimit: Int get() = onlineLyrics?.savedLimit ?: 0

        fun clearLyrics() {
            viewModelScope.launch { notices.confirm("Lyrics cache cleared") { onlineLyrics?.clearSaved() } }
        }

        val cacheUsage: StateFlow<CacheUsage> = mediaCaches?.usage ?: MutableStateFlow(CacheUsage())

        val downloadedSongItems: StateFlow<List<DownloadedSongItem>> =
            (downloadManager?.getDownloadedSongItems() ?: flowOf(emptyList()))
                .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), emptyList())

        val downloadedBytes: StateFlow<Long> =
            (downloadManager?.getTotalDownloadedSizeBytes() ?: flowOf(0L))
                .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), 0L)

        fun deleteDownload(
            songId: String,
            deleteFile: Boolean = true,
        ) {
            viewModelScope.launch {
                val msg = if (deleteFile) "Deleted download" else "Removed from Downloaded · file kept"
                notices.confirm(msg) {
                    if (deleteFile) {
                        downloadManager?.deleteDownload(songId)
                    } else {
                        downloadManager?.deleteDownload(songId, deleteFile = false)
                    }
                }
            }
        }

        fun clearAllDownloads(deleteFiles: Boolean = true) {
            viewModelScope.launch {
                val msg = if (deleteFiles) "Deleted all downloads" else "Cleared Downloaded list · files kept"
                notices.confirm(msg) {
                    if (deleteFiles) {
                        downloadManager?.deleteAllDownloads()
                    } else {
                        downloadManager?.deleteAllDownloads(deleteFiles = false)
                    }
                }
            }
        }

        private val _movingFromCache = MutableStateFlow(false)
        val movingFromCache: StateFlow<Boolean> = _movingFromCache.asStateFlow()

        private val _moveMessage = MutableStateFlow<String?>(null)
        val moveMessage: StateFlow<String?> = _moveMessage.asStateFlow()

        fun clearMoveMessage() {
            _moveMessage.value = null
        }

        /** Copies downloaded songs (all, or [songId]) to [treeUri]; they stay downloaded in the app. */
        fun exportDownloads(
            treeUri: Uri,
            songId: String? = null,
        ) {
            runDownloadExport { manager, onProgress ->
                manager.exportDownloadsToFolder(treeUri, songId?.let(::setOf), onProgress)
            }
        }

        /** Copies downloaded songs (all, or [songId]) directly into `Internal Storage / Music / CLIBeats`. */
        fun exportDownloadsToDefaultFolder(songId: String? = null) {
            runDownloadExport(rescanLocalAfter = true) { manager, onProgress ->
                manager.exportDownloadsToDefaultMusicFolder(songId?.let(::setOf), onProgress)
            }
        }

        private fun runDownloadExport(
            rescanLocalAfter: Boolean = false,
            export: suspend (TrackDownloadManager, (String?) -> Unit) -> com.clibeats.data.download.ExportResult?,
        ) {
            val manager = downloadManager ?: return
            if (_movingFromCache.value) return
            viewModelScope.launch {
                _movingFromCache.value = true
                _moveMessage.value = null
                try {
                    val result = export(manager) { progress -> _moveMessage.value = progress }
                    _moveMessage.value = formatExportResult(result)
                    if (rescanLocalAfter && (result?.exportedCount ?: 0) > 0) {
                        scanAllFolders(force = false)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    _moveMessage.value = "Export failed"
                } finally {
                    _movingFromCache.value = false
                }
            }
        }

        private fun formatExportResult(result: com.clibeats.data.download.ExportResult?): String =
            when {
                result == null -> "Export failed"
                result.skippedCount > 0 && result.exportedCount == 0 && result.failedCount == 0 ->
                    "Already in ${result.folderLabel}"
                result.exportedCount == 0 && result.failedCount == 0 -> "No downloaded songs to export"
                else ->
                    buildString {
                        val songs = if (result.exportedCount == 1) "song" else "songs"
                        append("Exported ${result.exportedCount} $songs to ${result.folderLabel}")
                        if (result.redownloadedCount > 0) append(". ${result.redownloadedCount} re-downloaded in Opus")
                        if (result.skippedCount > 0) append(". ${result.skippedCount} already present")
                        if (result.failedCount > 0) append(". ${result.failedCount} failed")
                    }
            }

        val artworkCacheMb: StateFlow<Int> =
            appPreferences.artworkCacheMb.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), 128)

        init {
            viewModelScope.launch { runCatching { mediaCaches?.refreshUsage() } }
        }

        fun setSongCacheMb(mb: Int) {
            viewModelScope.launch {
                appPreferences.setCacheMaxMb(mb)
                runCatching { mediaCaches?.setSongLimitMb(mb) }
            }
        }

        fun setArtworkCacheMb(mb: Int) {
            viewModelScope.launch {
                appPreferences.setArtworkCacheMb(mb)
                runCatching { mediaCaches?.setArtworkLimitMb(mb) }
            }
        }

        fun clearSongCache() = clearCache(songs = true)

        fun clearArtworkCache() = clearCache(songs = false)

        private fun clearCache(songs: Boolean) {
            val caches = mediaCaches ?: return
            viewModelScope.launch {
                attempt {
                    fun bytes() = caches.usage.value.let { if (songs) it.songBytes else it.artworkBytes }
                    caches.refreshUsage()
                    val before = bytes()
                    if (songs) caches.clearSongs() else caches.clearArtwork()
                    val freed = formatSize((before - bytes()).coerceAtLeast(0L))
                    notices.show("Cache cleared · $freed freed")
                }.onFailure { notices.error("Couldn't clear cache") }
            }
        }

        val autoQueueRelated: StateFlow<Boolean> =
            appPreferences.autoQueueRelated
                .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), false)

        val automix: StateFlow<Boolean> =
            appPreferences.automix.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), false)

        fun setAutomix(on: Boolean) {
            viewModelScope.launch { appPreferences.setAutomix(on) }
        }

        val queueBeforeRadio: StateFlow<Boolean> =
            appPreferences.queueBeforeRadio.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), true)

        fun setQueueBeforeRadio(beforeRadio: Boolean) {
            viewModelScope.launch { appPreferences.setQueueBeforeRadio(beforeRadio) }
        }

        val playbackDnd: StateFlow<Boolean> =
            appPreferences.playbackDnd.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), false)

        fun setPlaybackDnd(on: Boolean) {
            viewModelScope.launch {
                appPreferences.setPlaybackDnd(on)
                playbackDndController?.sync()
            }
        }

        val batterySaver: StateFlow<Boolean> =
            appPreferences.batterySaver.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), false)

        fun setBatterySaver(on: Boolean) {
            viewModelScope.launch { appPreferences.setBatterySaver(on) }
        }

        fun hasDndPolicyAccess(): Boolean = playbackDndController?.hasPolicyAccess() ?: false

        fun dndPolicyAccessIntent(): android.content.Intent? = playbackDndController?.policyAccessIntent()

        fun syncPlaybackDnd() {
            playbackDndController?.sync()
        }

        val downloadTree = appPreferences.downloadTree

        fun chooseDownloadFolder(tree: Uri?) {
            viewModelScope.launch {
                appPreferences.setDownloadTree(tree?.toString())
                if (tree != null) scanAllFolders()
            }
        }

        val localMusicFolders: StateFlow<List<String>> =
            appPreferences.localMusicTreeUris
                .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), emptyList())

        val scanStatus: StateFlow<ScanStatus> = localMusicScanner?.status ?: MutableStateFlow(ScanStatus.Idle)

        /** Songs in the local library, read from the database so it's right after a restart too. */
        val localTrackCount: StateFlow<Int> =
            songRepository.getLocalTrackCountAsFlow()
                .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), 0)

        fun setAutoQueueRelated(enabled: Boolean) {
            viewModelScope.launch { appPreferences.setAutoQueueRelated(enabled) }
        }

        /** Adds a picked folder (permission already persisted by the screen) and rescans all folders. */
        fun onLocalFolderPicked(treeUri: Uri) {
            viewModelScope.launch {
                appPreferences.addLocalMusicTreeUri(treeUri.toString())
                scanAllFolders()
            }
        }

        /** Removes a folder (the screen releases its permission); its songs disappear on the rescan. */
        fun removeLocalFolder(uri: String) {
            viewModelScope.launch {
                if (appPreferences.downloadTree.first() == uri) {
                    appPreferences.setDownloadTree(null)
                }
                appPreferences.removeLocalMusicTreeUri(uri)
                scanAllFolders()
            }
        }

        fun rescanLocalMusic() {
            // Incremental rescan skips unchanged files for sub-second speed while catching all added,
            // modified, and deleted tracks immediately.
            viewModelScope.launch {
                val before = songRepository.getLocalTracksAsFlow().first().mapTo(hashSetOf()) { it.id }
                scanAllFolders(force = false)
                when (scanStatus.value) {
                    is ScanStatus.Done -> {
                        val after = songRepository.getLocalTracksAsFlow().first().mapTo(hashSetOf()) { it.id }
                        val added = after.count { it !in before }
                        val removed = before.count { it !in after }
                        val summary =
                            when {
                                added > 0 && removed > 0 -> "Scan complete · $added added, $removed removed"
                                added > 0 -> "Scan complete · $added new ${if (added == 1) "track" else "tracks"}"
                                removed > 0 -> "Scan complete · $removed removed"
                                else -> "Scan complete · library up to date"
                            }
                        notices.show(summary)
                    }
                    is ScanStatus.Failed -> notices.error("Library scan failed")
                    else -> Unit
                }
            }
        }

        private suspend fun scanAllFolders(force: Boolean = false) {
            val folders = appPreferences.localMusicTreeUris.first().map(Uri::parse)
            runCatching { downloadManager?.pruneMissingDownloads() }
            runCatching { localMusicScanner?.scan(folders, force = force) }
            // Songs already in the queue still hold their old details; show the rescanned ones.
            runCatching { playbackRepository?.refreshLocalTracks() }
        }

        val uiState: StateFlow<SettingsUiState> =
            combine(
                combine(
                    appPreferences.cacheMaxMb,
                    appPreferences.highQualityStreaming,
                    appPreferences.mirrorBackupsToDownloads,
                    appPreferences.themeMode,
                    appPreferences.accentColorName,
                ) { cacheMaxMb, highQuality, mirrorBackups, modeName, accentName ->
                    SettingsUiState(
                        cacheMaxMb = cacheMaxMb,
                        highQualityStreaming = highQuality,
                        mirrorBackupsToDownloads = mirrorBackups,
                        themeMode =
                            CliBeatsThemeMode.entries.firstOrNull { it.name == modeName }
                                ?: CliBeatsThemeMode.DARK,
                        accentColor = Accent.fromStored(accentName),
                    )
                },
                appPreferences.widgetStyle,
                appPreferences.widgetOpacityPercent,
                combine(
                    appPreferences.animatedCovers,
                    appPreferences.animatedBackground,
                ) { covers, bg -> covers to bg },
            ) { base, widgetStyle, opacity, (animatedCovers, animatedBackground) ->
                base.copy(
                    widgetStyle = widgetStyle,
                    widgetOpacityPercent = opacity,
                    animatedCovers = animatedCovers,
                    animatedBackground = animatedBackground,
                )
            }.stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(5_000L),
                initialValue = SettingsUiState(),
            )

        private val _exchangeMessage = MutableStateFlow<String?>(null)
        val exchangeMessage: StateFlow<String?> = _exchangeMessage.asStateFlow()

        fun setMirrorBackupsToDownloads(enabled: Boolean) {
            viewModelScope.launch {
                appPreferences.setMirrorBackupsToDownloads(enabled)
            }
        }

        val mobileStreamQuality: StateFlow<com.clibeats.domain.model.StreamQualityChoice> =
            appPreferences.mobileStreamQuality.stateIn(
                viewModelScope,
                SharingStarted.WhileSubscribed(5_000L),
                com.clibeats.domain.model.StreamQualityChoice.HIGH,
            )

        val wifiStreamQuality: StateFlow<com.clibeats.domain.model.StreamQualityChoice> =
            appPreferences.wifiStreamQuality.stateIn(
                viewModelScope,
                SharingStarted.WhileSubscribed(5_000L),
                com.clibeats.domain.model.StreamQualityChoice.HIGH,
            )

        fun setWifiStreamQuality(quality: com.clibeats.domain.model.StreamQualityChoice) {
            viewModelScope.launch { appPreferences.setWifiStreamQuality(quality) }
        }

        fun setMobileStreamQuality(quality: com.clibeats.domain.model.StreamQualityChoice) {
            viewModelScope.launch { appPreferences.setMobileStreamQuality(quality) }
        }

        fun setHighQualityStreaming(enabled: Boolean) {
            viewModelScope.launch {
                appPreferences.setHighQualityStreaming(enabled)
            }
        }

        /** Settings → Theme: the palette in use. */
        val themePalette: StateFlow<com.clibeats.presentation.theme.ThemePalette> =
            appPreferences.themePalette
                .map { com.clibeats.presentation.theme.ThemePalette.fromName(it) }
                .stateIn(viewModelScope, SharingStarted.Eagerly, com.clibeats.presentation.theme.ThemePalette.CLASSIC)

        /**
         * Picks a theme; its colour becomes the accent (Classic goes back to silver-white). The accent can
         * still be changed below afterwards.
         */
        fun setThemePalette(palette: com.clibeats.presentation.theme.ThemePalette) {
            viewModelScope.launch {
                appPreferences.setThemePalette(palette.name)
                val accent =
                    if (palette == com.clibeats.presentation.theme.ThemePalette.CLASSIC) {
                        AccentColor.WHITE.name
                    } else {
                        Accent.toHex(palette.swatch)
                    }
                appPreferences.setAccentColorName(accent)
            }
        }

        fun setThemeMode(mode: CliBeatsThemeMode) {
            viewModelScope.launch {
                appPreferences.setThemeMode(mode.name)
            }
        }

        fun setAccentColor(accent: AccentColor) {
            viewModelScope.launch {
                appPreferences.setAccentColorName(accent.name)
            }
        }

        /** A colour from the custom picker, saved as `#RRGGBB`. */
        fun setCustomAccent(color: androidx.compose.ui.graphics.Color) {
            viewModelScope.launch {
                appPreferences.setAccentColorName(Accent.toHex(color))
            }
        }

        fun setWidgetStyle(style: com.clibeats.domain.model.WidgetStyle) {
            viewModelScope.launch {
                appPreferences.setWidgetStyle(style)
            }
        }

        fun setWidgetOpacityPercent(opacity: Int) {
            viewModelScope.launch { appPreferences.setWidgetOpacityPercent(opacity) }
        }

        fun setAnimatedCovers(on: Boolean) {
            viewModelScope.launch { appPreferences.setAnimatedCovers(on) }
        }

        fun setAnimatedBackground(on: Boolean) {
            viewModelScope.launch { appPreferences.setAnimatedBackground(on) }
        }

        val waveformColor: StateFlow<com.clibeats.domain.model.WaveformColor> =
            appPreferences.waveformColor.stateIn(
                viewModelScope,
                SharingStarted.WhileSubscribed(5_000L),
                com.clibeats.domain.model.WaveformColor.WHITE,
            )

        val waveformHideControls: StateFlow<Boolean> =
            appPreferences.waveformHideControls.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), false)

        fun setWaveformColor(color: com.clibeats.domain.model.WaveformColor) {
            viewModelScope.launch { appPreferences.setWaveformColor(color) }
        }

        fun setWaveformHideControls(hide: Boolean) {
            viewModelScope.launch { appPreferences.setWaveformHideControls(hide) }
        }

        fun exportPlaylists(target: Uri) {
            viewModelScope.launch {
                _exchangeMessage.value =
                    playlistExchangeManager.export(target).fold(
                        onSuccess = { count -> "Exported $count playlist(s)" },
                        onFailure = { e -> "Export failed: ${e.message}" },
                    )
            }
        }

        fun importPlaylists(source: Uri) {
            viewModelScope.launch {
                _exchangeMessage.value =
                    playlistExchangeManager.import(source).fold(
                        onSuccess = { count -> "Imported $count tracks".also(notices::show) },
                        onFailure = { e -> "Import failed: ${e.message}" },
                    )
            }
        }

        fun clearExchangeMessage() {
            _exchangeMessage.value = null
        }

        /** File handed to the share sheet; cleared once the screen has launched the chooser. */
        private val _shareFile = MutableStateFlow<File?>(null)
        val shareFile: StateFlow<File?> = _shareFile.asStateFlow()

        private val _lastBackupAt = MutableStateFlow<Long?>(null)

        /** When the automatic backup was last saved (null: none yet). */
        val lastBackupAt: StateFlow<Long?> = _lastBackupAt.asStateFlow()

        fun refreshLastBackup() {
            val manager = snapshotManager ?: return
            viewModelScope.launch {
                _lastBackupAt.value =
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        manager.latestFile.takeIf { it.isFile && it.length() > 0L }?.lastModified()
                    }
            }
        }

        /** Saves a fresh automatic backup now (it replaces the previous one). */
        fun backUpNow() {
            val manager = snapshotManager ?: return
            viewModelScope.launch {
                val saved = manager.snapshotIfDue(force = true).getOrNull()
                _exchangeMessage.value =
                    if (saved != null) "Backup saved".also(notices::show) else "Nothing to back up yet"
                refreshLastBackup()
            }
        }

        /** Takes a fresh snapshot and exposes it for ACTION_SEND (Drive, email, nearby, ...). */
        fun shareSnapshot() {
            val manager = snapshotManager ?: return
            viewModelScope.launch {
                manager.snapshotIfDue(force = true)
                val shared = manager.prepareShareFile()
                _shareFile.value = shared
                if (shared == null) {
                    _exchangeMessage.value =
                        "Nothing to share yet: save a song or create a playlist first"
                }
            }
        }

        fun clearShareFile() {
            _shareFile.value = null
        }
    }
