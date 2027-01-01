@file:Suppress(
    "ForbiddenImport",
    "TooGenericExceptionCaught",
    "NestedBlockDepth",
    "SwallowedException",
    "LongMethod",
    "CyclomaticComplexMethod",
    "ReturnCount",
)

package com.clibeats.data.scan

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import com.clibeats.data.local.dao.PlaylistDao
import com.clibeats.data.local.dao.SongDao
import com.clibeats.data.local.entity.PlaylistEntity
import com.clibeats.data.local.entity.SongEntity
import com.clibeats.data.lyrics.LocalLyricsRepository
import com.clibeats.domain.provider.ProviderId
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton

sealed interface ScanStatus {
    data object Idle : ScanStatus

    data class Scanning(val processed: Int, val total: Int) : ScanStatus

    data class Done(val trackCount: Int) : ScanStatus

    data class Failed(val message: String) : ScanStatus
}

/**
 * Scans user-picked SAF folders and MediaStore's default Music folder for audio files and stores
 * them as `local` songs.
 *
 * Optimizations & accuracy guarantees:
 * - Walks folders in parallel and processes metadata with bounded IO parallelism ([PARALLEL_READS]).
 * - Skips `MediaMetadataRetriever` on unchanged files while still verifying file existence so externally
 *   deleted files are pruned immediately, even if another configured tree failed.
 * - Uses MediaStore columns for instant title/artist/album/duration on default Music files.
 * - Content-addressed album cover deduplication avoids re-decoding shared album covers per song.
 */
@Suppress("LargeClass", "TooManyFunctions")
@Singleton
class LocalMusicScanner
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
        private val songDao: SongDao,
        private val playlistDao: PlaylistDao,
        private val localLyrics: LocalLyricsRepository,
        /** Animated covers found next to songs; null in tests that don't need them. */
        private val animatedArtwork: AnimatedArtworkIndex? = null,
    ) {
        private val _status = MutableStateFlow<ScanStatus>(ScanStatus.Idle)
        val status: StateFlow<ScanStatus> = _status.asStateFlow()
        private val mutex = Mutex()
        private val artworkCache = LocalArtworkCache(context)

        private data class AudioDoc(
            val documentId: String,
            val name: String,
            val lastModified: Long,
            // Normalized path inside the picked tree, e.g. "rock/queen/song.flac".
            val relativePath: String,
            /** Direct URI (e.g. MediaStore content URI); when null, derived from SAF treeUri + documentId. */
            val contentUri: Uri? = null,
            /** Optional absolute path hint (e.g. MediaStore DATA column) for fast existence checks. */
            val filePathHint: String? = null,
            /** Pre-indexed metadata from MediaStore when available (avoids redundant extraction). */
            val indexedTitle: String? = null,
            val indexedArtist: String? = null,
            val indexedAlbum: String? = null,
            val indexedDurationMs: Long = 0L,
            /** Whether this entry came from MediaStore (can be stale after external file deletion). */
            val fromMediaStore: Boolean = false,
        )

        private fun resolveDocUri(
            treeUri: Uri,
            doc: AudioDoc,
        ): Uri = doc.contentUri ?: DocumentsContract.buildDocumentUriUsingTree(treeUri, doc.documentId)

        private data class Listing(
            val audio: List<AudioDoc>,
            val playlists: List<AudioDoc>,
            /** GIF / WebP files that may be a song's animated cover. */
            val images: List<AudioDoc> = emptyList(),
        )

        /** A failed tree must never be treated as an empty tree: that would delete its songs. */
        private sealed interface ListResult {
            data class Ok(val listing: Listing) : ListResult

            data object Failed : ListResult
        }

        /**
         * Scans every chosen music folder in one pass and returns the number of local tracks.
         *
         * [force] re-reads tags/covers even when `lastModified` is unchanged; standard rescan uses
         * incremental verification (`force = false`) so unchanged files finish in milliseconds while
         * added, modified, and deleted files update immediately.
         */
        suspend fun scan(
            treeUris: List<Uri>,
            force: Boolean = false,
        ): Int =
            withContext(Dispatchers.IO) {
                mutex.withLock {
                    try {
                        _status.value = ScanStatus.Scanning(0, 0)
                        val results =
                            coroutineScope {
                                treeUris.map { tree ->
                                    async(Dispatchers.IO) {
                                        tree to
                                            runCatching { listDocuments(tree) }.fold(
                                                onSuccess = { ListResult.Ok(it) },
                                                onFailure = { ListResult.Failed },
                                            )
                                    }
                                }.awaitAll()
                            }
                        val listings =
                            results.mapNotNull { (tree, result) ->
                                (result as? ListResult.Ok)?.let { tree to it.listing }
                            }
                        val anyTreeFailed = results.any { (_, result) -> result is ListResult.Failed }
                        val existing = songDao.getLocalSongs().associateBy { it.id }
                        if (treeUris.isNotEmpty() && listings.isEmpty()) {
                            _status.value =
                                ScanStatus.Failed(
                                    "Couldn't read any music folder. Your library was left unchanged.",
                                )
                            return@withLock existing.size
                        }
                        // Always include CLIBeats downloads in Music/CLIBeats (no extra permission needed on API 29+).
                        val cliBeatsTree = Uri.parse(CLIBEATS_DOWNLOADS_URI)
                        val cliBeatsDocs = runCatching { queryMediaStoreMusic(onlyCliBeats = true) }.getOrNull()
                        val allListings =
                            if (!cliBeatsDocs.isNullOrEmpty()) {
                                listings + (cliBeatsTree to Listing(cliBeatsDocs, emptyList()))
                            } else {
                                listings
                            }
                        // Nested/overlapping folder picks list the same file twice; keep one.
                        val pairs =
                            allListings
                                .flatMap { (tree, listing) -> listing.audio.map { tree to it } }
                                .distinctBy { it.second.documentId }
                        // Pass 1: publish newly discovered audio files immediately (only when new files exist).
                        val placeholders =
                            pairs.mapNotNull { (treeUri, doc) ->
                                val id = ProviderId.composite(LOCAL, doc.documentId)
                                if (existing[id] != null) return@mapNotNull null
                                val uri = resolveDocUri(treeUri, doc)
                                fallbackEntity(doc, id, uri).copy(cachedAt = RETRY_NEXT_SCAN)
                            }
                        if (placeholders.isNotEmpty()) {
                            placeholders.chunked(DB_CHUNK).forEach { songDao.insertAllIfAbsent(it) }
                        }

                        // Pass 2: verify existence & read tags/embedded artwork in parallel.
                        val done = AtomicInteger(0)

                        @OptIn(ExperimentalCoroutinesApi::class)
                        val metadataDispatcher = Dispatchers.IO.limitedParallelism(PARALLEL_READS)
                        val found: List<SongEntity> =
                            coroutineScope {
                                pairs.map { (treeUri, doc) ->
                                    async(metadataDispatcher) {
                                        currentCoroutineContext().ensureActive()
                                        val id = ProviderId.composite(LOCAL, doc.documentId)
                                        val previous = existing[id]
                                        val uri = resolveDocUri(treeUri, doc)
                                        val unchanged =
                                            !force &&
                                                previous?.cachedAt == doc.lastModified &&
                                                doc.lastModified != 0L &&
                                                artworkCache.hasUsableArtwork(previous.artworkUrl)
                                        val entity =
                                            if (previous != null && unchanged) {
                                                // MediaStore rows can linger after an external file manager deletes a
                                                // file; verify existence fast before keeping an unchanged cached row.
                                                if (doc.fromMediaStore && !isStillAccessible(uri, doc.filePathHint)) {
                                                    null
                                                } else if (previous.streamUrl != uri.toString()) {
                                                    previous.copy(streamUrl = uri.toString())
                                                } else {
                                                    previous
                                                }
                                            } else {
                                                readTags(treeUri, doc, id, previous)
                                            }
                                        val n = done.incrementAndGet()
                                        if (n % PROGRESS_EVERY == 0 || n == pairs.size) {
                                            _status.value = ScanStatus.Scanning(n, pairs.size)
                                        }
                                        entity
                                    }
                                }.awaitAll().filterNotNull()
                            }
                        val changed = found.filter { it != existing[it.id] }
                        if (changed.isNotEmpty()) {
                            changed.chunked(DB_CHUNK).forEach { batch -> songDao.upsertAll(batch) }
                        }

                        val foundIds = found.mapTo(HashSet()) { it.id }
                        val toDelete =
                            if (!anyTreeFailed) {
                                existing.keys.filterNot { it in foundIds }
                            } else {
                                // Prune missing songs belonging to trees that succeeded even if another tree failed.
                                val succeededPrefixes =
                                    listings.mapNotNull { (tree, _) -> treeRootId(tree) } +
                                        listOfNotNull(CLIBEATS_DOWNLOADS_ROOT_ID.takeIf { cliBeatsDocs != null })
                                existing.keys.filter { id ->
                                    id !in foundIds && succeededPrefixes.any { prefix -> belongsToTree(id, prefix) }
                                }
                            }
                        if (toDelete.isNotEmpty()) {
                            toDelete.chunked(DB_CHUNK).forEach { batch -> songDao.deleteByIds(batch) }
                        }
                        if (!anyTreeFailed) {
                            val legacyDir = File(context.filesDir, ARTWORK_DIR)
                            if (legacyDir.exists()) runCatching { legacyDir.deleteRecursively() }
                            runCatching { artworkCache.deleteUnused(found.map { it.artworkUrl }) }
                        }
                        runCatching { artworkCache.shrinkSavedOnce() }

                        val keepPlaylistIds = HashSet<String>()
                        listings.forEach { (treeUri, listing) ->
                            val pathToId =
                                listing.audio.associate { doc ->
                                    doc.relativePath to ProviderId.composite(LOCAL, doc.documentId)
                                }
                            keepPlaylistIds += syncLocalPlaylists(treeUri, listing, pathToId)
                        }
                        if (!anyTreeFailed) {
                            playlistDao.getLocalFilePlaylistIds()
                                .filterNot { it in keepPlaylistIds }
                                .forEach { playlistDao.deleteById(it) }
                        }
                        val covers =
                            listings
                                .filterNot { (tree, _) -> tree.toString() == DEFAULT_MUSIC_URI }
                                .map { (tree, listing) ->
                                    CoverScan(tree, listing.audio.map(::scanned), listing.images.map(::scanned))
                                }
                        runCatching { animatedArtwork?.update(covers, complete = !anyTreeFailed) }
                        localLyrics.onScanCompleted()
                        _status.value = ScanStatus.Done(found.size)
                        found.size
                    } catch (e: Exception) {
                        _status.value = ScanStatus.Failed(e.message ?: "Scan failed")
                        throw e
                    }
                }
            }

        private fun scanned(doc: AudioDoc) = doc.relativePath to doc.documentId

        private fun treeRootId(treeUri: Uri): String? =
            if (treeUri.toString() == DEFAULT_MUSIC_URI) {
                DEFAULT_MUSIC_ROOT_ID
            } else {
                runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull()
            }

        private fun listDocuments(treeUri: Uri): Listing {
            if (treeUri.toString() == DEFAULT_MUSIC_URI) return listDefaultMusicFolder()
            val result = mutableListOf<AudioDoc>()
            val playlists = mutableListOf<AudioDoc>()
            val images = mutableListOf<AudioDoc>()
            // (documentId, normalized directory path inside the tree)
            val rootId = DocumentsContract.getTreeDocumentId(treeUri)
            val pending = ArrayDeque<Pair<String, String>>().apply { add(rootId to "") }
            val projection =
                arrayOf(
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_MIME_TYPE,
                    DocumentsContract.Document.COLUMN_LAST_MODIFIED,
                    DocumentsContract.Document.COLUMN_SIZE,
                )
            while (pending.isNotEmpty()) {
                val (parentId, parentPath) = pending.removeLast()
                val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentId)
                val cursor =
                    context.contentResolver.query(childrenUri, projection, null, null, null)
                        ?: throw IOException("Could not list music folder")
                cursor.use { c ->
                    if (c.extras.getBoolean(DocumentsContract.EXTRA_LOADING)) {
                        throw IOException("Folder is still loading")
                    }
                    var hasChildren = false
                    while (c.moveToNext()) {
                        hasChildren = true
                        val docId = c.getString(COL_ID) ?: continue
                        val name = c.getString(COL_NAME).orEmpty()
                        val mime = c.getString(COL_MIME).orEmpty()
                        val path = PlaylistFileParser.normalize(if (parentPath.isEmpty()) name else "$parentPath/$name")
                        val modified = if (c.isNull(COL_MODIFIED)) 0L else c.getLong(COL_MODIFIED)
                        val sizeBytes = if (c.isNull(COL_SIZE)) -1L else c.getLong(COL_SIZE)
                        when {
                            name.startsWith(".") -> Unit
                            mime == DocumentsContract.Document.MIME_TYPE_DIR -> pending.add(docId to path)
                            // Checked before isAudio: M3U mime types start with "audio/".
                            PlaylistFileParser.isPlaylistFile(mime, name) ->
                                playlists += AudioDoc(docId, name, modified, path)
                            isAudio(mime, name) && sizeBytes != 0L ->
                                result +=
                                    AudioDoc(
                                        documentId = docId,
                                        name = name,
                                        lastModified = modified,
                                        relativePath = path,
                                        filePathHint = primaryFilePathHint(docId),
                                    )
                            name.substringAfterLast('.', "").lowercase() in ANIMATED_COVER_EXTENSIONS ->
                                images += AudioDoc(docId, name, modified, path)
                        }
                    }
                    if (parentId == rootId && !hasChildren) verifyRootExists(treeUri, rootId)
                }
            }
            return Listing(result, playlists, images)
        }

        private fun primaryFilePathHint(documentId: String): String? {
            if (!documentId.startsWith("primary:")) return null
            val rel = documentId.removePrefix("primary:").trimStart('/')
            if (rel.isEmpty()) return null
            val base = runCatching { Environment.getExternalStorageDirectory() }.getOrNull() ?: return null
            return File(base, rel).absolutePath
        }

        private fun hasAudioPermission(): Boolean {
            val perm =
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    Manifest.permission.READ_MEDIA_AUDIO
                } else {
                    Manifest.permission.READ_EXTERNAL_STORAGE
                }
            return ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED
        }

        private fun listDefaultMusicFolder(): Listing {
            if (!hasAudioPermission()) throw IOException("Audio permission not granted")
            val audio = queryMediaStoreMusic()
            val playlists = scanDefaultMusicPlaylists()
            return Listing(audio, playlists)
        }

        private fun queryMediaStoreMusic(onlyCliBeats: Boolean = false): List<AudioDoc> {
            val result = mutableListOf<AudioDoc>()
            val useRelPath = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q

            @Suppress("DEPRECATION")
            val dataColumn = MediaStore.Audio.Media.DATA
            val pathColumn = if (useRelPath) MediaStore.Audio.Media.RELATIVE_PATH else dataColumn
            val projection =
                arrayOf(
                    MediaStore.Audio.Media._ID,
                    MediaStore.Audio.Media.DISPLAY_NAME,
                    MediaStore.Audio.Media.MIME_TYPE,
                    MediaStore.Audio.Media.DATE_MODIFIED,
                    pathColumn,
                    MediaStore.Audio.Media.SIZE,
                    MediaStore.Audio.Media.TITLE,
                    MediaStore.Audio.Media.ARTIST,
                    MediaStore.Audio.Media.ALBUM,
                    MediaStore.Audio.Media.DURATION,
                    dataColumn,
                )
            val baseSelection =
                if (useRelPath) {
                    "(${MediaStore.Audio.Media.RELATIVE_PATH} LIKE ? OR ${MediaStore.Audio.Media.RELATIVE_PATH} = ?)"
                } else {
                    "$pathColumn LIKE ?"
                }
            val selection =
                buildString {
                    append(baseSelection)
                    append(" AND ${MediaStore.Audio.Media.SIZE} > 0")
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        append(" AND ${MediaStore.Audio.Media.IS_PENDING} = 0")
                    }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        append(" AND ${MediaStore.Audio.Media.IS_TRASHED} = 0")
                    }
                }
            val args =
                when {
                    onlyCliBeats && useRelPath -> arrayOf("Music/CLIBeats/%", "Music/CLIBeats")
                    onlyCliBeats -> arrayOf("%/Music/CLIBeats/%")
                    useRelPath -> arrayOf("Music/%", "Music")
                    else -> arrayOf("%/Music/%")
                }
            context.contentResolver.query(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                projection,
                selection,
                args,
                null,
            )?.use { c ->
                while (c.moveToNext()) {
                    val mediaId = c.getLong(MEDIA_COL_ID)
                    val name = c.getString(MEDIA_COL_NAME).orEmpty()
                    val mime = c.getString(MEDIA_COL_MIME).orEmpty()
                    val rawModified = if (c.isNull(MEDIA_COL_MODIFIED)) 0L else c.getLong(MEDIA_COL_MODIFIED)
                    val modifiedMs = rawModified * MS_PER_SEC
                    val rawPath = c.getString(MEDIA_COL_PATH).orEmpty()
                    val sizeBytes = if (c.isNull(MEDIA_COL_SIZE)) 0L else c.getLong(MEDIA_COL_SIZE)
                    if (!isValidMediaStoreEntry(name, mime, sizeBytes, rawPath)) continue
                    val title = if (c.isNull(MEDIA_COL_TITLE)) null else c.getString(MEDIA_COL_TITLE)
                    val artist = if (c.isNull(MEDIA_COL_ARTIST)) null else c.getString(MEDIA_COL_ARTIST)
                    val album = if (c.isNull(MEDIA_COL_ALBUM)) null else c.getString(MEDIA_COL_ALBUM)
                    val durationMs = if (c.isNull(MEDIA_COL_DURATION)) 0L else c.getLong(MEDIA_COL_DURATION)
                    val fileHint = if (c.isNull(MEDIA_COL_DATA)) null else c.getString(MEDIA_COL_DATA)
                    val folderInPrimary = extractPrimaryMusicDir(rawPath, useRelPath)
                    val docId = "primary:$folderInPrimary/$name"
                    val subDir = folderInPrimary.removePrefix("Music").trim('/')
                    val relPath = PlaylistFileParser.normalize(if (subDir.isEmpty()) name else "$subDir/$name")
                    val contentUri = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, mediaId)
                    result +=
                        AudioDoc(
                            documentId = docId,
                            name = name,
                            lastModified = modifiedMs,
                            relativePath = relPath,
                            contentUri = contentUri,
                            filePathHint = fileHint,
                            indexedTitle = cleanMediaStoreTag(title),
                            indexedArtist = cleanMediaStoreTag(artist),
                            indexedAlbum = cleanMediaStoreTag(album),
                            indexedDurationMs = durationMs.coerceAtLeast(0L),
                            fromMediaStore = true,
                        )
                }
            }
            return result
        }

        private fun cleanMediaStoreTag(value: String?): String? =
            value?.trim()?.takeIf { it.isNotEmpty() && !it.equals("<unknown>", ignoreCase = true) }

        private fun isStillAccessible(
            uri: Uri,
            filePathHint: String?,
        ): Boolean {
            if (!filePathHint.isNullOrBlank()) {
                val file = File(filePathHint)
                if (file.isFile && file.length() > 0L) return true
            }
            return try {
                context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { afd ->
                    afd.length != 0L
                } ?: false
            } catch (_: FileNotFoundException) {
                false
            } catch (_: IllegalArgumentException) {
                false
            } catch (_: SecurityException) {
                // Revoked permission is not proof of deletion; keep existing row.
                true
            } catch (_: Exception) {
                false
            }
        }

        private fun isDefinitelyMissing(
            uri: Uri,
            filePathHint: String?,
        ): Boolean {
            if (!filePathHint.isNullOrBlank()) {
                val file = File(filePathHint)
                if (file.isFile && file.length() > 0L) return false
            }
            return try {
                val afd = context.contentResolver.openAssetFileDescriptor(uri, "r") ?: return true
                afd.use { it.length == 0L }
            } catch (_: FileNotFoundException) {
                true
            } catch (_: IllegalArgumentException) {
                true
            } catch (_: Exception) {
                false
            }
        }

        private fun extractPrimaryMusicDir(
            rawPath: String,
            useRelPath: Boolean,
        ): String {
            val normalized = rawPath.replace('\\', '/').trimEnd('/')
            if (useRelPath) return normalized.ifBlank { "Music" }
            val idx = normalized.indexOf("/Music")
            val dir = normalized.substringBeforeLast('/', "")
            return if (idx >= 0) dir.substring(idx + 1).ifBlank { "Music" } else "Music"
        }

        private fun scanDefaultMusicPlaylists(): List<AudioDoc> {
            val playlists = mutableListOf<AudioDoc>()
            val musicDir =
                runCatching {
                    @Suppress("DEPRECATION")
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC)
                }.getOrNull()
            if (musicDir != null && musicDir.isDirectory && musicDir.canRead()) {
                val baseLen = musicDir.absolutePath.length
                runCatching {
                    musicDir.walkTopDown().maxDepth(MAX_PLAYLIST_WALK_DEPTH).forEach { file ->
                        if (file.isFile && PlaylistFileParser.isPlaylistFile("", file.name)) {
                            val rel = file.absolutePath.drop(baseLen).replace('\\', '/').trimStart('/')
                            val normalizedRel = PlaylistFileParser.normalize(rel)
                            val docId = "primary:Music/$rel"
                            playlists +=
                                AudioDoc(docId, file.name, file.lastModified(), normalizedRel, Uri.fromFile(file))
                        }
                    }
                }
            }
            return playlists
        }

        private fun verifyRootExists(
            treeUri: Uri,
            rootId: String,
        ) {
            val root = DocumentsContract.buildDocumentUriUsingTree(treeUri, rootId)
            val columns = arrayOf(DocumentsContract.Document.COLUMN_MIME_TYPE)
            val exists =
                context.contentResolver.query(root, columns, null, null, null)?.use { cursor ->
                    cursor.moveToFirst() && cursor.getString(0) == DocumentsContract.Document.MIME_TYPE_DIR
                }
            if (exists != true) throw IOException("Music folder is unavailable")
        }

        /** Mirrors one folder's M3U/M3U8/PLS files as read-only `localpl:` playlists; returns their ids. */
        private suspend fun syncLocalPlaylists(
            treeUri: Uri,
            listing: Listing,
            pathToId: Map<String, String>,
        ): Set<String> {
            val nameToIds = pathToId.entries.groupBy({ it.key.substringAfterLast('/') }, { it.value })
            val keepIds = HashSet<String>()
            listing.playlists.forEach { doc ->
                val content =
                    runCatching {
                        val uri = resolveDocUri(treeUri, doc)
                        context.contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) }
                    }.getOrNull() ?: return@forEach
                val dir = doc.relativePath.substringBeforeLast('/', "")
                val songIds =
                    PlaylistFileParser.parseEntries(doc.name, content)
                        .mapNotNull { PlaylistFileParser.resolve(it, dir, pathToId, nameToIds) }
                        .distinct()
                val id = LOCAL_PLAYLIST_PREFIX + doc.documentId
                val now = System.currentTimeMillis()
                playlistDao.replaceLocalPlaylist(
                    PlaylistEntity(
                        id = id,
                        name = doc.name.substringBeforeLast('.'),
                        description = doc.relativePath,
                        artworkUrl = null,
                        trackCount = songIds.size,
                        isOwned = false,
                        providerId = LOCAL,
                        createdAt = doc.lastModified.takeIf { it > 0 } ?: now,
                        updatedAt = now,
                    ),
                    songIds,
                )
                keepIds += id
            }
            return keepIds
        }

        /**
         * Reads [doc]'s tags and cover.
         * Returns `null` when the file no longer exists on disk (e.g. stale MediaStore row after
         * external deletion) so the caller prunes it cleanly instead of resurrecting a dead song.
         */
        private fun readTags(
            treeUri: Uri,
            doc: AudioDoc,
            id: String,
            previous: SongEntity?,
        ): SongEntity? {
            val uri = resolveDocUri(treeUri, doc)
            if (doc.fromMediaStore && !isStillAccessible(uri, doc.filePathHint)) {
                return null
            }
            val retriever = MediaMetadataRetriever()
            var title: String? = doc.indexedTitle
            var artist: String? = doc.indexedArtist
            var album: String? = doc.indexedAlbum
            var durationMs = doc.indexedDurationMs
            var artworkPath: String? = null
            try {
                retriever.setDataSource(context, uri)
                title = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
                    ?.takeIf { it.isNotBlank() } ?: title
                artist =
                    (
                        retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
                            ?: retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST)
                    )?.takeIf { it.isNotBlank() } ?: artist
                album = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM)
                    ?.takeIf { it.isNotBlank() } ?: album
                durationMs =
                    retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
                        ?.takeIf { it > 0L } ?: durationMs
                var picture = retriever.embeddedPicture
                val needFallback =
                    doc.name.substringAfterLast('.', "").lowercase() in WEBM_EXTENSIONS &&
                        (title.isNullOrBlank() || artist.isNullOrBlank() || album.isNullOrBlank() || picture == null)
                if (needFallback) {
                    val webm = readWebmFallbackTags(uri)
                    title = title?.takeIf { it.isNotBlank() } ?: webm?.title
                    artist = artist?.takeIf { it.isNotBlank() } ?: webm?.artist
                    album = album?.takeIf { it.isNotBlank() } ?: webm?.album
                    if (picture == null) picture = webm?.coverArt
                }
                artworkPath =
                    picture?.let { artworkCache.save(id, it) ?: throw IOException("Could not save local artwork") }
            } catch (e: FileNotFoundException) {
                return null
            } catch (e: Exception) {
                if (isDefinitelyMissing(uri, doc.filePathHint)) return null
                // Transient/unreadable format: keep what we had (or filename fallbacks), and retry next scan.
                return (previous ?: fallbackEntity(doc, id, uri)).copy(cachedAt = RETRY_NEXT_SCAN)
            } finally {
                runCatching { retriever.release() }
            }
            return SongEntity(
                id = id,
                title = title?.takeIf { it.isNotBlank() } ?: doc.name.substringBeforeLast('.'),
                artist = artist?.takeIf { it.isNotBlank() } ?: UNKNOWN_ARTIST,
                album = album?.takeIf { it.isNotBlank() } ?: UNKNOWN_ALBUM,
                durationMs = durationMs,
                artworkUrl = artworkPath,
                streamUrl = uri.toString(),
                providerId = LOCAL,
                cachedAt = doc.lastModified,
            )
        }

        private fun readWebmFallbackTags(uri: Uri): com.clibeats.data.download.WebmTagData? =
            runCatching {
                context.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                    java.io.FileInputStream(pfd.fileDescriptor).use { input ->
                        com.clibeats.data.download.WebmTagWriter.readTags(
                            com.clibeats.data.lyrics.ChannelSource(input.channel),
                        )
                    }
                }
            }.getOrNull()

        private fun fallbackEntity(
            doc: AudioDoc,
            id: String,
            uri: Uri,
        ) = SongEntity(
            id = id,
            title = doc.indexedTitle ?: doc.name.substringBeforeLast('.'),
            artist = doc.indexedArtist ?: UNKNOWN_ARTIST,
            album = doc.indexedAlbum ?: UNKNOWN_ALBUM,
            durationMs = doc.indexedDurationMs,
            artworkUrl = null,
            streamUrl = uri.toString(),
            providerId = LOCAL,
            cachedAt = doc.lastModified,
        )

        companion object {
            const val LOCAL = "local"
            const val LOCAL_PLAYLIST_PREFIX = "localpl:"

            /** Sentinel URI representing Android's default `Internal Storage / Music` folder via MediaStore. */
            const val DEFAULT_MUSIC_URI = "clibeats://default-music"
            private const val DEFAULT_MUSIC_ROOT_ID = "primary:Music"
            private const val CLIBEATS_DOWNLOADS_URI = "clibeats://downloads-music"
            private const val CLIBEATS_DOWNLOADS_ROOT_ID = "primary:Music/CLIBeats"
            private const val MAX_PLAYLIST_WALK_DEPTH = 6
            private const val MEDIA_COL_ID = 0
            private const val MEDIA_COL_NAME = 1
            private const val MEDIA_COL_MIME = 2
            private const val MEDIA_COL_MODIFIED = 3
            private const val MEDIA_COL_PATH = 4
            private const val MEDIA_COL_SIZE = 5
            private const val MEDIA_COL_TITLE = 6
            private const val MEDIA_COL_ARTIST = 7
            private const val MEDIA_COL_ALBUM = 8
            private const val MEDIA_COL_DURATION = 9
            private const val MEDIA_COL_DATA = 10
            private const val MS_PER_SEC = 1_000L
            private const val UNKNOWN_ARTIST = "Unknown Artist"
            private const val UNKNOWN_ALBUM = "Unknown Album"
            private const val PROGRESS_EVERY = 10

            /** Bounded IO parallelism for fast multi-file metadata extraction on flash storage. */
            private const val PARALLEL_READS = 8

            /** cached_at for a file whose tags couldn't be read: never matches a real date, so it's retried. */
            private const val RETRY_NEXT_SCAN = 0L
            private const val COL_ID = 0
            private const val COL_NAME = 1
            private const val COL_MIME = 2
            private const val COL_MODIFIED = 3
            private const val COL_SIZE = 4
            private const val DB_CHUNK = 500
            private val AUDIO_EXTENSIONS =
                setOf("flac", "mp3", "wav", "m4a", "aac", "ogg", "oga", "opus", "alac", "weba", "webm", "mka")
            private val WEBM_EXTENSIONS = setOf("weba", "webm", "mka")

            /** ExoPlayer has no AIFF reader: listing these would only add songs that fail to play. */
            private val UNPLAYABLE_EXTENSIONS = setOf("aiff", "aif", "aifc")

            /** True when local song [songId] (`local:<documentId>`) lives inside a tree rooted at [treeRootId]. */
            internal fun belongsToTree(
                songId: String,
                treeRootId: String,
            ): Boolean {
                val docId = ProviderId.rawSourceId(LOCAL, songId)
                val normalizedRoot = treeRootId.trimEnd('/')
                return docId == normalizedRoot || docId.startsWith("$normalizedRoot/")
            }

            fun isAudio(
                mime: String,
                name: String,
            ): Boolean {
                if (name.isBlank() || name.startsWith(".")) return false
                val extension = name.substringAfterLast('.', "").lowercase()
                val unplayable = extension == "lrc" || extension in UNPLAYABLE_EXTENSIONS || mime.contains("aiff")
                return !unplayable && (mime.startsWith("audio/") || extension in AUDIO_EXTENSIONS)
            }

            /** Filters out orphaned/zero-byte/pending/hidden MediaStore ghost rows (e.g. `_size = NULL`). */
            internal fun isValidMediaStoreEntry(
                name: String,
                mime: String,
                sizeBytes: Long,
                rawPath: String,
            ): Boolean {
                if (sizeBytes <= 0L || !isAudio(mime, name)) return false
                val segments = rawPath.replace('\\', '/').split('/')
                return segments.none { it.startsWith(".") }
            }
        }
    }
