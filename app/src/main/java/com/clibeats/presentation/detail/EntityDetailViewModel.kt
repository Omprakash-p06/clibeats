@file:Suppress("ForbiddenImport")

package com.clibeats.presentation.detail

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.clibeats.data.provider.YouTubeMusicProvider
import com.clibeats.domain.model.Track
import com.clibeats.domain.provider.MusicProvider
import com.clibeats.domain.provider.ProviderRegistry
import com.clibeats.domain.provider.ProviderResult
import com.clibeats.domain.repository.PlaybackRepository
import com.clibeats.domain.repository.SongRepository
import com.clibeats.playback.StreamResolver
import com.clibeats.presentation.library.splitArtists
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

sealed interface EntityDetailUiState {
    data object Loading : EntityDetailUiState

    data class Success(
        val title: String,
        val subtitle: String?,
        val tracks: List<Track>,
    ) : EntityDetailUiState

    data class Error(val message: String) : EntityDetailUiState
}

@HiltViewModel
class EntityDetailViewModel
    @Inject
    constructor(
        private val providerRegistry: ProviderRegistry,
        private val songRepository: SongRepository,
        private val playbackRepository: PlaybackRepository,
        private val streamResolver: StreamResolver? = null,
    ) : ViewModel() {
        private val _uiState = MutableStateFlow<EntityDetailUiState>(EntityDetailUiState.Loading)
        val uiState: StateFlow<EntityDetailUiState> = _uiState.asStateFlow()

        fun loadArtist(
            artistName: String,
            browseId: String?,
            providerId: String,
        ) {
            viewModelScope.launch {
                _uiState.value = EntityDetailUiState.Loading
                val names =
                    splitArtists(artistName)
                        .filterNot { it.equals("Unknown Artist", ignoreCase = true) }
                        .ifEmpty { listOf(artistName) }
                val tracks =
                    if (names.size > 1) {
                        loadCombinedArtists(names, providerId)
                    } else {
                        loadSingleArtist(names.first(), browseId, providerId)
                    }
                _uiState.value =
                    EntityDetailUiState.Success(
                        title = artistName,
                        subtitle = "Artist · ${tracks.size} tracks",
                        tracks = tracks,
                    )
                if (tracks.isNotEmpty()) {
                    streamResolver?.warmTracks(tracks, WARM_DETAIL_COUNT)
                }
            }
        }

        private suspend fun loadCombinedArtists(
            names: List<String>,
            providerId: String,
        ): List<Track> =
            coroutineScope {
                val perArtist =
                    names.map { name ->
                        async { loadSingleArtist(name, browseId = null, providerId = providerId) }
                    }.awaitAll()
                // Put collaborations featuring more than one of the selected artists first, then interleave.
                val all = perArtist.flatten().distinctBy { it.id }
                val shared =
                    all.filter { track ->
                        val trackArtists = splitArtists(track.artist).mapTo(HashSet()) { it.lowercase() }
                        names.count { it.lowercase() in trackArtists } >= 2
                    }
                (shared + all).distinctBy { it.id }
            }

        private suspend fun loadSingleArtist(
            artistName: String,
            browseId: String?,
            providerId: String,
        ): List<Track> =
            coroutineScope {
                val localMatches = songRepository.getTracksByArtist(artistName)
                if (providerId == LOCAL_PROVIDER_ID && localMatches.isNotEmpty()) return@coroutineScope localMatches
                val provider = getProvider(providerId)
                // Query both the artist's official YouTube Music page and song search in parallel so both
                // solo releases and collaborations/soundtracks featuring this artist always show up.
                val browsedDeferred =
                    async { (provider as? YouTubeMusicProvider)?.artistSongs(artistName, browseId).orEmpty() }
                val searchDeferred =
                    async {
                        val searchResult = provider?.search(artistName, SEARCH_LIMIT)
                        val found = (searchResult as? ProviderResult.Success)?.data.orEmpty()
                        found.filter { track ->
                            track.artist.contains(artistName, ignoreCase = true) ||
                                splitArtists(track.artist).any { it.equals(artistName, ignoreCase = true) }
                        }.ifEmpty { found }
                    }
                val browsed = browsedDeferred.await()
                val searched = searchDeferred.await()
                val combined = (browsed + searched + localMatches).distinctBy { it.id }
                combined.ifEmpty { localMatches }
            }

        fun loadAlbum(
            albumName: String,
            artistName: String,
            browseId: String?,
            providerId: String,
        ) {
            viewModelScope.launch {
                _uiState.value = EntityDetailUiState.Loading
                val localMatches = songRepository.getTracksByAlbum(albumName, artistName)
                val tracks =
                    if (providerId == LOCAL_PROVIDER_ID && localMatches.isNotEmpty()) {
                        localMatches
                    } else {
                        val provider = getProvider(providerId)
                        val browsed =
                            browseId?.takeIf { it.isNotBlank() }?.let { id ->
                                (provider as? YouTubeMusicProvider)?.page(id)?.second
                            }.orEmpty()
                        val online =
                            browsed.ifEmpty {
                                val query = if (artistName.isNotBlank()) "$albumName $artistName" else albumName
                                val searchResult = provider?.search(query, SEARCH_LIMIT)
                                (searchResult as? ProviderResult.Success)?.data
                                    ?.filter {
                                        it.album.contains(albumName, ignoreCase = true) ||
                                            it.title.contains(albumName, ignoreCase = true)
                                    }?.ifEmpty { (searchResult as? ProviderResult.Success)?.data.orEmpty() }
                                    .orEmpty()
                            }
                        online.ifEmpty { localMatches }
                    }
                _uiState.value =
                    EntityDetailUiState.Success(
                        title = albumName,
                        subtitle = if (artistName.isNotBlank()) "Album · $artistName" else "Album",
                        tracks = tracks,
                    )
                if (tracks.isNotEmpty()) {
                    streamResolver?.warmTracks(tracks, WARM_DETAIL_COUNT)
                }
            }
        }

        fun playAll(
            tracks: List<Track>,
            startIndex: Int = 0,
            source: String,
        ) {
            if (tracks.isNotEmpty()) {
                playbackRepository.playFrom(tracks, startIndex, source)
            }
        }

        fun shuffleAll(
            tracks: List<Track>,
            source: String,
        ) {
            if (tracks.isNotEmpty()) {
                playbackRepository.playFrom(tracks.shuffled(), 0, source)
            }
        }

        private fun getProvider(providerId: String): MusicProvider? =
            runCatching { providerRegistry.getProvider(providerId) ?: providerRegistry.defaultProvider() }
                .getOrNull()

        companion object {
            private const val SEARCH_LIMIT = 30
            private const val WARM_DETAIL_COUNT = 6
            private const val LOCAL_PROVIDER_ID = "local"
        }
    }
