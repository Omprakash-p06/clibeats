@file:Suppress("ForbiddenImport")

package com.clibeats.playback

import android.net.Uri
import androidx.media3.datasource.DataSpec
import app.cash.paparazzi.Paparazzi
import com.clibeats.data.local.dao.DownloadedTrackDao
import com.clibeats.data.local.entity.DownloadedTrackEntity
import com.clibeats.domain.model.Track
import com.clibeats.domain.provider.MusicProvider
import com.clibeats.domain.provider.ProviderRegistry
import com.clibeats.domain.provider.ProviderResult
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class DeletedDownloadFallbackTest {
    @get:Rule
    val paparazzi = Paparazzi()

    @Test
    fun `TrackUriResolver drops deleted content uri download and falls back to remote stream`() =
        runTest {
            val track =
                Track(
                    id = "youtube_music:abc123",
                    title = "Nights",
                    artist = "Frank Ocean",
                    album = "Blonde",
                    durationMs = 307_000L,
                    artworkUrl = null,
                    streamUrl = null,
                    providerId = "youtube_music",
                )
            val dao = mock<DownloadedTrackDao>()
            whenever(dao.getById(track.id)).thenReturn(
                DownloadedTrackEntity(
                    songId = track.id,
                    filePath = "content://com.android.externalstorage.documents/document/deleted.opus",
                    sizeBytes = 4_000_000L,
                    downloadedAt = 1_000L,
                    mimeType = "audio/ogg",
                ),
            )
            val streamResolver = mock<StreamResolver>()
            whenever(streamResolver.resolveAtTier(any(), anyOrNull())).thenReturn(
                track.copy(streamUrl = "https://cdn.example/online-stream"),
            )
            whenever(streamResolver.rememberPlaybackBitrate(any(), any(), anyOrNull())).thenReturn(true)
            whenever(streamResolver.mediaHeadersFor(any(), any())).thenReturn(emptyMap())

            val resolver =
                TrackUriResolver(
                    streamResolver = dagger.Lazy { streamResolver },
                    downloadedTrackDao = dagger.Lazy { dao },
                    isDownloadAvailable = { false },
                )
            val spec = DataSpec(TrackUriResolver.placeholderUri(track))
            val resolved = resolver.resolveDataSpec(spec)

            assertThat(resolved.uri).isEqualTo(Uri.parse("https://cdn.example/online-stream"))
            verify(dao).deleteById(track.id)
        }

    @Test
    fun `StreamResolver resolveOnlineEquivalent strips Unknown Artist and picks matching YouTube track`() =
        runTest {
            val deletedLocal =
                Track(
                    id = "local:primary:Download/CLIBeats/Bohemian Rhapsody.opus",
                    title = "Bohemian Rhapsody",
                    artist = "Unknown Artist",
                    album = "Unknown Album",
                    durationMs = 354_000L,
                    artworkUrl = null,
                    streamUrl = "content://dead",
                    providerId = "local",
                )
            val karaoke =
                Track(
                    id = "youtube_music:bad1",
                    title = "Bohemian Rhapsody (Karaoke Version)",
                    artist = "Karaoke",
                    album = "",
                    durationMs = 354_000L,
                    artworkUrl = "https://img/bad",
                    streamUrl = null,
                    providerId = "youtube_music",
                )
            val official =
                Track(
                    id = "youtube_music:good1",
                    title = "Bohemian Rhapsody",
                    artist = "Queen",
                    album = "A Night at the Opera",
                    durationMs = 354_000L,
                    artworkUrl = "https://img/good",
                    streamUrl = null,
                    providerId = "youtube_music",
                )
            val ytProvider = mock<MusicProvider>()
            whenever(ytProvider.search("Bohemian Rhapsody", 5))
                .thenReturn(ProviderResult.Success(listOf(karaoke, official)))
            whenever(ytProvider.stream(official.id))
                .thenReturn(ProviderResult.Success("https://cdn.example/bohemian"))

            val registry = mock<ProviderRegistry>()
            whenever(registry.getProvider("youtube_music")).thenReturn(ytProvider)

            val resolver = StreamResolver(registry, dagger.Lazy { mock() })
            val matched = resolver.resolveOnlineEquivalent(deletedLocal)

            assertThat(matched).isNotNull()
            assertThat(matched!!.id).isEqualTo(official.id)
            assertThat(matched.providerId).isEqualTo("youtube_music")
            assertThat(matched.artworkUrl).isEqualTo("https://img/good")
            assertThat(matched.streamUrl).isNull()
        }
}
