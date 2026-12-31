// ForbiddenImport: data-layer self-imports are legitimate; Phase 0 com.clibeats.data.* pattern is over-broad.
@file:Suppress("ForbiddenImport")

package com.clibeats.data.repository

import com.clibeats.data.local.dao.SongDao
import com.clibeats.data.local.dao.escapeForLike
import com.clibeats.data.local.mapper.toDomain
import com.clibeats.data.local.mapper.toEntity
import com.clibeats.domain.model.Track
import com.clibeats.domain.repository.SongRepository
import com.clibeats.domain.search.LocalTrackMatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.shareIn
import javax.inject.Inject
import javax.inject.Singleton

// Indentation: detekt 1.23.6 misparses ktlint_official @Inject constructor() style (false positive).
// Line length: single-line expression bodies fit ktlint's tolerance; detekt's 120 default flags them.
@Suppress("Indentation", "MaxLineLength", "MaximumLineLength", "Wrapping")
@Singleton
class SongRepositoryImpl
    @Inject
    constructor(
        private val songDao: SongDao,
    ) : SongRepository {
        private val indexScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

        /**
         * Shared pre-normalized local library index. Subscribes lazily to Room's reactive
         * `getLocalAsFlow()`, normalizes titles/artists/albums once per library change, and replays
         * the cached index across consecutive keystrokes without querying SQLite per character.
         */
        private val indexedLocalTracks: SharedFlow<List<LocalTrackMatcher.IndexedTrack>> by lazy {
            songDao.getLocalAsFlow()
                .map { entities -> LocalTrackMatcher.index(entities.map { it.toDomain() }) }
                .shareIn(
                    scope = indexScope,
                    started = SharingStarted.WhileSubscribed(LOCAL_INDEX_KEEP_ALIVE_MS),
                    replay = 1,
                )
        }

        override fun getAllTracksAsFlow(): Flow<List<Track>> = songDao.getAllAsFlow().map { entities -> entities.map { it.toDomain() } }

        override fun getRecentlyAddedTracksAsFlow(): Flow<List<Track>> =
            songDao.getRecentlyAddedAsFlow().map { entities -> entities.map { it.toDomain() } }

        override fun searchTracksAsFlow(query: String): Flow<List<Track>> =
            songDao.searchAsFlow(query.escapeForLike()).map { entities -> entities.map { it.toDomain() } }

        override fun getLocalTracksAsFlow(): Flow<List<Track>> = songDao.getLocalAsFlow().map { entities -> entities.map { it.toDomain() } }

        override fun getLocalTrackCountAsFlow(): Flow<Int> = songDao.countLocalAsFlow()

        override fun searchLocalTracksAsFlow(query: String): Flow<List<Track>> =
            indexedLocalTracks.map { indexed -> LocalTrackMatcher.search(indexed, query) }

        override fun getPlayedOnlineTracksAsFlow(sinceEpochMs: Long): Flow<List<Track>> =
            songDao.getPlayedOnlineAsFlow(sinceEpochMs).map { entities -> entities.map { it.toDomain() } }

        override suspend fun getTrackById(id: String): Track? = songDao.getById(id)?.toDomain()

        override suspend fun getTracksByArtist(artistName: String): List<Track> {
            val entities = songDao.getByArtist(artistName)
            return entities.map { it.toDomain() }
        }

        override suspend fun getTracksByAlbum(
            albumName: String,
            artistName: String,
        ): List<Track> = songDao.getByAlbum(albumName, artistName).map { it.toDomain() }

        override suspend fun upsertTrack(track: Track) {
            val existing = songDao.getById(track.id)
            songDao.upsert(track.toEntity(existing?.localPath, existing?.cachedAt))
        }

        override suspend fun upsertTracks(tracks: List<Track>) {
            val existingById = songDao.getByIds(tracks.map { it.id }).associateBy { it.id }
            songDao.upsertAll(
                tracks.map { track ->
                    val existing = existingById[track.id]
                    track.toEntity(existing?.localPath, existing?.cachedAt)
                },
            )
        }

        override suspend fun deleteTrack(id: String) = songDao.deleteById(id)

        private companion object {
            const val LOCAL_INDEX_KEEP_ALIVE_MS = 30_000L
        }
    }
