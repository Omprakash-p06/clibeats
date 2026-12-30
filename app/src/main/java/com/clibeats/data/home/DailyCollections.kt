@file:Suppress("ForbiddenImport")

package com.clibeats.data.home

import com.clibeats.data.importer.SpotifyPlaylist
import com.clibeats.domain.model.Track
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.time.LocalDate

/**
 * Daily persisted collection cache.
 * - Track positions survive partial chart matches.
 * - Once [completed] is true for today, reopening the collection serves instantly with zero search calls.
 * - Never persists expiring playback URLs.
 */
@Serializable
internal data class DailyCollection(
    val title: String,
    val tracks: List<Track?>,
    val chart: SpotifyPlaylist? = null,
    val completed: Boolean = false,
    val schemaVersion: Int = 1,
)

internal class DailyCollections(
    private val directory: File,
    private val today: () -> LocalDate = { LocalDate.now() },
) {
    private val locks = Array(LOCK_COUNT) { Mutex() }
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun <T> access(
        key: String,
        block: suspend (Entry) -> T,
    ): T =
        locks[Math.floorMod(key.hashCode(), locks.size)].withLock {
            val day = today()
            val folder = File(directory, day.toString())
            val name = java.util.UUID.nameUUIDFromBytes(key.toByteArray()).toString()
            block(Entry(File(folder, name), json))
        }

    suspend fun page(
        key: String,
        forceRefresh: Boolean = false,
        fetch: suspend () -> Pair<String, List<Track>>?,
    ): Pair<String, List<Track>>? =
        access("page:$key") { entry ->
            if (!forceRefresh) {
                val saved = entry.read()
                if (saved != null &&
                    saved.schemaVersion == CURRENT_SCHEMA_VERSION &&
                    saved.tracks.any { it != null }
                ) {
                    return@access saved.title to saved.tracks.filterNotNull()
                }
            }
            fetch()?.also { (title, tracks) ->
                if (tracks.isNotEmpty()) {
                    entry.save(
                        DailyCollection(
                            title = title,
                            tracks = tracks,
                            completed = true,
                            schemaVersion = CURRENT_SCHEMA_VERSION,
                        ),
                    )
                }
            }
        }

    /** Deletes today's cached page for [key] so the next open fetches fresh tracks from YouTube Music. */
    suspend fun invalidatePage(key: String) {
        access("page:$key") { entry -> entry.delete() }
    }

    class Entry(
        private val file: File,
        private val json: Json = Json { ignoreUnknownKeys = true },
    ) {
        fun delete() {
            runCatching { file.delete() }
        }

        fun read(): DailyCollection? =
            runCatching {
                val text = file.readText()
                json.decodeFromString(DailyCollection.serializer(), text)
            }.getOrNull()

        fun save(value: DailyCollection) {
            runCatching {
                val folder = requireNotNull(file.parentFile)
                if (folder.mkdirs()) {
                    folder.parentFile?.listFiles()?.filter { it.name < folder.name }?.forEach { it.deleteRecursively() }
                }
                val safe = value.copy(tracks = value.tracks.map { it?.copy(streamUrl = null) })
                val temp = File.createTempFile("page", ".tmp", folder)
                try {
                    temp.writeText(json.encodeToString(DailyCollection.serializer(), safe))
                    val replace = java.nio.file.StandardCopyOption.REPLACE_EXISTING
                    java.nio.file.Files.move(temp.toPath(), file.toPath(), replace)
                } finally {
                    temp.delete()
                }
            }
        }
    }

    private companion object {
        const val LOCK_COUNT = 64
        const val CURRENT_SCHEMA_VERSION = 2
    }
}
