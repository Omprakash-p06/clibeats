// ForbiddenImport: data-layer self-imports are legitimate
@file:Suppress(
    "ForbiddenImport",
    "TooGenericExceptionCaught",
    "ReturnCount",
    "LongParameterList",
    "TooManyFunctions",
    "LargeClass",
)
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.clibeats.data.download

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import coil.ImageLoader
import com.clibeats.data.lyrics.ByteArraySource
import com.clibeats.data.lyrics.LrcFormatter
import com.clibeats.data.lyrics.LrcParser
import com.clibeats.data.lyrics.TagLyricsReader
import com.clibeats.data.lyrics.online.OnlineLyricsRepository
import com.clibeats.data.lyrics.online.OnlineLyricsResult
import com.clibeats.data.lyrics.pickBest
import com.clibeats.domain.model.Lyrics
import com.clibeats.domain.model.Track
import com.clibeats.util.ARTWORK_FULL_PX
import com.clibeats.util.ARTWORK_THUMB_PX
import com.clibeats.util.DiagnosticLogger
import com.clibeats.util.artworkUrlFor
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.coroutineContext

data class ExportResult(
    val exportedCount: Int,
    val failedCount: Int,
    val folderLabel: String,
    val redownloadedCount: Int = 0,
    val skippedCount: Int = 0,
)

data class SavedMusicFile(
    val pathOrUri: String,
    val sizeBytes: Long,
    val mimeType: String,
)

internal class PreloadedExportAssets(
    val lyrics: Lyrics?,
    val coverBytes: ByteArray?,
)

/** Copies downloaded songs as Ogg Opus files with embedded tags and lyrics. */
@Singleton
class DownloadExporter
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
        private val store: DownloadStore,
        private val onlineLyrics: dagger.Lazy<OnlineLyricsRepository>? = null,
        private val downloadCovers: DownloadCovers? = null,
        private val imageLoader: dagger.Lazy<ImageLoader>? = null,
        private val okHttpClient: OkHttpClient? = null,
    ) {
        suspend fun exportDownloads(
            treeUri: Uri,
            songIds: Set<String>?,
            onProgress: (String?) -> Unit,
            redownload: suspend (ExportableDownload) -> ExportableDownload?,
        ): ExportResult =
            withContext(Dispatchers.IO) {
                val parentDocUri = parentDocumentUri(treeUri)
                val existingNames = listChildNames(parentDocUri).toMutableSet()
                exportItems(
                    songIds = songIds,
                    folderLabel = labelFor(treeUri),
                    existingNames = existingNames,
                    onProgress = onProgress,
                    redownload = redownload,
                ) { bytes, targetName, mimeType ->
                    copyFileToTree(bytes, parentDocUri, targetName)
                    scanExportedDocument(parentDocUri, targetName, mimeType)
                }
            }

        /**
         * Exports downloaded songs directly into `Internal Storage / Music / CLIBeats` without
         * requiring a manual SAF folder picker.
         */
        suspend fun exportDownloadsToDefaultMusicFolder(
            songIds: Set<String>?,
            onProgress: (String?) -> Unit,
            redownload: suspend (ExportableDownload) -> ExportableDownload?,
        ): ExportResult =
            withContext(Dispatchers.IO) {
                val existingNames = listDefaultMusicFolderNames().toMutableSet()
                exportItems(
                    songIds = songIds,
                    folderLabel = DEFAULT_EXPORT_FOLDER_LABEL,
                    existingNames = existingNames,
                    onProgress = onProgress,
                    redownload = redownload,
                ) { bytes, targetName, mimeType ->
                    copyFileToDefaultMusicFolder(bytes, targetName, mimeType)
                }
            }

        private fun ExportableDownload.exportBaseName(): String {
            val (song, performer) = cleanCredits(title, artist)
            return sanitizeBaseName(song, performer)
        }

        private enum class ExportKind(
            val extension: String,
            val mimeType: String,
        ) {
            OPUS("opus", AUDIO_OGG_MIME),
            M4A("m4a", AUDIO_MP4_MIME),
        }

        private fun detectExportKind(item: ExportableDownload): ExportKind? {
            val head = readSourceHead(item) ?: return null
            return when {
                OpusExport.sourceFormat(head) != null -> ExportKind.OPUS
                isMp4Bytes(head) -> ExportKind.M4A
                else -> null
            }
        }

        private fun readSourceHead(item: ExportableDownload): ByteArray? =
            runCatching {
                val input =
                    if (item.contentUri != null) {
                        context.contentResolver.openInputStream(Uri.parse(item.contentUri))
                    } else {
                        item.file.inputStream()
                    } ?: return null
                input.use { stream ->
                    val buf = ByteArray(HEAD_SNIFF_LIMIT)
                    var offset = 0
                    while (offset < buf.size) {
                        val read = stream.read(buf, offset, buf.size - offset)
                        if (read <= 0) break
                        offset += read
                    }
                    buf.copyOf(offset)
                }
            }.getOrNull()

        private fun readSourceBytes(item: ExportableDownload): ByteArray =
            if (item.contentUri != null) {
                context.contentResolver.openInputStream(Uri.parse(item.contentUri))?.use { it.readBytes() }
                    ?: throw IOException("Cannot read ${item.contentUri}")
            } else {
                item.file.readBytes()
            }

        private fun isMp4Bytes(head: ByteArray): Boolean =
            head.size >= MP4_MIN_HEADER && String(head, MP4_FTYP_OFFSET, MP4_FTYP_LEN, Charsets.ISO_8859_1) == "ftyp"

        private suspend fun exportItems(
            songIds: Set<String>?,
            folderLabel: String,
            existingNames: MutableSet<String>,
            onProgress: (String?) -> Unit,
            redownload: suspend (ExportableDownload) -> ExportableDownload?,
            writeTarget: (ByteArray, String, String) -> Unit,
        ): ExportResult {
            val items = store.exportableDownloads(songIds).filter { it.providerId != "local" }
            val sources =
                items.filterNot { item ->
                    val base = item.exportBaseName().lowercase()
                    "$base.opus" in existingNames || "$base.m4a" in existingNames
                }.associateWith { detectExportKind(it) }
            val skipped = items.size - sources.size
            val upgradeCount = sources.values.count { it == null }
            var exported = 0
            var redownloaded = 0
            var attempted = 0
            for ((original, kind) in sources) {
                coroutineContext.ensureActive()
                val item =
                    if (kind == null) {
                        attempted++
                        onProgress("Re-downloading $attempted of $upgradeCount…")
                        val replacement = redownload(original)
                        onProgress(null)
                        if (replacement != null) redownloaded++
                        replacement
                    } else {
                        original
                    }
                val resolvedKind = item?.let { kind ?: detectExportKind(it) }
                val ready = item != null && resolvedKind != null
                if (ready && exportSong(item!!, resolvedKind!!, existingNames, writeTarget)) {
                    exported++
                }
            }
            return ExportResult(exported, sources.size - exported, folderLabel, redownloaded, skipped)
        }

        @Suppress("ThrowsCount")
        private suspend fun exportSong(
            item: ExportableDownload,
            kind: ExportKind,
            existingNames: MutableSet<String>,
            writeTarget: (ByteArray, String, String) -> Unit,
        ): Boolean {
            return try {
                val (remuxed, tagHint) =
                    when (kind) {
                        ExportKind.OPUS -> {
                            val source = readSourceBytes(item)
                            val opus = OpusExport.toOgg(source) ?: throw IOException("Could not remux Opus")
                            opus to "export.opus"
                        }
                        ExportKind.M4A -> {
                            val bytes = readStandardM4aBytes(item)
                            bytes to "export.m4a"
                        }
                    }
                val metadata = buildExportMetadata(item.toTrack(), remuxed)
                val tagged =
                    AudioTagWriter.writeBytes(remuxed, tagHint, metadata)
                        ?: throw IOException("Could not write tags for $tagHint")
                coroutineContext.ensureActive()
                val baseName = sanitizeBaseName(metadata.title, metadata.artist)
                val targetName = uniqueFileName(baseName, existingNames, kind.extension)
                writeTarget(tagged, targetName, kind.mimeType)
                existingNames.add(targetName.lowercase())
                true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                DiagnosticLogger.logError("DownloadExporter", "EXPORT_FAILED", "${item.songId}: ${e.message}")
                false
            }
        }

        private fun readStandardM4aBytes(item: ExportableDownload): ByteArray {
            val sourceFile: File
            var tempInput: File? = null
            if (item.contentUri != null) {
                val raw = readSourceBytes(item)
                val tmp = File.createTempFile("clibeats-src-", ".m4a", context.cacheDir)
                tmp.writeBytes(raw)
                tempInput = tmp
                sourceFile = tmp
            } else {
                sourceFile = item.file
            }
            return try {
                if (!Mp4FastStartRemuxer.isFragmentedMp4(sourceFile)) return sourceFile.readBytes()
                val tempOut = File.createTempFile("clibeats-m4a-", ".m4a", context.cacheDir)
                try {
                    if (Mp4FastStartRemuxer.remuxToStandardM4a(sourceFile, tempOut) && tempOut.length() > 0L) {
                        tempOut.readBytes()
                    } else {
                        sourceFile.readBytes()
                    }
                } finally {
                    tempOut.delete()
                }
            } finally {
                tempInput?.delete()
            }
        }

        /**
         * Prefetches cover bytes and lyrics with a tight timeout so they can run in parallel
         * with the audio stream download and add zero extra latency when finalizing.
         */
        internal suspend fun prefetchAssetsForDownload(track: Track): PreloadedExportAssets =
            withContext(Dispatchers.IO) {
                val cachedLyrics = onlineLyrics?.get()?.cached(track)
                val lyricsDeferred =
                    async {
                        cachedLyrics ?: withTimeoutOrNull(INLINE_LYRICS_TIMEOUT_MS) { resolveLyrics(track) }
                    }
                val coverDeferred =
                    async {
                        withTimeoutOrNull(INLINE_COVER_TIMEOUT_MS) { resolveCoverBytes(track.artworkUrl) }
                    }
                PreloadedExportAssets(
                    lyrics = lyricsDeferred.await(),
                    coverBytes = coverDeferred.await(),
                )
            }

        /**
         * Remuxes [sourceFile] losslessly to `.opus` or `.m4a` with full metadata, cover art, and lyrics,
         * and writes it directly into `Internal Storage / Music / CLIBeats`.
         */
        internal suspend fun saveToMusicFolder(
            track: Track,
            sourceFile: File,
            preloaded: PreloadedExportAssets? = null,
        ): SavedMusicFile? =
            withContext(Dispatchers.IO) {
                val prepared = prepareTaggedAudio(track, sourceFile, preloaded) ?: return@withContext null
                val (taggedBytes, format) = prepared
                val (cleanTitle, cleanArtist) = cleanCredits(track.title, track.artist)
                val baseName = sanitizeBaseName(cleanTitle, cleanArtist)
                val existingNames = listDefaultMusicFolderNames()
                val targetName = uniqueFileName(baseName, existingNames, format.extension)
                writeToDefaultMusicFolder(taggedBytes, targetName, format.mimeType)
            }

        /** Looks up an existing `.opus` or `.m4a` file for [track] in `Internal Storage / Music / CLIBeats`. */
        internal fun findInDefaultMusicFolder(track: Track): SavedMusicFile? {
            val (cleanTitle, cleanArtist) = cleanCredits(track.title, track.artist)
            val base = sanitizeBaseName(cleanTitle, cleanArtist).lowercase()
            val expectedNames = setOf("$base.opus", "$base.m4a")
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                findInMediaStoreMusicFolder(expectedNames)
            } else {
                findInLegacyMusicFolder(expectedNames)
            }
        }

        private fun findInMediaStoreMusicFolder(expectedNames: Set<String>): SavedMusicFile? {
            val projection =
                arrayOf(
                    MediaStore.Audio.Media._ID,
                    MediaStore.Audio.Media.DISPLAY_NAME,
                    MediaStore.Audio.Media.RELATIVE_PATH,
                    MediaStore.Audio.Media.SIZE,
                    MediaStore.Audio.Media.MIME_TYPE,
                )
            val selection =
                buildString {
                    append("${MediaStore.Audio.Media.RELATIVE_PATH} LIKE ?")
                    append(" AND ${MediaStore.Audio.Media.SIZE} > 0")
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        append(" AND ${MediaStore.Audio.Media.IS_PENDING} = 0")
                    }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        append(" AND ${MediaStore.Audio.Media.IS_TRASHED} = 0")
                    }
                }
            return runCatching {
                context.contentResolver.query(
                    MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                    projection,
                    selection,
                    arrayOf("$DEFAULT_EXPORT_FOLDER_LABEL%"),
                    null,
                )?.use { cursor ->
                    while (cursor.moveToNext()) {
                        val rel = cursor.getString(MEDIA_COL_REL_PATH).orEmpty().replace('\\', '/').trimEnd('/')
                        val name = cursor.getString(MEDIA_COL_NAME).orEmpty().lowercase()
                        if (rel.equals(DEFAULT_EXPORT_FOLDER_LABEL, ignoreCase = true) && name in expectedNames) {
                            val id = cursor.getLong(MEDIA_COL_ID)
                            val size = cursor.getLong(MEDIA_COL_SIZE)
                            val mime = cursor.getString(MEDIA_COL_MIME)?.takeIf { it.isNotBlank() } ?: AUDIO_OGG_MIME
                            val uri = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id)
                            if (store.available(uri.toString())) {
                                return@use SavedMusicFile(uri.toString(), size, mime)
                            }
                        }
                    }
                    null
                }
            }.getOrNull()
        }

        private fun findInLegacyMusicFolder(expectedNames: Set<String>): SavedMusicFile? {
            @Suppress("DEPRECATION")
            val musicDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC)
            val dir = File(musicDir, DEFAULT_EXPORT_SUBDIR)
            val match =
                dir.listFiles()?.firstOrNull { file ->
                    file.isFile && file.length() > 0L && file.name.lowercase() in expectedNames
                } ?: return null
            val mime = if (match.extension.equals("m4a", ignoreCase = true)) AUDIO_MP4_MIME else AUDIO_OGG_MIME
            return SavedMusicFile(match.absolutePath, match.length(), mime)
        }

        /**
         * Remuxes [sourceFile] losslessly to Ogg Opus (`.opus`) or standard MP4/AAC (`.m4a`) — never `.webm` —
         * and embeds cleaned title/artist/album/albumArtist tags, baseline JPEG album art, and best synced/syllable
         * lyrics. Used both by Export and by Music/CLIBeats downloads.
         */
        internal suspend fun prepareTaggedAudio(
            track: Track,
            sourceFile: File,
            preloaded: PreloadedExportAssets? = null,
        ): Pair<ByteArray, DownloadFormat>? =
            withContext(Dispatchers.IO) {
                val item =
                    ExportableDownload(
                        songId = track.id,
                        title = track.title,
                        artist = track.artist,
                        album = track.album,
                        durationMs = track.durationMs,
                        artworkUrl = track.artworkUrl,
                        providerId = track.providerId,
                        file = sourceFile,
                        mimeType = "",
                    )
                val kind = detectExportKind(item) ?: return@withContext null
                val (remuxed, tagHint) =
                    when (kind) {
                        ExportKind.OPUS -> {
                            val opus = OpusExport.toOgg(sourceFile.readBytes()) ?: return@withContext null
                            opus to "export.opus"
                        }
                        ExportKind.M4A -> readStandardM4aBytes(item) to "export.m4a"
                    }
                val metadata = buildExportMetadata(track, remuxed, preloaded)
                val tagged = AudioTagWriter.writeBytes(remuxed, tagHint, metadata) ?: remuxed
                tagged to DownloadFormat(kind.extension, kind.mimeType)
            }

        private suspend fun buildExportMetadata(
            track: Track,
            source: ByteArray,
            preloaded: PreloadedExportAssets? = null,
        ): AudioExportMetadata {
            val (title, artist) = cleanCredits(track.title, track.artist)
            val album = AudioExportMetadata.normalizeAlbum(track.album, title)
            val embedded = TagLyricsReader.read(ByteArraySource(source)).mapNotNull(LrcParser::parse)
            val resolvedLyrics =
                if (preloaded != null) {
                    preloaded.lyrics ?: onlineLyrics?.get()?.cached(track)
                } else {
                    onlineLyrics?.get()?.cached(track) ?: resolveLyrics(track)
                }
            val lyrics = pickBest(embedded + listOfNotNull(resolvedLyrics))
            val (plain, timed) = formatExportLyrics(lyrics)
            val coverBytes =
                if (preloaded != null) {
                    preloaded.coverBytes ?: track.artworkUrl?.takeIf { it.isNotBlank() }?.let(::readLocalOrCachedCover)
                } else {
                    resolveCoverBytes(track.artworkUrl)
                }
            return AudioExportMetadata(
                title = title,
                artist = artist,
                album = album,
                albumArtist = AudioTagWriter.cleanValue(artist.substringBefore(',')),
                lyrics = timed ?: plain,
                coverArt = coverBytes,
                coverMimeType = coverBytes?.let { "image/jpeg" },
                unsyncedLyrics = plain,
            )
        }

        private suspend fun resolveLyrics(track: Track): Lyrics? {
            val repo = onlineLyrics?.get() ?: return null
            if (track.title.isBlank()) return repo.cached(track)
            return try {
                (repo.lyricsFor(track, preferSyllables = true) as? OnlineLyricsResult.Found)?.lyrics
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                DiagnosticLogger.logError("DownloadExporter", "LYRICS_LOOKUP_FAILED", "${track.id}: ${e.message}")
                null
            }
        }

        @OptIn(coil.annotation.ExperimentalCoilApi::class)
        private suspend fun resolveCoverBytes(artworkUrl: String?): ByteArray? {
            val url = artworkUrl?.takeIf { it.isNotBlank() } ?: return null
            readLocalOrCachedCover(url)?.let { return it }
            if (!url.startsWith("http")) return null
            val client = okHttpClient ?: return null
            val fetchUrl = artworkUrlFor(url, ARTWORK_FULL_PX) ?: url
            val fetched =
                withTimeoutOrNull(COVER_FETCH_TIMEOUT_MS) {
                    runCatching {
                        client.newCall(Request.Builder().url(fetchUrl).build()).execute().use { resp ->
                            if (resp.isSuccessful) resp.body?.bytes()?.takeIf { it.isNotEmpty() } else null
                        }
                    }.getOrNull()
                }
            return fetched?.let(::normalizeCoverBytes)
        }

        @OptIn(coil.annotation.ExperimentalCoilApi::class)
        private fun readLocalOrCachedCover(url: String): ByteArray? {
            downloadCovers?.fileFor(url)?.takeIf { it.isFile && it.length() > 0L }?.let { file ->
                runCatching { file.readBytes() }.getOrNull()?.let { bytes ->
                    normalizeCoverBytes(bytes)?.let { return it }
                }
            }
            val diskCache = imageLoader?.get()?.diskCache ?: return null
            val keys = listOfNotNull(artworkUrlFor(url, ARTWORK_FULL_PX), artworkUrlFor(url, ARTWORK_THUMB_PX), url)
            for (candidateKey in keys.distinct()) {
                val cachedBytes =
                    runCatching {
                        diskCache.openSnapshot(candidateKey)?.use { snapshot ->
                            snapshot.data.toFile().takeIf { it.isFile && it.length() > 0L }?.readBytes()
                        }
                    }.getOrNull()
                if (cachedBytes != null) {
                    normalizeCoverBytes(cachedBytes)?.let { return it }
                }
            }
            return null
        }

        private fun normalizeCoverBytes(rawBytes: ByteArray): ByteArray? =
            DownloadCovers.transcodeToBaselineJpeg(rawBytes, maxBytes = MAX_COVER_BYTES)

        @Suppress("ThrowsCount")
        private fun copyFileToTree(
            bytes: ByteArray,
            parentDocUri: Uri,
            displayName: String,
        ) {
            val resolver = context.contentResolver
            val mimeType = exportMimeType(displayName, MimeTypeMap.getSingleton()::getMimeTypeFromExtension)
            val expectedBytes = bytes.size.toLong()
            var uri =
                DocumentsContract.createDocument(resolver, parentDocUri, mimeType, displayName)
                    ?: throw IOException("Cannot create $displayName")
            try {
                if (documentName(uri) != displayName) {
                    uri = DocumentsContract.renameDocument(resolver, uri, displayName)
                        ?: throw IOException("Cannot rename document to $displayName")
                    if (documentName(uri) != displayName) throw IOException("Provider changed the name $displayName")
                }
                val out = resolver.openOutputStream(uri, "w") ?: throw IOException("Cannot open $displayName")
                val written = writeBytes(bytes, out)
                if (written != expectedBytes) throw IOException("Exported byte count mismatch for $displayName")
            } catch (e: Exception) {
                runCatching { DocumentsContract.deleteDocument(resolver, uri) }
                throw e
            }
        }

        private fun documentName(uri: Uri): String? {
            val projection = arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            return context.contentResolver.query(uri, projection, null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        }

        private fun scanExportedDocument(
            parentDocUri: Uri,
            displayName: String,
            mimeType: String,
        ) {
            runCatching {
                val docId = DocumentsContract.getDocumentId(parentDocUri)
                if (!docId.startsWith("primary:")) return
                val relDir = docId.removePrefix("primary:").trim('/')
                val baseDir = Environment.getExternalStorageDirectory() ?: return
                val exportedFile =
                    if (relDir.isEmpty()) {
                        File(baseDir, displayName)
                    } else {
                        File(File(baseDir, relDir), displayName)
                    }
                if (exportedFile.isFile) {
                    MediaScannerConnection.scanFile(
                        context,
                        arrayOf(exportedFile.absolutePath),
                        arrayOf(mimeType),
                        null,
                    )
                }
            }
        }

        private fun writeBytes(
            bytes: ByteArray,
            output: java.io.OutputStream,
        ): Long {
            output.use { it.write(bytes) }
            return bytes.size.toLong()
        }

        private fun parentDocumentUri(treeUri: Uri): Uri {
            val docId = DocumentsContract.getTreeDocumentId(treeUri)
            return DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
        }

        private fun listChildNames(parentDocUri: Uri): Set<String> {
            val names = HashSet<String>()
            val childrenUri =
                DocumentsContract.buildChildDocumentsUriUsingTree(
                    parentDocUri,
                    DocumentsContract.getDocumentId(parentDocUri),
                )
            val projection = arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            runCatching {
                context.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                    while (cursor.moveToNext()) {
                        cursor.getString(0)?.takeIf { it.isNotBlank() }?.let { names.add(it.lowercase()) }
                    }
                }
            }
            return names
        }

        @Suppress("ThrowsCount")
        private fun copyFileToDefaultMusicFolder(
            bytes: ByteArray,
            displayName: String,
            mimeType: String = AUDIO_OGG_MIME,
        ) {
            writeToDefaultMusicFolder(bytes, displayName, mimeType)
        }

        @Suppress("ThrowsCount")
        private fun writeToDefaultMusicFolder(
            bytes: ByteArray,
            displayName: String,
            mimeType: String = AUDIO_OGG_MIME,
        ): SavedMusicFile {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val resolver = context.contentResolver
                val values =
                    ContentValues().apply {
                        put(MediaStore.Audio.Media.DISPLAY_NAME, displayName)
                        put(MediaStore.Audio.Media.MIME_TYPE, mimeType)
                        put(MediaStore.Audio.Media.RELATIVE_PATH, DEFAULT_EXPORT_RELATIVE_PATH)
                        put(MediaStore.Audio.Media.IS_MUSIC, 1)
                        put(MediaStore.Audio.Media.IS_PENDING, 1)
                    }
                val uri =
                    resolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values)
                        ?: throw IOException("Cannot create $displayName in $DEFAULT_EXPORT_FOLDER_LABEL")
                try {
                    val expectedBytes = bytes.size.toLong()
                    val out = resolver.openOutputStream(uri, "w") ?: throw IOException("Cannot open $displayName")
                    val written = writeBytes(bytes, out)
                    if (written != expectedBytes) throw IOException("Exported byte count mismatch for $displayName")
                    val done = ContentValues().apply { put(MediaStore.Audio.Media.IS_PENDING, 0) }
                    resolver.update(uri, done, null, null)
                    return SavedMusicFile(uri.toString(), written, mimeType)
                } catch (e: Exception) {
                    runCatching { resolver.delete(uri, null, null) }
                    throw e
                }
            } else {
                @Suppress("DEPRECATION")
                val musicDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC)
                val targetDir = File(musicDir, DEFAULT_EXPORT_SUBDIR)
                if (!targetDir.exists() && !targetDir.mkdirs()) {
                    throw IOException("Cannot create $DEFAULT_EXPORT_FOLDER_LABEL")
                }
                val targetFile = File(targetDir, displayName)
                if (!targetFile.createNewFile()) throw IOException("Destination already exists")
                runCatching { targetFile.writeBytes(bytes) }.onFailure { targetFile.delete() }.getOrThrow()
                MediaScannerConnection.scanFile(
                    context,
                    arrayOf(targetFile.absolutePath),
                    arrayOf(mimeType),
                    null,
                )
                return SavedMusicFile(targetFile.absolutePath, targetFile.length(), mimeType)
            }
        }

        private fun listDefaultMusicFolderNames(): Set<String> {
            val names = HashSet<String>()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val projection = arrayOf(MediaStore.Audio.Media.DISPLAY_NAME, MediaStore.Audio.Media.RELATIVE_PATH)
                runCatching {
                    context.contentResolver.query(
                        MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                        projection,
                        "${MediaStore.Audio.Media.RELATIVE_PATH} LIKE ?",
                        arrayOf("${Environment.DIRECTORY_MUSIC}/%"),
                        null,
                    )?.use { cursor ->
                        while (cursor.moveToNext()) {
                            val rel = cursor.getString(1).orEmpty().replace('\\', '/').trimEnd('/')
                            if (rel.equals(DEFAULT_EXPORT_FOLDER_LABEL, ignoreCase = true)) {
                                cursor.getString(0)?.takeIf { it.isNotBlank() }?.let { names.add(it.lowercase()) }
                            }
                        }
                    }
                }
            } else {
                @Suppress("DEPRECATION")
                val musicDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC)
                val dir = File(musicDir, DEFAULT_EXPORT_SUBDIR)
                dir.listFiles()?.forEach { file -> if (file.isFile) names.add(file.name.lowercase()) }
            }
            return names
        }

        private fun labelFor(treeUri: Uri): String =
            runCatching { DocumentsContract.getTreeDocumentId(treeUri).substringAfter(':').ifBlank { "/" } }
                .getOrDefault("selected folder")

        companion object {
            const val DEFAULT_EXPORT_SUBDIR = "CLIBeats"
            const val DEFAULT_EXPORT_FOLDER_LABEL = "Music/$DEFAULT_EXPORT_SUBDIR"
            private const val DEFAULT_EXPORT_RELATIVE_PATH = "$DEFAULT_EXPORT_FOLDER_LABEL/"
            private const val MEDIA_COL_ID = 0
            private const val MEDIA_COL_NAME = 1
            private const val MEDIA_COL_REL_PATH = 2
            private const val MEDIA_COL_SIZE = 3
            private const val MEDIA_COL_MIME = 4
            private const val AUDIO_OGG_MIME = "audio/ogg"
            private const val AUDIO_MP4_MIME = "audio/mp4"
            private const val HEAD_SNIFF_LIMIT = 27 + 255 + 8
            private const val MP4_MIN_HEADER = 8
            private const val MP4_FTYP_OFFSET = 4
            private const val MP4_FTYP_LEN = 4
            private const val MAX_COVER_BYTES = 300_000
            private const val MAX_BASE_NAME = 120
            private const val COVER_FETCH_TIMEOUT_MS = 3_000L
            private const val INLINE_LYRICS_TIMEOUT_MS = 2_000L
            private const val INLINE_COVER_TIMEOUT_MS = 2_000L
            private val INVALID_FILENAME_CHARS = Regex("[\\\\/:*?\"<>|\\p{Cntrl}]+")

            internal fun sanitizeBaseName(
                title: String,
                artist: String,
            ): String {
                val raw =
                    if (artist.isNotBlank() && !artist.equals("Unknown Artist", ignoreCase = true)) {
                        "${title.trim()} - ${artist.trim()}"
                    } else {
                        title.trim()
                    }
                val cleaned =
                    raw
                        .replace(INVALID_FILENAME_CHARS, "_")
                        .replace(Regex("\\s+"), " ")
                        .trim()
                        .trim('.', ' ')
                        .take(MAX_BASE_NAME)
                        .trimEnd('.', ' ')
                return cleaned.ifBlank { "CLIBeats_Track" }
            }

            internal fun uniqueFileName(
                baseName: String,
                existingNamesLowercase: Set<String>,
                extension: String = "opus",
            ): String {
                var candidate = baseName
                var suffix = 2
                while ("$candidate.$extension".lowercase() in existingNamesLowercase) {
                    candidate = "$baseName ($suffix)"
                    suffix++
                }
                return "$candidate.$extension"
            }

            internal fun exportMimeType(
                name: String,
                lookup: (String) -> String?,
            ): String = lookup(name.substringAfterLast('.', "").lowercase()) ?: "application/octet-stream"

            private const val NOISE_LABELS =
                "official (?:music )?video|official audio|lyric video|" +
                    "lyrics|visualizer|audio"
            private val TITLE_NOISE =
                Regex(
                    """\s*(?:\((?:$NOISE_LABELS)\)|\[(?:$NOISE_LABELS)\])\s*$""",
                    RegexOption.IGNORE_CASE,
                )
            private val TOPIC_SUFFIX = Regex("""\s+-\s+Topic$""", RegexOption.IGNORE_CASE)
            private val ARTIST_SEPARATOR =
                Regex("""\s*[,;]\s*|\s+(?:&|×|feat\.?|ft\.?|featuring)\s+""", RegexOption.IGNORE_CASE)

            internal fun cleanCredits(
                title: String,
                artist: String,
            ): Pair<String, String> {
                var cleanTitle = title.trim()
                while (TITLE_NOISE.containsMatchIn(cleanTitle)) cleanTitle = cleanTitle.replace(TITLE_NOISE, "")
                val cleanArtist =
                    artist.split(ARTIST_SEPARATOR).map { it.trim().replace(TOPIC_SUFFIX, "").trim() }
                        .filter(String::isNotEmpty).joinToString(", ")
                return cleanTitle.trim().ifEmpty { title.trim() } to cleanArtist
            }

            internal fun formatExportLyrics(lyrics: Lyrics?): Pair<String?, String?> =
                when (lyrics) {
                    is Lyrics.Synced -> {
                        val plain = lyrics.lines.joinToString("\n") { it.text }.trim().takeIf(String::isNotEmpty)
                        val lrc = plain?.let { LrcFormatter.format(lyrics) }
                        plain to lrc
                    }
                    is Lyrics.Plain -> lyrics.text.trim().takeIf(String::isNotEmpty) to null
                    null -> null to null
                }
        }
    }

internal fun ExportableDownload.toTrack(): Track =
    Track(
        id = songId,
        title = title,
        artist = artist,
        album = album,
        durationMs = durationMs,
        artworkUrl = artworkUrl,
        streamUrl = null,
        providerId = providerId,
    )
