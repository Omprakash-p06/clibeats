@file:Suppress("ForbiddenImport")

package com.clibeats

import android.app.Application
import android.net.Uri
import coil.ImageLoader
import coil.ImageLoaderFactory
import com.clibeats.data.backup.LibrarySnapshotManager
import com.clibeats.data.preferences.AppPreferences
import com.clibeats.data.scan.LocalMusicScanner
import com.clibeats.presentation.widget.WidgetUpdateCoordinator
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltAndroidApp
class CLIBeatsApp :
    Application(),
    ImageLoaderFactory {
    // Use the tuned Hilt ImageLoader (memory + disk cache) for every AsyncImage.
    @Inject lateinit var imageLoader: dagger.Lazy<ImageLoader>

    @Inject lateinit var snapshotManager: LibrarySnapshotManager

    @Inject lateinit var widgetUpdateCoordinator: WidgetUpdateCoordinator

    @Inject lateinit var networkMonitor: com.clibeats.data.network.NetworkMonitor

    @Inject lateinit var networkHandoffCoordinator: com.clibeats.data.network.NetworkHandoffCoordinator

    // Eagerly initialize audio controllers at app startup so cold-starting PlaybackService
    // after tapping a song never mutates ExoPlayer's trackSelectionParameters mid-playback.
    @Inject lateinit var audioOffloadController: com.clibeats.playback.AudioOffloadController

    @Inject lateinit var equalizerController: com.clibeats.playback.EqualizerController

    @Inject lateinit var automixController: com.clibeats.playback.AutomixController

    @Inject lateinit var appPreferences: AppPreferences

    @Inject lateinit var localMusicScanner: LocalMusicScanner

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        // Before any YouTube request: charts and results follow the country the phone is in,
        // and YouTube API + googlevideo share consistent per-network IP address family pinning.
        com.clibeats.data.provider.dto.UserLocale.detectFrom(this)
        com.clibeats.data.network.YouTubeAddressFamily.install(this)
        com.clibeats.data.network.YouTubeAddressFamily.networkKey = { networkMonitor.activeNetworkKey() }
        networkHandoffCoordinator.start()
        widgetUpdateCoordinator.startIfWidgetsPlaced()
        // Daily, silent safety net so an uninstall/reinstall doesn't lose the library.
        appScope.launch { runCatching { snapshotManager.snapshotIfDue() } }
        // Fast incremental local scan on launch: skips unchanged files while picking up new exports
        // and pruning deleted or ghost MediaStore entries automatically.
        appScope.launch {
            runCatching {
                val folders = appPreferences.localMusicTreeUris.first().map(Uri::parse)
                if (folders.isNotEmpty()) localMusicScanner.scan(folders, force = false)
            }
        }
    }

    override fun newImageLoader(): ImageLoader = imageLoader.get()
}
