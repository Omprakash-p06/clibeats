@file:Suppress("ForbiddenImport")

package com.clibeats.data.download

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import com.clibeats.data.preferences.AppPreferences
import com.clibeats.data.scan.LocalMusicScanner
import com.clibeats.domain.model.Track
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/** A user-owned SAF document is the only durable copy. Room stores its URI for offline playback. */
@Singleton
class DownloadFolder
    @Inject
    constructor(
        @ApplicationContext context: Context,
        private val preferences: AppPreferences,
        private val scanner: dagger.Lazy<LocalMusicScanner>,
        private val store: DownloadStore,
    ) {
        private val resolver = context.contentResolver
        private val lock = Mutex()
        private var indexed: Uri? = null
        private val documents = mutableMapOf<String, Uri>()

        suspend fun refreshLibrary() {
            lock.withLock { indexed = null }
            runCatching { store.pruneMissing() }
            scanner.get().scan(preferences.localMusicTreeUris.first().map(Uri::parse))
        }

        suspend fun destination(): Uri? = preferences.downloadTree.first()?.let(Uri::parse)

        private fun index(tree: Uri) {
            if (tree == indexed) return
            val id = DocumentsContract.getTreeDocumentId(tree)
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, id)
            val columns = arrayOf(Document.COLUMN_DISPLAY_NAME, Document.COLUMN_DOCUMENT_ID, Document.COLUMN_SIZE)
            documents.clear()
            indexed = null
            val rows = resolver.query(children, columns, null, null, null) ?: throw IOException("Cannot read folder")
            rows.use {
                while (it.moveToNext()) {
                    if (it.isNull(2) || it.getLong(2) > 0) {
                        val document = DocumentsContract.buildDocumentUriUsingTree(tree, it.getString(1))
                        documents[it.getString(0).lowercase()] = document
                    }
                }
            }
            indexed = tree
        }

        suspend fun find(
            tree: Uri,
            track: Track,
        ): Uri? =
            lock.withLock {
                index(tree)
                val base = baseName(track).lowercase()
                val suffix = marker(track)
                val uri =
                    documents.entries.firstOrNull { it.key.substringBeforeLast('.').endsWith(suffix) }?.value
                        ?: documents["$base.opus"]
                        ?: documents["$base.m4a"]
                uri?.takeIf { store.available(it.toString()) }
            }

        private fun baseName(track: Track): String {
            val (title, artist) = DownloadExporter.cleanCredits(track.title, track.artist)
            return DownloadExporter.sanitizeBaseName(title, artist)
        }

        private fun marker(track: Track) = " [${store.hashFor(track.id).take(ID_LENGTH)}]"

        suspend fun saveBytes(
            tree: Uri,
            track: Track,
            bytes: ByteArray,
            format: DownloadFormat,
        ): Uri {
            val name = baseName(track) + marker(track) + "." + format.extension
            val parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
            val uri =
                DocumentsContract.createDocument(resolver, parent, format.mimeType, name)
                    ?: throw IOException("Cannot create audio document")
            var complete = false
            try {
                val output = resolver.openOutputStream(uri, "w") ?: throw IOException("Cannot write audio")
                output.use { out -> out.write(bytes) }
                lock.withLock { if (indexed == tree) documents[name.lowercase()] = uri }
                complete = true
                return uri
            } finally {
                if (!complete) runCatching { DocumentsContract.deleteDocument(resolver, uri) }
            }
        }

        suspend fun save(
            tree: Uri,
            track: Track,
            source: File,
            format: DownloadFormat,
        ): Uri {
            val name = baseName(track) + marker(track) + "." + format.extension
            val parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
            val uri =
                DocumentsContract.createDocument(resolver, parent, format.mimeType, name)
                    ?: throw IOException("Cannot create audio document")
            var complete = false
            try {
                val output = resolver.openOutputStream(uri, "w") ?: throw IOException("Cannot write audio")
                output.use { out -> source.inputStream().use { check(it.copyTo(out) == source.length()) } }
                lock.withLock { if (indexed == tree) documents[name.lowercase()] = uri }
                complete = true
                return uri
            } finally {
                if (!complete) runCatching { DocumentsContract.deleteDocument(resolver, uri) }
            }
        }

        private companion object {
            const val ID_LENGTH = 16
        }
    }
