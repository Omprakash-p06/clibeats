@file:Suppress(
    "ForbiddenImport",
    "ReturnCount",
    "LoopWithTooManyJumpStatements",
    "MagicNumber",
    "TooManyFunctions",
)

package com.clibeats.data.provider.mapper

import com.clibeats.data.provider.dto.BrowseResponse
import com.clibeats.data.provider.dto.PlayerResponse
import com.clibeats.data.provider.dto.SearchResponse
import com.clibeats.data.provider.dto.VideoDetails
import com.clibeats.domain.model.CollectionKind
import com.clibeats.domain.model.HomeItem
import com.clibeats.domain.model.Track
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

private const val PROVIDER_ID = "youtube_music"
private const val SECONDS_PER_MINUTE = 60L
private const val SECONDS_PER_HOUR = 3600L
private const val MS_PER_SECOND = 1000L

/**
 * Parse InnerTube search response into a list of Track domain objects.
 * Extracts YouTube Music's "Top result" (`musicCardShelfRenderer`) first, then playable track rows
 * from `musicShelfRenderer` ("Songs" before "Videos", skipping non-playable Artist/Album/Playlist shelves).
 * Navigation through the JSON tree is fully null-safe; tracks missing a videoId are skipped.
 */
fun SearchResponse.toTrackList(): List<Track> {
    val contents = this.contents ?: return emptyList()
    val shelves =
        contents
            .nav("tabbedSearchResultsRenderer", "tabs")
            ?.safeArray()
            ?.getOrNull(0)
            ?.nav("tabRenderer", "content", "sectionListRenderer", "contents")
            ?.safeArray() ?: return emptyList()

    val topResultTracks = mutableListOf<Track>()
    val songShelfTracks = mutableListOf<Track>()
    val otherShelfTracks = mutableListOf<Track>()

    for (shelf in shelves) {
        shelf.collectShelfTracks(topResultTracks, songShelfTracks, otherShelfTracks)
    }
    return (topResultTracks + songShelfTracks + otherShelfTracks).distinctBy { it.id }
}

private fun JsonElement.collectShelfTracks(
    topResultTracks: MutableList<Track>,
    songShelfTracks: MutableList<Track>,
    otherShelfTracks: MutableList<Track>,
) {
    nav("musicCardShelfRenderer")?.let { topResultTracks += it.parseCardShelfTracks() }
    nav("musicShelfRenderer")?.let { musicShelf ->
        val target = if (musicShelf.isSongsShelf()) songShelfTracks else otherShelfTracks
        target += musicShelf.parseMusicShelfTracks()
    }
    nav("musicResponsiveListItemRenderer")?.parseTrack()?.let { otherShelfTracks += it }
    // Unfiltered YouTube Music search wraps individual rows and shelves inside itemSectionRenderer.
    nav("itemSectionRenderer", "contents")?.safeArray().orEmpty().forEach { inner ->
        inner.collectShelfTracks(topResultTracks, songShelfTracks, otherShelfTracks)
    }
}

private fun JsonElement.parseCardShelfTracks(): List<Track> {
    val tracks = mutableListOf<Track>()
    parseTopResultCard()?.let { tracks += it }
    nav("contents")?.safeArray().orEmpty().mapNotNullTo(tracks) {
        it.nav("musicResponsiveListItemRenderer")?.parseTrack()
    }
    return tracks
}

private fun JsonElement.isSongsShelf(): Boolean {
    val title =
        nav("title", "runs")?.safeArray().orEmpty()
            .mapNotNull { it.nav("text")?.safeString() }
            .joinToString("")
            .trim()
    return title.isEmpty() || title.equals("Songs", ignoreCase = true)
}

private fun JsonElement.parseMusicShelfTracks(): List<Track> =
    nav("contents")?.safeArray().orEmpty().mapNotNull {
        it.nav("musicResponsiveListItemRenderer")?.parseTrack()
    }

private fun JsonElement.parseTopResultCard(): Track? {
    val titleRuns = nav("title", "runs")?.safeArray().orEmpty()
    val title = titleRuns.mapNotNull { it.nav("text")?.safeString() }.joinToString("").trim()
    if (title.isBlank()) return null
    val videoId =
        nav("onTap", "watchEndpoint", "videoId")?.safeString()
            ?: titleRuns.firstOrNull()?.nav("navigationEndpoint", "watchEndpoint", "videoId")?.safeString()
            ?: return null
    val subtitleRuns = nav("subtitle", "runs")?.safeArray().orEmpty().mapNotNull { it.nav("text")?.safeString() }
    val subtitle = parseSubtitle(subtitleRuns)
    val artworkUrl =
        nav("thumbnail", "musicThumbnailRenderer", "thumbnail", "thumbnails")
            ?.safeArray()
            ?.mapNotNull { it.nav("url")?.safeString() }
            ?.lastOrNull()
    val videoType =
        nav("onTap", "watchEndpoint", "watchEndpointMusicSupportedConfigs", "watchEndpointMusicConfig")
            ?.nav("musicVideoType")?.safeString()
            ?: findAll(this, "musicVideoType").firstOrNull()?.safeString()
    return Track(
        id = videoId,
        title = title,
        artist = subtitle.artist,
        album = subtitle.album,
        durationMs = parseDurationMs(subtitle.duration),
        artworkUrl = artworkUrl,
        streamUrl = null,
        providerId = PROVIDER_ID,
        isVideo = videoType?.let(::isVideoType) == true,
    )
}

/** An album, single or EP from an albums search. Its page lists every track with its video id. */
data class AlbumHit(
    val browseId: String,
    val title: String,
    val artist: String,
    /** The album cover; album pages don't repeat it on each track row, so tracks take it from here. */
    val artworkUrl: String? = null,
)

/** Albums from an albums-filtered search, in result order. */
fun SearchResponse.toAlbumHits(): List<AlbumHit> {
    val root = contents ?: return emptyList()
    return findAll(root, "musicResponsiveListItemRenderer").mapNotNull { item ->
        val browseId =
            item.nav("navigationEndpoint", "browseEndpoint", "browseId")?.safeString()
                ?.takeIf { it.startsWith("MPRE") } ?: return@mapNotNull null
        val columns = item.nav("flexColumns")?.safeArray() ?: return@mapNotNull null

        fun column(i: Int) =
            columns.getOrNull(i)?.nav("musicResponsiveListItemFlexColumnRenderer", "text", "runs")?.safeArray()
                ?.mapNotNull { it.nav("text")?.safeString() }.orEmpty()
        val title = column(0).joinToString("").ifBlank { return@mapNotNull null }
        val artwork =
            item.nav("thumbnail", "musicThumbnailRenderer", "thumbnail", "thumbnails")
                ?.safeArray()
                ?.mapNotNull { it.nav("url")?.safeString() }
                ?.lastOrNull()
        AlbumHit(browseId, title, parseSubtitle(column(1)).artist, artwork)
    }
}

/** Artists from an artists-filtered search, in result order: their channel id (`UC...`) and name. */
fun SearchResponse.toArtistHits(): List<Pair<String, String>> {
    val root = contents ?: return emptyList()
    return findAll(root, "musicResponsiveListItemRenderer").mapNotNull { item ->
        val browseId =
            item.nav("navigationEndpoint", "browseEndpoint", "browseId")?.safeString()
                ?.takeIf { it.startsWith("UC") } ?: return@mapNotNull null
        val name =
            item.nav("flexColumns")?.safeArray()?.firstOrNull()
                ?.nav("musicResponsiveListItemFlexColumnRenderer", "text", "runs")?.safeArray()
                ?.mapNotNull { it.nav("text")?.safeString() }?.joinToString("").orEmpty()
        if (name.isBlank()) null else browseId to name
    }
}

/**
 * An artist page's full song list (the "Songs" / "Top songs" shelf's title link, a `VL...` playlist), or null when
 * the page has none. The shelf itself only shows five songs.
 */
fun BrowseResponse.artistSongsPlaylistId(): String? {
    val root = contents ?: return null
    return findAll(root, "musicShelfRenderer").firstNotNullOfOrNull { shelf ->
        shelf.nav("title", "runs")?.safeArray()?.firstOrNull()
            ?.nav("navigationEndpoint", "browseEndpoint", "browseId")?.safeString()
            ?.takeIf { it.startsWith("VL") }
            ?: shelf.nav("bottomEndpoint", "browseEndpoint", "browseId")?.safeString()?.takeIf { it.startsWith("VL") }
    }
}

/**
 * Playlists from a playlists-filtered search, in result order: their page id (`VL...`), name,
 * "Creator • 10M views" and cover.
 */
fun SearchResponse.toPlaylistHits(): List<HomeItem.Collection> {
    val root = contents ?: return emptyList()
    return findAll(root, "musicResponsiveListItemRenderer").mapNotNull { item ->
        val browseId =
            item.nav("navigationEndpoint", "browseEndpoint", "browseId")?.safeString()
                ?.takeIf { it.startsWith("VL") } ?: return@mapNotNull null
        val columns = item.nav("flexColumns")?.safeArray() ?: return@mapNotNull null

        fun column(i: Int) =
            columns.getOrNull(i)?.nav("musicResponsiveListItemFlexColumnRenderer", "text", "runs")?.safeArray()
                ?.mapNotNull { it.nav("text")?.safeString() }.orEmpty()
        val title = column(0).joinToString("").trim().ifBlank { return@mapNotNull null }
        val artwork =
            item.nav("thumbnail", "musicThumbnailRenderer", "thumbnail", "thumbnails")
                ?.safeArray()
                ?.mapNotNull { it.nav("url")?.safeString() }
                ?.lastOrNull()
        HomeItem.Collection(
            browseId = browseId,
            title = title,
            subtitle = column(1).joinToString("").trim(),
            artworkUrl = artwork,
            kind = CollectionKind.PLAYLIST,
        )
    }.distinctBy { it.browseId }
}

/**
 * The chart playlist to show as "trending" from a Charts page: the daily top music videos for the country
 * (real songs), else the top 100, else the trending list, else the first chart playlist. Returns its
 * browse id (`VL...`).
 */
fun BrowseResponse.chartPlaylistBrowseId(): String? {
    val playlists =
        findAll(contents ?: return null, "musicTwoRowItemRenderer").mapNotNull { item ->
            val title = item.nav("title", "runs")?.safeArray()?.getOrNull(0)?.nav("text")?.safeString()
            val id = item.nav("navigationEndpoint", "browseEndpoint", "browseId")?.safeString()
            if (title != null && id != null && id.startsWith("VL")) title to id else null
        }
    val preferences = listOf("daily top music videos", "top 100 music videos", "top songs", "trending")
    return preferences.firstNotNullOfOrNull { wanted ->
        playlists.firstOrNull { (title, _) -> title.lowercase().startsWith(wanted) }?.second
    } ?: playlists.firstOrNull()?.second
}

/** The name of a playlist or album page ("Top 100 Songs Global"); null when the page has no header. */
fun BrowseResponse.pageTitle(): String? {
    val root = contents ?: return null
    return (findAll(root, "musicResponsiveHeaderRenderer") + findAll(root, "musicDetailHeaderRenderer"))
        .firstNotNullOfOrNull { it.nav("title", "runs")?.safeArray()?.firstOrNull()?.nav("text")?.safeString() }
}

/** An album page's artist ("strapline" under the title); null on other pages. */
fun BrowseResponse.pageArtist(): String? {
    val root = contents ?: return null
    return findAll(root, "straplineTextOne")
        .firstNotNullOfOrNull { it.nav("runs")?.safeArray()?.firstOrNull()?.nav("text")?.safeString() }
}

/** The page header's cover, largest size. */
fun BrowseResponse.pageCover(): String? {
    val root = contents ?: return null
    val header =
        (findAll(root, "musicResponsiveHeaderRenderer") + findAll(root, "musicDetailHeaderRenderer")).firstOrNull()
            ?: return null
    return findAll(header, "thumbnails").firstOrNull()?.safeArray()?.mapNotNull { it.nav("url")?.safeString() }
        ?.lastOrNull()
}

/** The song behind a video id, from the player's details (a shared link has nothing else). */
fun VideoDetails.toTrack(): Track? {
    val id = videoId ?: return null
    return Track(
        id = id,
        title = title ?: return null,
        artist = author.orEmpty().removeSuffix(" - Topic"),
        album = "",
        durationMs = (lengthSeconds?.toLongOrNull() ?: 0L) * MS_PER_SECOND,
        artworkUrl =
            thumbnail?.nav("thumbnails")?.safeArray()?.mapNotNull { it.nav("url")?.safeString() }?.lastOrNull(),
        streamUrl = null,
        providerId = PROVIDER_ID,
    )
}

/**
 * Songs of a playlist or album page, in order; items without a video id are skipped.
 * When a `musicPlaylistShelfRenderer` is present, extracts ONLY direct items of that playlist shelf
 * so trailing "Suggestions" / "Related" shelves on personal playlists are never mixed into the track list.
 */
fun BrowseResponse.playlistTracks(): List<Track> = playlistEntries().map { it.second }.distinctBy { it.id }

/**
 * Playlist/album entries paired with their unique row key (`playlistSetVideoId` when present, otherwise
 * `videoId`), so legitimate duplicate songs inside a personal YouTube Music playlist are preserved while
 * overlapping page entries remain deduplicated.
 */
fun BrowseResponse.playlistEntries(): List<Pair<String, Track>> {
    val root = contents ?: return emptyList()
    val playlistShelf = findAll(root, "musicPlaylistShelfRenderer").firstOrNull()
    return if (playlistShelf != null) {
        playlistShelf.directShelfEntries("contents")
    } else {
        root.playlistEntries()
    }
}

/**
 * Continuation token scoped strictly to the playlist shelf on page 1, or to playlist/grid continuation
 * actions on subsequent pages. Never falls back to page-level `sectionListRenderer` continuations, which
 * YouTube Music uses to lazy-load trailing "Suggestions" shelves on personal playlists.
 */
fun BrowseResponse.playlistContinuation(): String? {
    val root = contents
    if (root != null) {
        val playlistShelf = findAll(root, "musicPlaylistShelfRenderer").firstOrNull()
        if (playlistShelf != null) return playlistShelf.directShelfContinuation("contents")
        val grid = findAll(root, "gridRenderer").firstOrNull()
        if (grid != null) return grid.feedContinuation()
        return findAll(root, "musicShelfRenderer").firstOrNull()?.feedContinuation()
    }
    return onResponseReceivedActions
        ?.let { findAll(it, "appendContinuationItemsAction") }
        ?.firstNotNullOfOrNull { it.directShelfContinuation("continuationItems") }
        ?: continuationContents?.nav("musicPlaylistShelfContinuation")?.directShelfContinuation("contents")
        ?: continuationContents?.nav("gridContinuation")?.feedContinuation()
}

/**
 * Songs returned by a playlist continuation response. Scoped to direct items of
 * `appendContinuationItemsAction` and `musicPlaylistShelfContinuation` so lazy-loaded "Suggestions"
 * shelves are never mixed into the playlist.
 */
fun BrowseResponse.continuationTracks(): List<Track> = continuationEntries().map { it.second }.distinctBy { it.id }

/** Continuation rows paired with their unique row key (`playlistSetVideoId` or `videoId`). */
fun BrowseResponse.continuationEntries(): List<Pair<String, Track>> {
    val fromActions =
        onResponseReceivedActions
            ?.let { findAll(it, "appendContinuationItemsAction") }
            .orEmpty()
            .flatMap { it.directShelfEntries("continuationItems") }
    val fromPlaylistCont =
        continuationContents?.nav("musicPlaylistShelfContinuation")?.directShelfEntries("contents").orEmpty()
    return (fromActions + fromPlaylistCont).distinctBy { it.first }
}

/** Songs from any playlist page or continuation [JsonElement], in order. */
fun JsonElement.playlistTracks(): List<Track> = playlistEntries().map { it.second }.distinctBy { it.id }

private fun JsonElement.playlistEntries(): List<Pair<String, Track>> =
    findAll(this, "musicResponsiveListItemRenderer")
        .mapNotNull { it.parseTrackEntry() }
        .distinctBy { it.first }

private fun JsonElement.directShelfEntries(itemsKey: String): List<Pair<String, Track>> {
    val items = nav(itemsKey)?.safeArray() ?: return playlistEntries()
    return items
        .mapNotNull { item -> item.nav("musicResponsiveListItemRenderer")?.parseTrackEntry() }
        .distinctBy { it.first }
}

private fun JsonElement.directShelfContinuation(itemsKey: String): String? {
    nav("continuations")?.feedContinuation()?.let { return it }
    val items = nav(itemsKey)?.safeArray() ?: return feedContinuation()
    return items.firstNotNullOfOrNull { item ->
        item.nav("continuationItemRenderer")?.let { renderer ->
            renderer.nav("continuationEndpoint", "continuationCommand", "token")?.safeString()
                ?: findAll(renderer, "continuationCommand").firstNotNullOfOrNull { it.nav("token")?.safeString() }
        }
    }
}

private fun JsonElement.parseTrackEntry(): Pair<String, Track>? {
    val track = parseTrack() ?: return null
    val setVideoId = this.nav("playlistItemData", "playlistSetVideoId")?.safeString()?.takeIf { it.isNotBlank() }
    val key = setVideoId?.let { "set:$it" } ?: "vid:${track.id}"
    return key to track
}

/** Token for the next page of a radio (`nextRadioContinuationData`), or null on the last page. */
fun JsonElement.radioContinuation(): String? =
    findAll(this, "nextRadioContinuationData").firstNotNullOfOrNull { it.nav("continuation")?.safeString() }
        ?: findAll(this, "nextContinuationData").firstNotNullOfOrNull { it.nav("continuation")?.safeString() }

/**
 * Parse InnerTube next (radio) response into a list of Track domain objects.
 * Looks for playlistPanelVideoRenderer items.
 */
fun JsonElement.toRadioTrackList(): List<Track> {
    return findAll(this, "playlistPanelVideoRenderer").mapNotNull { item ->
        val videoId = item.nav("videoId")?.safeString() ?: return@mapNotNull null
        val title =
            item.nav("title", "runs")?.safeArray()?.firstOrNull()?.nav("text")?.safeString()
                ?: item.nav("title", "simpleText")?.safeString()
                ?: return@mapNotNull null
        val bylineRuns =
            item.nav("longBylineText", "runs")?.safeArray()
                ?: item.nav("shortBylineText", "runs")?.safeArray()
                ?: emptyList()
        val subtitle = parseSubtitle(bylineRuns.mapNotNull { it.nav("text")?.safeString() })
        val artist = subtitle.artist.ifBlank { "Unknown Artist" }
        val durationText =
            item.nav("lengthText", "runs")?.safeArray()?.firstOrNull()?.nav("text")?.safeString()
                ?: item.nav("lengthText", "simpleText")?.safeString()
                ?: ""
        val thumbnails = item.nav("thumbnail", "thumbnails")?.safeArray()
        val artworkUrl = thumbnails?.lastOrNull()?.nav("url")?.safeString()

        Track(
            id = "$PROVIDER_ID:$videoId",
            title = title,
            artist = artist,
            album = subtitle.album,
            durationMs = parseDurationMs(durationText),
            artworkUrl = artworkUrl,
            streamUrl = null,
            providerId = PROVIDER_ID,
        )
    }.distinctBy { it.id }
}

/** Every value stored under [key] anywhere in the tree, in document order. */
internal fun findAll(
    root: JsonElement,
    key: String,
): List<JsonElement> {
    val found = mutableListOf<JsonElement>()

    fun walk(element: JsonElement) {
        when (element) {
            is JsonObject ->
                element.forEach { (k, v) ->
                    if (k == key) found += v else walk(v)
                }
            is kotlinx.serialization.json.JsonArray -> element.forEach(::walk)
            else -> Unit
        }
    }
    walk(root)
    return found
}

internal fun JsonElement.parseTrack(): Track? {
    val flexCols = this.nav("flexColumns")?.safeArray() ?: return null

    // Column 0: title + videoId
    val col0Text =
        flexCols.getOrNull(0)
            ?.nav("musicResponsiveListItemFlexColumnRenderer", "text") ?: return null
    val col0Runs = col0Text.nav("runs")?.safeArray().orEmpty()
    val title =
        col0Runs.mapNotNull { it.nav("text")?.safeString() }.joinToString("").trim()
            .ifBlank { col0Text.nav("simpleText")?.safeString()?.trim().orEmpty() }
    if (title.isBlank()) return null
    val videoId =
        this.nav("playlistItemData", "videoId")?.safeString()
            ?: this.nav("navigationEndpoint", "watchEndpoint", "videoId")?.safeString()
            ?: col0Runs.firstNotNullOfOrNull { it.nav("navigationEndpoint", "watchEndpoint", "videoId")?.safeString() }
            ?: this.nav(
                "overlay",
                "musicItemThumbnailOverlayRenderer",
                "content",
                "musicPlayButtonRenderer",
                "playNavigationEndpoint",
                "watchEndpoint",
                "videoId",
            )?.safeString()
            ?: findAll(this, "watchEndpoint").firstNotNullOfOrNull { it.nav("videoId")?.safeString() }
            ?: return null

    // Column 1: artist • album • duration (runs array)
    val col1Runs =
        flexCols.getOrNull(1)
            ?.nav("musicResponsiveListItemFlexColumnRenderer", "text", "runs")
            ?.safeArray() ?: emptyList()

    val subtitle = parseSubtitle(col1Runs.mapNotNull { it.nav("text")?.safeString() })
    val artist = subtitle.artist
    val album = subtitle.album
    val durationStr = subtitle.duration
    // Playlists (charts) put the duration in a fixed column instead of the artist line.
    val fixedDuration =
        this.nav("fixedColumns")?.safeArray()?.getOrNull(0)
            ?.nav("musicResponsiveListItemFixedColumnRenderer", "text", "runs")
            ?.safeArray()?.getOrNull(0)?.nav("text")?.safeString()
    val durationMs = parseDurationMs(durationStr).takeIf { it > 0 } ?: parseDurationMs(fixedDuration ?: "")

    // Thumbnail — pick highest resolution
    val artworkUrl =
        this.nav("thumbnail", "musicThumbnailRenderer", "thumbnail", "thumbnails")
            ?.safeArray()
            ?.mapNotNull { it.nav("url")?.safeString() }
            ?.lastOrNull()

    return Track(
        id = videoId,
        title = title,
        artist = artist,
        album = album,
        durationMs = durationMs,
        artworkUrl = artworkUrl,
        // streamUrl populated separately via /player
        streamUrl = null,
        providerId = PROVIDER_ID,
        isVideo = findAll(this, "musicVideoType").any { it.safeString()?.let(::isVideoType) == true },
    )
}

/** A music video or user upload, as opposed to the official audio track ("ATV"). */
internal fun isVideoType(musicVideoType: String) = musicVideoType != "MUSIC_VIDEO_TYPE_ATV"

/** The artist · album · duration line of a result, split into its parts. */
internal data class Subtitle(
    val artist: String,
    val album: String,
    val duration: String,
)

/**
 * Splits a result's second line, which YouTube Music sends as text runs joined by " • ":
 * `[artist(s)] • [album] • [duration]` for songs, `[artist] • [views] • [duration]` for videos, with a
 * leading type label ("Song", "Video") in unfiltered searches. Several artists arrive as separate runs
 * ("A", " & ", "B") inside the first part and are kept together, not mistaken for the album.
 */
internal fun parseSubtitle(runs: List<String>): Subtitle {
    val parts = mutableListOf(StringBuilder())
    runs.forEach { text -> if (text.trim() == "•") parts += StringBuilder() else parts.last().append(text) }
    var fields = parts.map { it.toString().trim() }.filter { it.isNotEmpty() }
    if (fields.size > 1 && fields.first() in RESULT_TYPE_LABELS) fields = fields.drop(1)
    val duration = fields.lastOrNull()?.takeIf { parseDurationMs(it) > 0 }.orEmpty()
    val middle = if (duration.isNotEmpty()) fields.drop(1).dropLast(1) else fields.drop(1)
    val album = middle.firstOrNull { !it.endsWith(" views") && !it.endsWith(" plays") }.orEmpty()
    return Subtitle(artist = fields.firstOrNull().orEmpty(), album = album, duration = duration)
}

private val RESULT_TYPE_LABELS = setOf("Song", "Video", "Single", "EP", "Album", "Episode", "Podcast")

/**
 * Parse duration string "4:19" → 259_000L ms. Returns 0 on parse failure.
 */
internal fun parseDurationMs(duration: String): Long {
    val parts = duration.trim().split(":").mapNotNull { it.toLongOrNull() }
    return when (parts.size) {
        2 -> (parts[0] * SECONDS_PER_MINUTE + parts[1]) * MS_PER_SECOND
        3 -> (parts[0] * SECONDS_PER_HOUR + parts[1] * SECONDS_PER_MINUTE + parts[2]) * MS_PER_SECOND
        else -> 0L
    }
}

/**
 * Extract the best audio stream URL from an InnerTube player response.
 * Looks for audio/mp4 or audio/webm formats.
 */
fun PlayerResponse.extractStreamUrl(): String? {
    val streamingData = this.streamingData ?: return null
    val formats =
        streamingData.nav("adaptiveFormats")?.safeArray()
            ?: streamingData.nav("formats")?.safeArray()
            ?: return null

    val audioFormats =
        formats.filter { item ->
            val mimeType = item.nav("mimeType")?.safeString() ?: ""
            mimeType.startsWith("audio/")
        }

    // Prefer mp4 audio, fall back to any audio format
    return audioFormats.firstOrNull { item ->
        item.nav("mimeType")?.safeString()?.contains("mp4") == true
    }?.nav("url")?.safeString()
        ?: audioFormats.firstOrNull()?.nav("url")?.safeString()
}

// ── Navigation helpers ─────────────────────────────────────────────────────

internal fun JsonElement.nav(vararg keys: String): JsonElement? {
    var current: JsonElement = this
    for (key in keys) {
        current =
            when (current) {
                is JsonObject -> current.jsonObject[key] ?: return null
                else -> return null
            }
    }
    return current
}

internal fun JsonElement.safeArray(): List<JsonElement>? = runCatching { this.jsonArray }.getOrNull()

internal fun JsonElement.safeString(): String? = runCatching { this.jsonPrimitive.contentOrNull }.getOrNull()
