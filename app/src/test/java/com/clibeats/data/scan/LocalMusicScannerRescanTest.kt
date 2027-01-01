@file:Suppress("ForbiddenImport")

package com.clibeats.data.scan

import android.content.ContentResolver
import android.content.Context
import android.database.MatrixCursor
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import app.cash.paparazzi.Paparazzi
import com.clibeats.data.local.dao.PlaylistDao
import com.clibeats.data.local.dao.SongDao
import com.clibeats.data.local.entity.SongEntity
import com.clibeats.data.lyrics.LocalLyricsRepository
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

class LocalMusicScannerRescanTest {
    @get:Rule
    val paparazzi = Paparazzi()

    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun `rescan removes every deleted song when the music folder is readable and empty`() =
        runTest {
            val (scanner, songs, tree) = scannerWithEmptyFolder(rootExists = true)
            assertThat(scanner.scan(listOf(tree), force = true)).isEqualTo(0)
            assertThat(scanner.status.value).isEqualTo(ScanStatus.Done(0))
            verify(songs).deleteByIds(songIds)
        }

    @Test
    fun `an empty listing for an unavailable folder keeps its saved songs`() =
        runTest {
            val (scanner, songs, tree) = scannerWithEmptyFolder(rootExists = false)
            assertThat(scanner.scan(listOf(tree), force = true)).isEqualTo(songIds.size)
            assertThat(scanner.status.value).isInstanceOf(ScanStatus.Failed::class.java)
            verify(songs, never()).deleteByIds(any())
        }

    @Test
    fun `rescan prunes deleted file from succeeded folder even when another folder fails`() =
        runTest {
            val context = mock<Context>()
            val resolver = mock<ContentResolver>()
            whenever(context.filesDir).thenReturn(temp.root)
            whenever(context.noBackupFilesDir).thenReturn(temp.root)
            whenever(context.contentResolver).thenReturn(resolver)

            val downloadsTree = DocumentsContract.buildTreeDocumentUri("test.storage", "primary:Download/CLIBeats")
            val downloadsChildren =
                DocumentsContract.buildChildDocumentsUriUsingTree(downloadsTree, "primary:Download/CLIBeats")
            val downloadsRoot = DocumentsContract.buildDocumentUriUsingTree(downloadsTree, "primary:Download/CLIBeats")
            val failingTree = DocumentsContract.buildTreeDocumentUri("test.storage", "primary:SDMusic")
            val failingChildren = DocumentsContract.buildChildDocumentsUriUsingTree(failingTree, "primary:SDMusic")

            val cols =
                arrayOf(
                    Document.COLUMN_DOCUMENT_ID,
                    Document.COLUMN_DISPLAY_NAME,
                    Document.COLUMN_MIME_TYPE,
                    Document.COLUMN_LAST_MODIFIED,
                    Document.COLUMN_SIZE,
                )
            val onlyRemaining =
                MatrixCursor(cols).apply {
                    addRow(arrayOf("primary:Download/CLIBeats/kept.opus", "kept.opus", "audio/ogg", 1_700_000L, 4096L))
                }
            val folderCursor =
                MatrixCursor(arrayOf(Document.COLUMN_MIME_TYPE)).apply {
                    addRow(arrayOf(Document.MIME_TYPE_DIR))
                }
            whenever(resolver.query(eq(downloadsChildren), any(), eq(null), eq(null), eq(null)))
                .thenReturn(onlyRemaining)
            whenever(resolver.query(eq(downloadsRoot), any(), eq(null), eq(null), eq(null))).thenReturn(folderCursor)
            whenever(resolver.query(eq(failingChildren), any(), eq(null), eq(null), eq(null))).thenReturn(null)

            val keptId = "local:primary:Download/CLIBeats/kept.opus"
            val deletedId = "local:primary:Download/CLIBeats/deleted.opus"
            val otherFolderId = "local:primary:SDMusic/keep_me.mp3"
            val songs = mock<SongDao>()
            val playlists = mock<PlaylistDao>()
            whenever(songs.getLocalSongs()).thenReturn(
                listOf(
                    SongEntity(keptId, "Kept", "A", "Alb", 1_000, null, null, "local", cachedAt = 1_700_000L),
                    SongEntity(deletedId, "Deleted", "A", "Alb", 1_000, null, null, "local", cachedAt = 1_700_000L),
                    SongEntity(otherFolderId, "Other", "A", "Alb", 1_000, null, null, "local", cachedAt = 1_700_000L),
                ),
            )
            whenever(playlists.getLocalFilePlaylistIds()).thenReturn(emptyList())

            val scanner = LocalMusicScanner(context, songs, playlists, LocalLyricsRepository(context))
            scanner.scan(listOf(downloadsTree, failingTree), force = false)

            // Deleted file in succeeded Downloads/CLIBeats tree MUST be removed; song in failed tree stays intact.
            verify(songs).deleteByIds(listOf(deletedId))
        }

    @Test
    fun `incremental rescan of 100 unchanged songs completes well under 1 second`() =
        runTest {
            val context = mock<Context>()
            val resolver = mock<ContentResolver>()
            whenever(context.filesDir).thenReturn(temp.root)
            whenever(context.noBackupFilesDir).thenReturn(temp.root)
            whenever(context.contentResolver).thenReturn(resolver)

            val tree = DocumentsContract.buildTreeDocumentUri("test.storage", "primary:Download/CLIBeats")
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, "primary:Download/CLIBeats")
            val cols =
                arrayOf(
                    Document.COLUMN_DOCUMENT_ID,
                    Document.COLUMN_DISPLAY_NAME,
                    Document.COLUMN_MIME_TYPE,
                    Document.COLUMN_LAST_MODIFIED,
                    Document.COLUMN_SIZE,
                )
            val cursor = MatrixCursor(cols)
            val existing =
                (1..100).map { i ->
                    val docId = "primary:Download/CLIBeats/song_$i.opus"
                    val uri = DocumentsContract.buildDocumentUriUsingTree(tree, docId)
                    cursor.addRow(arrayOf(docId, "song_$i.opus", "audio/ogg", 1_700_000_000L, 500_000L))
                    SongEntity(
                        id = "local:$docId",
                        title = "Song $i",
                        artist = "Artist",
                        album = "Album",
                        durationMs = 180_000L,
                        artworkUrl = null,
                        streamUrl = uri.toString(),
                        providerId = "local",
                        cachedAt = 1_700_000_000L,
                    )
                }
            whenever(resolver.query(eq(children), any(), eq(null), eq(null), eq(null))).thenReturn(cursor)
            val songs = mock<SongDao>()
            val playlists = mock<PlaylistDao>()
            whenever(songs.getLocalSongs()).thenReturn(existing)
            whenever(playlists.getLocalFilePlaylistIds()).thenReturn(emptyList())

            val scanner = LocalMusicScanner(context, songs, playlists, LocalLyricsRepository(context))
            val startMs = System.currentTimeMillis()
            val count = scanner.scan(listOf(tree), force = false)
            val elapsedMs = System.currentTimeMillis() - startMs

            assertThat(count).isEqualTo(100)
            assertThat(elapsedMs).isLessThan(1_000L)
        }

    private suspend fun scannerWithEmptyFolder(rootExists: Boolean): Triple<LocalMusicScanner, SongDao, Uri> {
        val context = mock<Context>()
        val resolver = mock<ContentResolver>()
        whenever(context.filesDir).thenReturn(temp.root)
        whenever(context.noBackupFilesDir).thenReturn(temp.root)
        whenever(context.contentResolver).thenReturn(resolver)
        val tree = DocumentsContract.buildTreeDocumentUri("test.storage", "Music")
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, "Music")
        val root = DocumentsContract.buildDocumentUriUsingTree(tree, "Music")
        val columns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE)
        val empty = MatrixCursor(columns)
        val folder =
            MatrixCursor(arrayOf(Document.COLUMN_MIME_TYPE)).apply {
                if (rootExists) addRow(arrayOf(Document.MIME_TYPE_DIR))
            }
        whenever(resolver.query(eq(children), any(), eq(null), eq(null), eq(null))).thenReturn(empty)
        whenever(resolver.query(eq(root), any(), eq(null), eq(null), eq(null))).thenReturn(folder)

        val songs = mock<SongDao>()
        val playlists = mock<PlaylistDao>()
        whenever(songs.getLocalSongs()).thenReturn(
            songIds.map { SongEntity(it, "Song", "Artist", "Album", 1_000, null, null, "local") },
        )
        whenever(playlists.getLocalFilePlaylistIds()).thenReturn(emptyList())
        return Triple(LocalMusicScanner(context, songs, playlists, LocalLyricsRepository(context)), songs, tree)
    }

    private companion object {
        val songIds = (1..28).map { "local:Music/song$it.opus" }
    }
}
