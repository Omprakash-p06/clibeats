@file:Suppress("ForbiddenImport", "ReturnCount") // data layer: the import rule is meant for presentation

package com.clibeats.data.link

import com.clibeats.data.importer.SpotifyPlaylist
import com.clibeats.data.importer.SpotifySong
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.longOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Spotify's public embed page for a track, album or playlist (no login): the names, artists and lengths of
 * its songs, which are then found on YouTube Music like an imported playlist.
 *
 * The embed page includes up to 100 tracks; for larger playlists, [fetchRemainingTracks] pages through the
 * rest using the anonymous session token embedded in the same page (matching BitChord's approach).
 */
object SpotifyEmbed {
    private val NEXT_DATA =
        Regex(
            """<script id="__NEXT_DATA__" type="application/json">(.*?)</script>""",
            RegexOption.DOT_MATCHES_ALL,
        )
    private val json = Json { ignoreUnknownKeys = true }
    const val EMBED_TRACK_LIMIT = 100
    private const val PAGE_SIZE = 100
    private const val PATHFINDER_URL = "https://api-partner.spotify.com/pathfinder/v1/query"
    private const val FETCH_PLAYLIST_HASH = "19ff1327c29e99c208c86d7a9d8f1929cfdf3d3202a0ff4253c821f1901aa94d"
    private const val WEB_USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/141.0.0.0 Safari/537.36"

    fun url(
        kind: String,
        id: String,
    ): String = "https://open.spotify.com/embed/$kind/$id"

    /** Extracts the anonymous WebPlayer access token carried in an embed page, if present. */
    fun extractAccessToken(html: String): String? {
        val data = NEXT_DATA.find(html)?.groupValues?.get(1) ?: return null
        val root = runCatching { json.parseToJsonElement(data) }.getOrNull() ?: return null
        return (root.at("props", "pageProps", "state", "settings", "session") as? JsonObject)
            ?.text("accessToken")
            ?.takeIf { it.isNotBlank() }
    }

    /** The page's songs, named after the track, album or playlist; null when the page isn't readable. */
    fun parse(html: String): SpotifyPlaylist? {
        val data = NEXT_DATA.find(html)?.groupValues?.get(1) ?: return null
        val entity =
            runCatching { json.parseToJsonElement(data) }.getOrNull()
                ?.at("props", "pageProps", "state", "data", "entity") as? JsonObject ?: return null
        val name = entity.text("name") ?: entity.text("title") ?: return null
        val songs =
            when (entity.text("type")) {
                "track" -> {
                    val artists =
                        entity["artists"]?.list()?.mapNotNull { (it as? JsonObject)?.text("name") }.orEmpty()
                    listOf(SpotifySong(name, artists, "", entity.number("duration")))
                }
                else -> {
                    // An album's songs are on that album, which helps find the right version.
                    val album = if (entity.text("type") == "album") name else ""
                    entity["trackList"]?.list().orEmpty().mapNotNull { item ->
                        val row = item as? JsonObject ?: return@mapNotNull null
                        val title = row.text("title") ?: return@mapNotNull null
                        // "Singer, Other Singer"
                        val artists = row.text("subtitle").orEmpty().split(',').map { it.trim(' ', '\u00A0') }
                        SpotifySong(title, artists.filter { it.isNotEmpty() }, album, row.number("duration"))
                    }
                }
            }
        val cover =
            entity.at("coverArt")?.let { (it as? JsonObject)?.get("sources") }?.list()
                ?.mapNotNull { (it as? JsonObject)?.text("url") }?.lastOrNull()
        return if (songs.isEmpty()) null else SpotifyPlaylist(name, songs, cover)
    }

    /** Pages through playlist tracks past the embed page's 100-track cap using Spotify's Pathfinder API. */
    fun fetchRemainingTracks(
        http: OkHttpClient,
        playlistId: String,
        token: String,
        startOffset: Int,
    ): List<SpotifySong> {
        val out = mutableListOf<SpotifySong>()
        var offset = startOffset
        var hasMore = true
        while (hasMore) {
            val variables =
                "{\"uri\":\"spotify:playlist:$playlistId\"," +
                    "\"offset\":$offset,\"limit\":$PAGE_SIZE,\"enableWatchFeedEntrypoint\":false}"
            val extensions =
                """{"persistedQuery":{"version":1,"sha256Hash":"$FETCH_PLAYLIST_HASH"}}"""
            val url =
                PATHFINDER_URL.toHttpUrl().newBuilder()
                    .addQueryParameter("operationName", "fetchPlaylist")
                    .addQueryParameter("variables", variables)
                    .addQueryParameter("extensions", extensions)
                    .build()
            val request =
                Request.Builder()
                    .url(url)
                    .header("User-Agent", WEB_USER_AGENT)
                    .header("Authorization", "Bearer $token")
                    .header("App-platform", "WebPlayer")
                    .header("Accept", "application/json")
                    .build()
            val body =
                http.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) null else response.body?.string().orEmpty()
                }
            val parsedPage = body?.let(::parsePathfinderPage)
            if (parsedPage == null || parsedPage.rawCount == 0) {
                hasMore = false
            } else {
                out += parsedPage.songs
                offset += parsedPage.rawCount
                hasMore = offset < parsedPage.totalCount
            }
        }
        return out
    }

    internal data class PathfinderPage(
        val songs: List<SpotifySong>,
        val rawCount: Int,
        val totalCount: Int,
    )

    internal fun parsePathfinderPage(body: String): PathfinderPage? {
        val root = runCatching { json.parseToJsonElement(body) }.getOrNull() ?: return null
        val content = root.at("data", "playlistV2", "content") as? JsonObject ?: return null
        val items = content["items"]?.list() ?: return null
        val total = content.number("totalCount").toInt()
        val songs =
            items.mapNotNull { entry ->
                val data = entry.at("itemV2", "data") as? JsonObject ?: return@mapNotNull null
                val title = data.text("name")?.trim().orEmpty()
                if (title.isEmpty()) return@mapNotNull null
                val artists =
                    (data.at("artists", "items"))?.list().orEmpty()
                        .mapNotNull { (it.at("profile") as? JsonObject)?.text("name")?.trim() }
                        .filter { it.isNotEmpty() }
                val album = (data.at("albumOfTrack") as? JsonObject)?.text("name").orEmpty()
                val durationMs = (data.at("trackDuration") as? JsonObject)?.number("totalMilliseconds") ?: 0L
                SpotifySong(title = title, artists = artists, album = album, durationMs = durationMs)
            }
        return PathfinderPage(songs = songs, rawCount = items.size, totalCount = total)
    }

    private fun JsonElement.at(vararg keys: String): JsonElement? =
        keys.fold(this as JsonElement?) { node, key -> (node as? JsonObject)?.get(key) }

    private fun JsonObject.text(key: String): String? = primitive(key)?.contentOrNull

    private fun JsonObject.number(key: String): Long = primitive(key)?.longOrNull ?: 0L

    private fun JsonObject.primitive(key: String): JsonPrimitive? = get(key) as? JsonPrimitive

    private fun JsonElement.list(): List<JsonElement>? = runCatching { jsonArray }.getOrNull()
}
