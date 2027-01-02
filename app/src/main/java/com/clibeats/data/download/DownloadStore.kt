// ForbiddenImport: data-layer self-imports are legitimate
@file:Suppress("ForbiddenImport")

package com.clibeats.data.download

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import com.clibeats.data.local.dao.DownloadedSongItem
import com.clibeats.data.local.dao.DownloadedTrackDao
import com.clibeats.data.local.dao.SongDao
import com.clibeats.data.local.entity.DownloadedTrackEntity
import com.clibeats.data.local.mapper.toDomain
import com.clibeats.data.local.mapper.toEntity
import com.clibeats.domain.model.Track
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Owns durable download storage paths, Room records, and cleanup for offline tracks.
 */
@Suppress("TooManyFunctions")
@Singleton
class DownloadStore
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
        private val downloadedTrackDao: DownloadedTrackDao,
        private val songDao: SongDao,
    ) {
        val downloadsDir: File by lazy {
            File(context.filesDir, "downloads").apply {
                if (!exists()) mkdirs()
            }
        }

        fun hashFor(trackId: String): String {
            val bytes = MessageDigest.getInstance("SHA-256").digest(trackId.toByteArray())
            return bytes.joinToString("") { "%02x".format(it) }
        }

        fun partFile(hash: String): File = File(downloadsDir, "$hash.part")

        fun chunksFile(hash: String): File = File(downloadsDir, "$hash.chunks")

        internal fun available(path: String): Boolean =
            if (path.startsWith("content://")) {
                runCatching {
                    context.contentResolver.openFileDescriptor(Uri.parse(path), "r")?.use { it.statSize != 0L } == true
                }.getOrDefault(false)
            } else {
                File(path).isFile && File(path).length() > 0
            }

        suspend fun registerDocument(
            track: Track,
            uri: Uri,
        ) {
            val size = context.contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize }
            require(size != null && size != 0L)
            registerMusicFile(
                track = track,
                pathOrUri = uri.toString(),
                sizeBytes = size.coerceAtLeast(0),
                mimeType = context.contentResolver.getType(uri) ?: "audio/*",
            )
        }

        suspend fun registerMusicFile(
            track: Track,
            pathOrUri: String,
            sizeBytes: Long,
            mimeType: String,
        ) {
            val stored = songDao.getById(track.id)
            val entity = track.toEntity(stored?.localPath, stored?.cachedAt)
            songDao.upsert(
                if (entity.artworkUrl.isNullOrBlank()) entity.copy(artworkUrl = stored?.artworkUrl) else entity,
            )
            downloadedTrackDao.insert(
                DownloadedTrackEntity(
                    songId = track.id,
                    filePath = pathOrUri,
                    sizeBytes = sizeBytes.coerceAtLeast(0L),
                    downloadedAt = System.currentTimeMillis(),
                    mimeType = mimeType,
                ),
            )
        }

        /** Returns older private app-storage downloads eligible for migration to Music/CLIBeats. */
        suspend fun legacyAppStorageDownloads(): List<Pair<Track, File>> =
            withContext(Dispatchers.IO) {
                downloadedTrackDao.getAll().mapNotNull { entity ->
                    if (entity.filePath.startsWith("content://")) return@mapNotNull null
                    val file = File(entity.filePath)
                    if (file.parentFile != downloadsDir || !file.isFile || file.length() <= 0L) {
                        return@mapNotNull null
                    }
                    val track = songDao.getById(entity.songId)?.toDomain() ?: return@mapNotNull null
                    track to file
                }
            }

        /** Removes DB entries whose underlying file/URI no longer exists (e.g. deleted from Music/CLIBeats). */
        suspend fun pruneMissing() =
            withContext(Dispatchers.IO) {
                downloadedTrackDao.getAll().forEach { entity ->
                    if (!available(entity.filePath)) {
                        runCatching { downloadedTrackDao.deleteById(entity.songId) }
                    }
                }
            }

        suspend fun trackFor(songId: String): Track? = songDao.getById(songId)?.toDomain()

        suspend fun isTrackDownloaded(songId: String): Boolean =
            withContext(Dispatchers.IO) {
                val record = downloadedTrackDao.getById(songId) ?: return@withContext false
                available(record.filePath)
            }

        suspend fun existingDownload(songId: String): String? {
            val record = downloadedTrackDao.getById(songId)
            val file = record?.filePath
            return if (file != null && available(file)) {
                file
            } else {
                if (record != null) downloadedTrackDao.deleteById(songId)
                null
            }
        }

        fun getDownloadedTracksFlow(): Flow<List<DownloadedTrackEntity>> = downloadedTrackDao.getAllFlow()

        private val presentIds: Flow<Set<String>> =
            downloadedTrackDao.getAllFlow()
                .map { list ->
                    val (present, missing) = list.partition { available(it.filePath) }
                    missing.forEach { runCatching { downloadedTrackDao.deleteById(it.songId) } }
                    present.map { it.songId }.toSet()
                }.flowOn(Dispatchers.IO)

        fun getDownloadedSongs(): Flow<List<Track>> =
            combine(songDao.getDownloadedSongsAsFlow(), presentIds) { entities, ids ->
                entities.filter { it.id in ids }.map { it.toDomain() }
            }

        fun getDownloadedSongItems(): Flow<List<DownloadedSongItem>> =
            combine(downloadedTrackDao.getDownloadedSongItemsFlow(), presentIds) { items, ids ->
                items.filter { it.songId in ids }
            }

        fun getTotalDownloadedSizeBytes(): Flow<Long> =
            downloadedTrackDao.getAllFlow()
                .map { list -> list.sumOf { it.sizeBytes } }
                .flowOn(Dispatchers.IO)

        suspend fun saveCompleted(
            track: Track,
            hash: String,
            partFile: File,
            format: DownloadFormat,
        ): File {
            chunksFile(hash).delete()
            val finalFile = File(downloadsDir, "$hash.${format.extension}")
            if (finalFile.exists()) finalFile.delete()
            if (!partFile.renameTo(finalFile)) {
                partFile.delete()
                throw IOException("Failed to finalize download file")
            }
            runCatching {
                val stored = songDao.getById(track.id)
                val entity = track.toEntity(stored?.localPath, stored?.cachedAt)
                songDao.upsert(
                    if (entity.artworkUrl.isNullOrBlank()) entity.copy(artworkUrl = stored?.artworkUrl) else entity,
                )
                downloadedTrackDao.insert(
                    DownloadedTrackEntity(
                        songId = track.id,
                        filePath = finalFile.absolutePath,
                        sizeBytes = finalFile.length(),
                        downloadedAt = System.currentTimeMillis(),
                        mimeType = format.mimeType,
                    ),
                )
            }.onFailure {
                finalFile.delete()
            }.getOrThrow()
            return finalFile
        }

        suspend fun updateFileSize(
            songId: String,
            sizeBytes: Long,
        ) {
            runCatching {
                val existing = downloadedTrackDao.getById(songId) ?: return
                if (existing.sizeBytes != sizeBytes && sizeBytes > 0L) {
                    downloadedTrackDao.insert(existing.copy(sizeBytes = sizeBytes))
                }
            }
        }

        suspend fun replaceForExport(
            item: ExportableDownload,
            staged: File,
            format: DownloadFormat,
        ): ExportableDownload? {
            val replacement = File(downloadsDir, "${staged.nameWithoutExtension}.${format.extension}")
            if (!staged.renameTo(replacement)) return null
            var saved = false
            return try {
                saved =
                    downloadedTrackDao.replaceFile(
                        item.songId,
                        item.file.absolutePath,
                        replacement.absolutePath,
                        replacement.length(),
                        format.mimeType,
                    ) == 1
                if (saved) {
                    item.file.delete()
                    item.copy(file = replacement, mimeType = format.mimeType)
                } else {
                    null
                }
            } finally {
                if (!saved) replacement.delete()
            }
        }

        suspend fun exportableDownloads(songIds: Set<String>? = null): List<ExportableDownload> =
            withContext(Dispatchers.IO) {
                downloadedTrackDao.getAll().mapNotNull { entity ->
                    if (songIds != null && entity.songId !in songIds) return@mapNotNull null
                    val isContentUri = entity.filePath.startsWith("content://")
                    if (!available(entity.filePath)) return@mapNotNull null
                    val file = File(entity.filePath)
                    val song = songDao.getById(entity.songId)
                    val fallbackTitle =
                        if (isContentUri) {
                            entity.songId
                        } else {
                            file.nameWithoutExtension
                        }
                    ExportableDownload(
                        songId = entity.songId,
                        title = song?.title?.ifBlank { fallbackTitle } ?: fallbackTitle,
                        artist = song?.artist.orEmpty(),
                        album = song?.album.orEmpty(),
                        durationMs = song?.durationMs ?: 0L,
                        artworkUrl = song?.artworkUrl,
                        providerId = song?.providerId ?: "youtube_music",
                        file = file,
                        mimeType = entity.mimeType,
                        contentUri = entity.filePath.takeIf { isContentUri },
                    )
                }
            }

        fun deletePartialFiles(hash: String) {
            partFile(hash).delete()
            chunksFile(hash).delete()
        }

        suspend fun deleteTrackRecordAndFiles(
            trackId: String,
            deleteFile: Boolean = true,
        ) {
            val entity = downloadedTrackDao.getById(trackId)
            downloadedTrackDao.deleteById(trackId)
            val hash = hashFor(trackId)
            if (deleteFile) {
                deleteStoredTarget(entity?.filePath)
                downloadsDir.listFiles { _, name -> name.startsWith(hash) }?.forEach { it.delete() }
            } else {
                deletePartialFiles(hash)
            }
        }

        suspend fun deleteAllRecordsAndFiles(deleteFiles: Boolean = true) {
            val existing = downloadedTrackDao.getAll()
            downloadedTrackDao.deleteAll()
            if (deleteFiles) {
                existing.forEach { deleteStoredTarget(it.filePath) }
                downloadsDir.listFiles()?.forEach { it.delete() }
            } else {
                downloadsDir.listFiles { _, name -> name.endsWith(".part") || name.endsWith(".chunks") }
                    ?.forEach { it.delete() }
            }
        }

        internal fun deleteStoredTarget(pathOrUri: String?) {
            if (pathOrUri.isNullOrBlank()) return
            if (pathOrUri.startsWith("content://")) {
                val uri = Uri.parse(pathOrUri)
                val deleted = runCatching { context.contentResolver.delete(uri, null, null) > 0 }.getOrDefault(false)
                if (!deleted) {
                    runCatching { DocumentsContract.deleteDocument(context.contentResolver, uri) }
                }
            } else {
                runCatching { File(pathOrUri).delete() }
            }
        }

        suspend fun removeLeftovers() {
            runCatching {
                val kept = downloadedTrackDao.getAll().map { File(it.filePath).absolutePath }.toSet()
                val cutoff = System.currentTimeMillis() - LEFTOVER_AGE_MS
                downloadsDir.listFiles()?.forEach { file ->
                    if (file.absolutePath !in kept && file.lastModified() < cutoff) file.delete()
                }
            }
        }

        companion object {
            private const val LEFTOVER_AGE_MS = 60_000L
        }
    }

data class ExportableDownload(
    val songId: String,
    val title: String,
    val artist: String,
    val album: String = "",
    val durationMs: Long = 0L,
    val artworkUrl: String? = null,
    val providerId: String = "youtube_music",
    val file: File,
    val mimeType: String,
    val contentUri: String? = null,
)
