@file:Suppress("ForbiddenImport")

package com.clibeats.playback

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.ResolvingDataSource
import com.clibeats.data.local.dao.DownloadedTrackDao
import com.clibeats.domain.model.Track
import kotlinx.coroutines.runBlocking
import java.io.File
import java.io.IOException

/**
 * Lazily turns `clibeats://track?p=<providerId>&id=<trackId>` placeholder URIs into real
 * stream URLs when ExoPlayer opens the item. Runs on ExoPlayer's loader thread, so
 * blocking here never touches the main thread.
 *
 * Priority order:
 * 1. Durable offline downloads ([DownloadedTrackDao])
 * 2. Fresh remote resolution via [StreamResolver] (buffered through Media3's SimpleCache)
 */
@OptIn(UnstableApi::class)
class TrackUriResolver(
    private val streamResolver: dagger.Lazy<StreamResolver>,
    private val downloadedTrackDao: dagger.Lazy<DownloadedTrackDao>? = null,
    private val pinnedTier: Lazy<com.clibeats.domain.model.StreamTier>? = null,
    private val isDownloadAvailable: (String) -> Boolean = ::defaultFileAvailable,
) : ResolvingDataSource.Resolver {
    private val lastPlaceholderUri = ThreadLocal<Uri?>()

    override fun resolveDataSpec(dataSpec: DataSpec): DataSpec {
        val placeholder = extractPlaceholderUri(dataSpec)
        if (placeholder == null) {
            lastPlaceholderUri.remove()
            return attachDirectHttpHeaders(dataSpec)
        }
        lastPlaceholderUri.set(placeholder)
        val (resolvedUri, mediaHeaders) = resolvePlaceholder(placeholder, dataSpec)
        return if (mediaHeaders.isNotEmpty() && resolvedUri.scheme?.startsWith("http") == true) {
            dataSpec.buildUpon()
                .setUri(resolvedUri)
                .setHttpRequestHeaders(dataSpec.httpRequestHeaders + mediaHeaders)
                .build()
        } else {
            dataSpec.withUri(resolvedUri)
        }
    }

    private fun attachDirectHttpHeaders(dataSpec: DataSpec): DataSpec {
        if (dataSpec.uri.scheme?.startsWith("http") != true) return dataSpec
        val urlHeaders =
            com.clibeats.data.provider.youtube.YouTubeMediaHeaders.headersFor(dataSpec.uri.toString())
        val merged = urlHeaders + dataSpec.httpRequestHeaders
        return if (merged != dataSpec.httpRequestHeaders) {
            dataSpec.buildUpon().setHttpRequestHeaders(merged).build()
        } else {
            dataSpec
        }
    }

    private fun resolvePlaceholder(
        placeholder: Uri,
        dataSpec: DataSpec,
    ): Pair<Uri, Map<String, String>> {
        val providerId = placeholder.getQueryParameter("p").orEmpty()
        val trackId = placeholder.getQueryParameter("id") ?: throw IOException("Missing track id in $placeholder")
        val title = placeholder.getQueryParameter("t").orEmpty()
        val artist = placeholder.getQueryParameter("a").orEmpty()
        val recovery = isRecovery(dataSpec.uri) || isRecovery(placeholder)

        return runBlocking {
            val downloads = downloadedTrackDao.takeUnless { recovery }
            downloads?.get()?.getById(trackId)?.let { entity ->
                if (isDownloadAvailable(entity.filePath)) {
                    val uri =
                        if (entity.filePath.startsWith("content://")) {
                            Uri.parse(entity.filePath)
                        } else {
                            Uri.fromFile(File(entity.filePath))
                        }
                    return@runBlocking uri to emptyMap()
                }
                // File was deleted externally; drop the stale DB row and seamlessly fall back online.
                runCatching { downloads.get().deleteById(trackId) }
            }
            resolveRemoteStream(trackId, providerId, title, artist, recovery, dataSpec.position)
        } ?: throw IOException("No stream URL for $trackId")
    }

    @Suppress("LongParameterList")
    private suspend fun resolveRemoteStream(
        trackId: String,
        providerId: String,
        title: String,
        artist: String,
        recovery: Boolean,
        position: Long,
    ): Pair<Uri, Map<String, String>>? =
        runCatching {
            val startMs = System.currentTimeMillis()
            val track = placeholderTrack(trackId, providerId, title, artist)
            val resolver = streamResolver.get()
            resolver.cancelPrebuffer(trackId)
            resolver.resolveAtTier(track, pinnedTier?.value).streamUrl?.let { url ->
                val elapsed = (System.currentTimeMillis() - startMs).coerceAtLeast(0L)
                com.clibeats.util.DiagnosticLogger.logResolveLatency(trackId, providerId, elapsed)
                if (!recovery && !resolver.rememberPlaybackBitrate(track, url, pinnedTier?.value)) {
                    if (position == 0L) {
                        resolver.evictFailedStream(track.id)
                        resolver.rememberPlaybackBitrate(track, url, pinnedTier?.value)
                    } else {
                        throw StreamVariantChanged()
                    }
                }
                Uri.parse(url) to resolver.mediaHeadersFor(track, url)
            }
        }.getOrElse { error -> throwLookupError(error) }

    /**
     * Never report transient, IP-locked signed `googlevideo.com` URLs back to Media3's
     * [androidx.media3.datasource.cache.CacheDataSource] as `exo_redir`: keeping the stable
     * `clibeats://track?...` URI ensures every uncached seek or post-handoff open re-enters
     * [resolveDataSpec] (returning cached fresh URLs in 0 ms or refreshing expired/handoff URLs).
     */
    override fun resolveReportedUri(uri: Uri): Uri =
        if (uri.scheme == "http" || uri.scheme == "https") {
            lastPlaceholderUri.get() ?: uri
        } else {
            uri
        }

    private fun throwLookupError(error: Throwable): Nothing =
        when {
            error is kotlinx.coroutines.CancellationException || error is StreamVariantChanged -> throw error
            error is com.clibeats.domain.model.PlaybackException.BotCheckFailed ->
                throw StreamBotCheckFailed(error.message, error)
            error.cause is com.clibeats.domain.model.PlaybackException.BotCheckFailed ->
                throw StreamBotCheckFailed(error.cause?.message ?: error.message.orEmpty(), error)
            else -> throw StreamLookupFailed(error)
        }

    private fun extractPlaceholderUri(dataSpec: DataSpec): Uri? =
        if (dataSpec.uri.scheme == SCHEME) {
            dataSpec.uri
        } else {
            dataSpec.key
                ?.takeIf { it.startsWith("$SCHEME://") }
                ?.substringBefore('#')
                ?.let { runCatching { Uri.parse(it) }.getOrNull() }
                ?.takeIf { it.scheme == SCHEME }
        }

    companion object {
        const val SCHEME = "clibeats"

        fun isRecovery(uri: Uri?): Boolean = uri?.scheme == SCHEME && uri.getQueryParameter("recovery") == "1"

        fun placeholderUri(
            track: Track,
            recovery: Boolean = false,
        ): Uri =
            Uri.Builder()
                .scheme(SCHEME)
                .authority("track")
                .appendQueryParameter("p", track.providerId)
                .appendQueryParameter("id", track.id)
                .apply {
                    if (recovery) appendQueryParameter("recovery", "1")
                    if (track.title.isNotBlank()) appendQueryParameter("t", track.title)
                    if (track.artist.isNotBlank()) appendQueryParameter("a", track.artist)
                }
                .build()

        private fun defaultFileAvailable(path: String): Boolean {
            if (path.startsWith("content://")) return true
            val file = File(path)
            return file.isFile && file.canRead() && file.length() > 0L
        }

        private fun placeholderTrack(
            id: String,
            providerId: String,
            title: String = "",
            artist: String = "",
        ) = Track(
            id = id,
            title = title,
            artist = artist,
            album = "",
            durationMs = 0L,
            artworkUrl = null,
            streamUrl = null,
            providerId = providerId,
        )
    }
}
