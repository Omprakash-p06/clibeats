@file:Suppress("ForbiddenImport", "LongParameterList")

package com.clibeats.di

import android.content.Context
import android.os.Handler
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.cache.CacheDataSink
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.FormatHolder
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioOffloadSupportProvider
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.MediaCodecAudioRenderer
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.upstream.DefaultAllocator
import com.clibeats.data.cache.MediaCaches
import com.clibeats.data.local.dao.DownloadedTrackDao
import com.clibeats.data.network.StreamQualityPolicy
import com.clibeats.data.provider.youtube.YouTubeMediaHeaders
import com.clibeats.playback.AutomixFader
import com.clibeats.playback.ChunkedHttpDataSource
import com.clibeats.playback.LocalOrRemoteMediaSourceFactory
import com.clibeats.playback.PcmEqualizer
import com.clibeats.playback.PrecisionController
import com.clibeats.playback.PrecisionSink
import com.clibeats.playback.StreamResolver
import com.clibeats.playback.TrackUriResolver
import com.clibeats.playback.highResolution
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import okhttp3.OkHttpClient
import javax.inject.Named
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object PlaybackModule {
    @Provides
    @Singleton
    fun provideAudioAttributes(): AudioAttributes =
        AudioAttributes.Builder()
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .setUsage(C.USAGE_MEDIA)
            .build()

    @OptIn(UnstableApi::class)
    @Provides
    @Singleton
    fun provideExoPlayer(
        @ApplicationContext context: Context,
        audioAttributes: AudioAttributes,
        @Named(NetworkModule.MEDIA_STREAMING_QUALIFIER) okHttpClient: OkHttpClient,
        streamResolver: dagger.Lazy<StreamResolver>,
        mediaCaches: dagger.Lazy<MediaCaches>,
        downloadedTrackDao: dagger.Lazy<DownloadedTrackDao>,
        streamQualityPolicy: StreamQualityPolicy,
        equalizer: PcmEqualizer,
        automix: AutomixFader,
        precision: PrecisionController,
    ): ExoPlayer {
        val loadControl = buildLoadControl()
        val httpFactory =
            ChunkedHttpDataSource.CancelableFactory(
                callFactory = okHttpClient,
                createUpstream = { callFactory ->
                    OkHttpDataSource.Factory(callFactory).createDataSource()
                },
                chunkBytes = YouTubeMediaHeaders.STANDARD_RANGE_BYTES,
                onChunkMeasured = streamQualityPolicy::recordChunkThroughput,
                onPlaybackRefused = { url, code -> streamResolver.get().onPlaybackRefused(url, code) },
            )

        // A progressive source reopens on seeks. Use the same tier for every cache lookup
        // and URL resolution in that source, even when Auto changes for subsequent songs.
        fun streamFactory(cached: Boolean) =
            DataSource.Factory {
                val tier = lazy { kotlinx.coroutines.runBlocking { streamQualityPolicy.tierNow() } }
                val resolving =
                    ResolvingDataSource.Factory(
                        DefaultDataSource.Factory(context, httpFactory),
                        TrackUriResolver(
                            streamResolver = streamResolver,
                            downloadedTrackDao = downloadedTrackDao,
                            pinnedTier = tier,
                            isDownloadAvailable = { path ->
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
                            },
                        ),
                    )
                if (!cached) return@Factory resolving.createDataSource()
                val songCache = mediaCaches.get().songCache
                val cacheFactory =
                    CacheDataSource.Factory()
                        .setCache(songCache)
                        .setCacheWriteDataSinkFactory(
                            CacheDataSink.Factory()
                                .setCache(songCache)
                                .setFragmentSize(YouTubeMediaHeaders.STANDARD_RANGE_BYTES),
                        )
                        .setCacheKeyFactory { spec ->
                            spec.key ?: streamQualityPolicy.cacheKey(spec.uri, tier.value)
                        }
                        .setUpstreamDataSourceFactory(resolving)
                        .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
                // Commit cache fragments while playing so another seek can read them immediately.
                ResolvingDataSource.Factory(cacheFactory) { spec ->
                    val flags = spec.flags or androidx.media3.datasource.DataSpec.FLAG_ALLOW_CACHE_FRAGMENTATION
                    spec.buildUpon().setFlags(flags).build()
                }.createDataSource()
            }
        val policy = com.clibeats.playback.StreamLoadPolicy()

        fun online(cached: Boolean) =
            DefaultMediaSourceFactory(streamFactory(cached))
                .setLoadErrorHandlingPolicy(policy)

        val mediaSourceFactory =
            LocalOrRemoteMediaSourceFactory(
                local = DefaultMediaSourceFactory(DefaultDataSource.Factory(context)),
                remote = online(cached = true),
                recovery = online(cached = false),
            )
        val renderersFactory = buildAudioRenderersFactory(context, equalizer, automix, precision)
        return ExoPlayer.Builder(context, renderersFactory)
            .setMediaSourceFactory(mediaSourceFactory)
            .setLoadControl(loadControl)
            .setAudioAttributes(audioAttributes, true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .build().also(precision::attach)
    }

    @OptIn(UnstableApi::class)
    private fun buildLoadControl(): DefaultLoadControl =
        DefaultLoadControl.Builder()
            .setAllocator(DefaultAllocator(true, C.DEFAULT_BUFFER_SEGMENT_SIZE))
            .setBufferDurationsMs(MIN_BUFFER_MS, MAX_BUFFER_MS, START_BUFFER_MS, REBUFFER_MS)
            .setBackBuffer(MIN_BUFFER_MS, false)
            .setTargetBufferBytes(TARGET_BUFFER_BYTES)
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()

    @OptIn(UnstableApi::class)
    private fun buildAudioRenderersFactory(
        context: Context,
        equalizer: PcmEqualizer,
        automix: AutomixFader,
        precision: PrecisionController,
    ): DefaultRenderersFactory =
        object : DefaultRenderersFactory(context) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean,
            ): AudioSink =
                DefaultAudioSink.Builder(context)
                    .setEnableFloatOutput(true)
                    .setAudioProcessors(arrayOf(equalizer, automix))
                    .setAudioOffloadSupportProvider(DefaultAudioOffloadSupportProvider(context))
                    .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                    .build()

            override fun buildAudioRenderers(
                context: Context,
                extensionRendererMode: Int,
                mediaCodecSelector: MediaCodecSelector,
                enableDecoderFallback: Boolean,
                audioSink: AudioSink,
                eventHandler: Handler,
                eventListener: AudioRendererEventListener,
                out: ArrayList<Renderer>,
            ) {
                val sink = PrecisionSink(audioSink, precision, arrayOf(equalizer, automix))
                out.add(
                    object : MediaCodecAudioRenderer(
                        context,
                        mediaCodecSelector,
                        enableDecoderFallback,
                        eventHandler,
                        eventListener,
                        sink,
                    ) {
                        override fun onInputFormatChanged(formatHolder: FormatHolder): DecoderReuseEvaluation? {
                            sink.highResolutionSource = formatHolder.format?.highResolution() == true
                            return super.onInputFormatChanged(formatHolder)
                        }
                    },
                )
            }
        }

    private const val MIN_BUFFER_MS = 30_000
    private const val MAX_BUFFER_MS = 90_000
    private const val START_BUFFER_MS = 1_500
    private const val REBUFFER_MS = 2_500
    private const val TARGET_BUFFER_BYTES = 12 * 1024 * 1024
}
