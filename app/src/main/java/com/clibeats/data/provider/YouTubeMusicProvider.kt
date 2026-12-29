@file:Suppress(
    "ForbiddenImport",
    "ReturnCount",
    "LoopWithTooManyJumpStatements",
    "LongMethod",
    "MaxLineLength",
    "CyclomaticComplexMethod",
    "TooManyFunctions",
    "LongParameterList",
    "LargeClass",
)

package com.clibeats.data.provider

import com.clibeats.data.network.YouTubeAddressFamily
import com.clibeats.data.provider.api.InnerTubeApi
import com.clibeats.data.provider.api.InnerTubeSessionManager
import com.clibeats.data.provider.dto.BrowseRequest
import com.clibeats.data.provider.dto.BrowseResponse
import com.clibeats.data.provider.dto.InnerTubeContext
import com.clibeats.data.provider.dto.NextRequest
import com.clibeats.data.provider.dto.PlayerRequest
import com.clibeats.data.provider.dto.SearchRequest
import com.clibeats.data.provider.dto.SearchResponse
import com.clibeats.data.provider.mapper.AlbumHit
import com.clibeats.data.provider.mapper.artistSongsPlaylistId
import com.clibeats.data.provider.mapper.chartPlaylistBrowseId
import com.clibeats.data.provider.mapper.pageArtist
import com.clibeats.data.provider.mapper.pageCover
import com.clibeats.data.provider.mapper.pageTitle
import com.clibeats.data.provider.mapper.playlistTracks
import com.clibeats.data.provider.mapper.radioContinuation
import com.clibeats.data.provider.mapper.toAlbumHits
import com.clibeats.data.provider.mapper.toArtistHits
import com.clibeats.data.provider.mapper.toPlaylistHits
import com.clibeats.data.provider.mapper.toRadioTrackList
import com.clibeats.data.provider.mapper.toTrack
import com.clibeats.data.provider.mapper.toTrackList
import com.clibeats.data.provider.youtube.ExtractedStreamInfo
import com.clibeats.data.provider.youtube.NewPipeExtractorResolver
import com.clibeats.data.provider.youtube.PoTokenGenerator
import com.clibeats.data.provider.youtube.PoTokenResult
import com.clibeats.data.provider.youtube.StreamCacheManager
import com.clibeats.data.provider.youtube.StreamProber
import com.clibeats.data.provider.youtube.StreamUrlDeobfuscator
import com.clibeats.data.provider.youtube.VisionOsStreamResolver
import com.clibeats.data.provider.youtube.YouTubeClientConfig
import com.clibeats.data.provider.youtube.YouTubeClientStrategy
import com.clibeats.data.provider.youtube.YouTubeMediaHeaders
import com.clibeats.di.NetworkModule
import com.clibeats.domain.model.HomeItem
import com.clibeats.domain.model.PlaybackException
import com.clibeats.domain.model.Playlist
import com.clibeats.domain.model.StreamTier
import com.clibeats.domain.model.Track
import com.clibeats.domain.provider.MusicProvider
import com.clibeats.domain.provider.ProviderId
import com.clibeats.domain.provider.ProviderResult
import com.clibeats.util.DiagnosticLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import retrofit2.HttpException
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Named
import javax.inject.Singleton

private const val ALBUM_PREFIX = "MPREb_"

@Singleton
class YouTubeMusicProvider
    @Inject
    constructor(
        private val api: InnerTubeApi,
        private val poTokenGenerator: PoTokenGenerator,
        private val streamCacheManager: StreamCacheManager,
        private val newPipeExtractorResolver: NewPipeExtractorResolver,
        /** Settings -> Streaming quality with the network in use; null in tests means high. */
        private val qualityPolicy: com.clibeats.data.network.StreamQualityPolicy? = null,
        /** Fast direct VISIONOS stream resolver (single ~180 ms POST, full-song HTTP 206 past 1 MiB); null in tests. */
        private val visionOsStreamResolver: VisionOsStreamResolver? = null,
        /** Lightweight WEB_REMIX session & idle connection recovery manager; null in tests. */
        private val sessionManager: InnerTubeSessionManager? = null,
        /** Dedicated non-WEB_REMIX InnerTube client for fallback /player requests; null in tests. */
        @Named(NetworkModule.PLAYER_INNERTUBE_API_QUALIFIER)
        private val playerApi: InnerTubeApi? = null,
        /** Past-1-MiB audio byte prober that rejects 403-after-1MiB URLs before ExoPlayer opens them; null in tests. */
        private val streamProber: StreamProber? = null,
    ) : MusicProvider {
        override val providerId: String = "youtube_music"
        override val displayName: String = "YouTube Music"

        /** Tracks whose fast-path stream just failed, so immediate retry skips directly to alternate clients. */
        private val bypassFastPathOnce = ConcurrentHashMap.newKeySet<String>()

        /** Tracks retrying with MP4/AAC alternate container before falling back to slower extractors. */
        private val preferMp4Once = ConcurrentHashMap.newKeySet<String>()

        /** Per-track excluded client IDs after a mid-playback 403/404/410 refusal (10 min TTL). */
        private val excludedClients = ConcurrentHashMap<String, ConcurrentHashMap<String, Long>>()

        /** Recently minted stream URL -> (rawVideoId, clientId) for mid-playback refusal feedback. */
        private val mintedStreams = ConcurrentHashMap<String, Pair<String, String>>()

        override suspend fun search(
            query: String,
            limit: Int,
        ): ProviderResult<List<Track>> = search(query, limit, songsOnly = true, fallbackToUnfiltered = true)

        /**
         * Music videos for [query] (the Videos filter, which includes each video's length). The playlist import
         * uses it for songs that only exist on YouTube as a video (no audio-only release in this region).
         */
        suspend fun searchIncludingVideos(
            query: String,
            limit: Int,
        ): ProviderResult<List<Track>> = search(query, limit, songsOnly = false, fallbackToUnfiltered = false)

        /** Albums, singles and EPs for [query]; null when YouTube Music can't be reached. */
        suspend fun searchAlbums(query: String): List<AlbumHit>? =
            runCatchingCancellable {
                val resp =
                    executeInnerTubeSearch("albums") { visitor, cver ->
                        SearchRequest.forAlbums(query, visitorData = visitor).withVersion(cver)
                    }
                resp.toAlbumHits()
            }.getOrNull()

        /** Playlists for [query] (YouTube Music's own and community ones); null when it can't be reached. */
        suspend fun searchPlaylists(query: String): List<HomeItem.Collection>? =
            runCatchingCancellable {
                val resp =
                    executeInnerTubeSearch("playlists") { visitor, cver ->
                        SearchRequest.forPlaylists(query, visitorData = visitor).withVersion(cver)
                    }
                resp.toPlaylistHits()
            }.getOrNull()

        /**
         * Every track on [album] (album pages leave the artist out of each row, so it's filled from the album).
         * Some official tracks are only reachable this way: YouTube Music leaves them out of song search.
         */
        suspend fun albumTracks(album: AlbumHit): List<Track>? =
            runCatchingCancellable {
                val response = browse(BrowseRequest.page(album.browseId))
                response.playlistTracks().map {
                    it.copy(
                        artist = it.artist.ifBlank { album.artist },
                        album = it.album.ifBlank { album.title },
                        artworkUrl = it.artworkUrl ?: album.artworkUrl,
                    )
                }
            }.getOrNull()

        /**
         * Every song by [artistName] (YouTube Music's own "Songs" list for the artist, about 100, most played
         * first), found through the artist's page; null when the artist or its list can't be found.
         */
        suspend fun artistSongs(
            artistName: String,
            channelId: String? = null,
        ): List<Track>? =
            runCatchingCancellable {
                val id =
                    channelId?.takeIf { it.startsWith("UC") } ?: run {
                        val resp =
                            executeInnerTubeSearch("artists") { visitor, cver ->
                                SearchRequest.forArtists(artistName, visitorData = visitor).withVersion(cver)
                            }
                        val hits = resp.toArtistHits()
                        (hits.firstOrNull { it.second.equals(artistName, ignoreCase = true) } ?: hits.firstOrNull())
                            ?.first
                    } ?: return@runCatchingCancellable null
                val artistPage = browse(BrowseRequest.page(id))
                val songsId = artistPage.artistSongsPlaylistId()
                val songs = songsId?.let { page(it)?.second }.orEmpty()
                songs.ifEmpty { artistPage.playlistTracks() }.ifEmpty { null }
            }.getOrNull()

        /** The song behind a shared link's video id; null when YouTube Music can't be reached. */
        suspend fun songById(videoId: String): Track? =
            runCatchingCancellable {
                val cver = sessionManager?.currentClientVersion() ?: InnerTubeSessionManager.WEB_REMIX_CLIENT_VERSION
                api.player(PlayerRequest(InnerTubeContext.default(sessionManager?.currentVisitorData(), cver), videoId))
                    .videoDetails?.toTrack()
            }.getOrNull()

        /**
         * A playlist ("VL...") or album ("MPREb_...") page: its name and songs (the first page, about 100).
         * Null when YouTube Music can't be reached.
         */
        suspend fun page(browseId: String): Pair<String, List<Track>>? =
            runCatchingCancellable {
                val response = browse(BrowseRequest.page(browseId))
                val title = response.pageTitle().orEmpty()
                val tracks = response.playlistTracks()
                val artist = response.pageArtist().orEmpty()
                val cover = response.pageCover()
                title to
                    tracks.map {
                        it.copy(
                            artist = it.artist.ifBlank { artist },
                            album = it.album.ifBlank { if (browseId.startsWith(ALBUM_PREFIX)) title else "" },
                            artworkUrl = it.artworkUrl ?: cover,
                        )
                    }
            }.getOrNull()

        private suspend fun search(
            query: String,
            limit: Int,
            songsOnly: Boolean,
            fallbackToUnfiltered: Boolean,
        ): ProviderResult<List<Track>> {
            val traceId = DiagnosticLogger.generateTraceId()
            val startMs = System.currentTimeMillis()
            DiagnosticLogger.logSearchRequest(traceId, query)

            return runCatchingCancellable {
                val response =
                    executeInnerTubeSearch(traceId) { visitor, cver ->
                        SearchRequest.forQuery(
                            query = query,
                            filterSongs = songsOnly,
                            visitorData = visitor,
                            clientVersion = cver,
                        )
                    }
                var tracks = response.toTrackList().take(limit)
                // If filtered "Songs" search returned empty on a real InnerTube response, try unfiltered
                // search so remixes/indie/regional tracks never produce bogus "could not find" errors.
                val hasRealContents =
                    (response.contents as? kotlinx.serialization.json.JsonObject)?.isNotEmpty() == true
                if (tracks.isEmpty() && fallbackToUnfiltered && hasRealContents) {
                    val unfiltered =
                        runCatchingCancellable {
                            executeInnerTubeSearch("$traceId-all") { visitor, cver ->
                                SearchRequest.forUnfiltered(query, visitorData = visitor, clientVersion = cver)
                            }.toTrackList().take(limit)
                        }.getOrNull().orEmpty()
                    if (unfiltered.isNotEmpty()) tracks = unfiltered
                }
                val durationMs = (System.currentTimeMillis() - startMs).coerceAtLeast(0L)
                DiagnosticLogger.logSearchResponse(traceId, tracks.size, durationMs = durationMs, httpCode = 200)
                ProviderResult.Success(tracks)
            }.getOrElse { e ->
                // Zero-403 guarantee: if WEB_REMIX search is rejected (403/429/400) or fails, fall back
                // seamlessly to NewPipeExtractor YouTube Music search when available.
                val code = (e as? HttpException)?.code() ?: -1
                if (code == HTTP_FORBIDDEN || code == HTTP_TOO_MANY_REQUESTS || code == HTTP_BAD_REQUEST) {
                    val fallbackTracks =
                        runCatchingCancellable {
                            newPipeExtractorResolver.searchMusic(query, limit, songsOnly = songsOnly)
                        }.getOrNull()
                    if (!fallbackTracks.isNullOrEmpty()) {
                        val durationMs = (System.currentTimeMillis() - startMs).coerceAtLeast(0L)
                        val detail = "trace=$traceId http=$code count=${fallbackTracks.size}"
                        DiagnosticLogger.logRecovery("SEARCH_NEWPIPE_FALLBACK", detail)
                        DiagnosticLogger.logSearchResponse(
                            traceId = traceId,
                            count = fallbackTracks.size,
                            durationMs = durationMs,
                            httpCode = 200,
                        )
                        return ProviderResult.Success(fallbackTracks)
                    }
                }
                val durationMs = (System.currentTimeMillis() - startMs).coerceAtLeast(0L)
                val classified = classifySearchError(e)
                DiagnosticLogger.logError(
                    traceId,
                    "SEARCH_FAILED",
                    "http=$code durationMs=$durationMs reason=$classified raw=${e.javaClass.simpleName}",
                )
                ProviderResult.Error(
                    message = classified,
                    cause = e,
                )
            }
        }

        private val priority = SearchPriority()

        private suspend fun executeInnerTubeSearch(
            traceId: String,
            buildRequest: (visitorData: String?, clientVersion: String) -> SearchRequest,
        ): SearchResponse =
            priority.run {
                val manager = sessionManager ?: return@run api.search(buildRequest(null, InnerTubeSessionManager.WEB_REMIX_CLIENT_VERSION))
                val session = manager.searchSession()
                try {
                    api.search(buildRequest(session.visitor, manager.currentClientVersion())).also {
                        manager.accept(session, it.responseContext?.visitorData)
                    }
                } catch (http: HttpException) {
                    if (http.code() != HTTP_FORBIDDEN && http.code() != HTTP_BAD_REQUEST) throw http
                    val fresh = manager.searchSession(rejected = session)
                    val detail = "visitor=${fresh.visitor != null} generation=${fresh.generation}"
                    DiagnosticLogger.logRecovery("SEARCH_HTTP_${http.code()}", "trace=$traceId $detail")
                    try {
                        api.search(buildRequest(fresh.visitor, manager.currentClientVersion())).also {
                            manager.accept(fresh, it.responseContext?.visitorData)
                        }
                    } catch (retry: HttpException) {
                        DiagnosticLogger.logError(traceId, "SEARCH_RETRY_FAILED", "http=${retry.code()} $detail")
                        throw retry
                    }
                }
            }

        internal suspend fun browse(request: BrowseRequest): BrowseResponse =
            executeInnerTubeBrowse { visitor, cver -> request.withSession(visitor, cver) }

        internal suspend fun browseContinuation(
            token: String,
            visitorData: String?,
        ): BrowseResponse {
            val cver = sessionManager?.currentClientVersion() ?: InnerTubeSessionManager.WEB_REMIX_CLIENT_VERSION
            val activeVisitor = visitorData ?: sessionManager?.currentVisitorData()
            return api.browseContinuation(
                token = token,
                continuation = token,
                visitorData = activeVisitor,
                body = BrowseRequest.continuation(activeVisitor).withSession(activeVisitor, cver),
            )
        }

        internal suspend fun executeInnerTubeBrowse(
            buildRequest: (visitorData: String?, clientVersion: String) -> BrowseRequest,
        ): BrowseResponse {
            val manager = sessionManager ?: return api.browse(buildRequest(null, InnerTubeSessionManager.WEB_REMIX_CLIENT_VERSION))
            val session = manager.searchSession()
            return try {
                api.browse(buildRequest(session.visitor, manager.currentClientVersion())).also {
                    manager.accept(session, it.responseContext?.visitorData)
                }
            } catch (http: HttpException) {
                if (http.code() != HTTP_FORBIDDEN && http.code() != HTTP_BAD_REQUEST) throw http
                val fresh = manager.searchSession(rejected = session)
                api.browse(buildRequest(fresh.visitor, manager.currentClientVersion())).also {
                    manager.accept(fresh, it.responseContext?.visitorData)
                }
            }
        }

        private inline fun <T> runCatchingCancellable(block: () -> T): Result<T> =
            runCatching(block).onFailure { if (it is CancellationException) throw it }

        /**
         * The country's chart from YouTube Music's Charts page (daily top music videos, where the phone is),
         * falling back to a "top songs <country>" search when charts aren't available there.
         */
        override suspend fun trending(limit: Int): ProviderResult<List<Track>> {
            val country = com.clibeats.data.provider.dto.UserLocale.gl
            val chart =
                runCatchingCancellable {
                    val playlistId =
                        executeInnerTubeBrowse { visitor, cver ->
                            BrowseRequest.charts(country).withSession(visitor, cver)
                        }.chartPlaylistBrowseId()
                    playlistId?.let {
                        executeInnerTubeBrowse { visitor, cver ->
                            BrowseRequest.page(it).withSession(visitor, cver)
                        }.playlistTracks()
                    }
                }.getOrNull()
            if (!chart.isNullOrEmpty()) return ProviderResult.Success(chart.take(limit))
            val name = com.clibeats.data.provider.dto.UserLocale.countryName
            return search(if (name.isBlank()) "trending music" else "top songs $name", limit)
        }

        override suspend fun getTrack(trackId: String): ProviderResult<Track> {
            val rawId = ProviderId.rawSourceId(providerId, trackId)
            val searchRes = search(rawId, 1)
            if (searchRes is ProviderResult.Success && searchRes.data.isNotEmpty()) {
                return ProviderResult.Success(searchRes.data.first())
            }
            return ProviderResult.Error("Track not found: $trackId")
        }

        // A URL can resolve successfully and still be rejected when Media3 opens it.
        private val rejectedStream = ConcurrentHashMap.newKeySet<String>()

        internal fun preferFallback(trackId: String) {
            rejectedStream.add(ProviderId.rawSourceId(providerId, trackId))
        }

        /**
         * Called from `ChunkedHttpDataSource` when `googlevideo.com` refuses a real media fetch
         * (HTTP 403/404/410): evicts the dead URL and excludes the client profile that minted it
         * for this track so recovery immediately switches to a different working client.
         */
        fun onPlaybackRefused(
            url: String,
            responseCode: Int,
        ) {
            if (responseCode !in StreamProber.REFUSAL_CODES) return
            if (url.toHttpUrlOrNull()?.host?.endsWith("googlevideo.com") != true) return
            val minted = mintedStreams.remove(url) ?: return
            val (rawId, clientId) = minted
            excludeClient(rawId, clientId)
            streamCacheManager.invalidate(providerId, rawId)
            DiagnosticLogger.logRecovery("STREAM_CLIENT_EXCLUDED", "id=$rawId client=$clientId http=$responseCode")
        }

        override suspend fun stream(trackId: String): ProviderResult<String> {
            return resolveStream(trackId, forDownload = false)
        }

        internal suspend fun streamAtTier(
            trackId: String,
            tier: StreamTier,
        ): ProviderResult<String> = resolveStream(trackId, forDownload = false, pinnedTier = tier)

        /** Downloads always get the best stream (Opus at the highest bitrate), whatever the Data saver setting. */
        override suspend fun streamForDownload(trackId: String): ProviderResult<String> =
            resolveStream(trackId = trackId, forDownload = true)

        @Suppress("ReturnCount")
        private suspend fun resolveStream(
            trackId: String,
            forDownload: Boolean,
            pinnedTier: StreamTier? = null,
        ): ProviderResult<String> {
            val rawId = ProviderId.rawSourceId(providerId, trackId)
            val traceId = DiagnosticLogger.generateTraceId()
            DiagnosticLogger.logStreamResolutionStarted(traceId, rawId)

            val tier = if (forDownload) StreamTier.HIGH else pinnedTier ?: qualityPolicy?.tierNow() ?: StreamTier.HIGH
            val variant = if (tier == StreamTier.HIGH) "" else tier.name.lowercase()

            // 1. Check cache
            val retry = !forDownload && rejectedStream.remove(rawId)
            val skipFastPath = !forDownload && (bypassFastPathOnce.remove(rawId) || retry)
            val useMp4 = !forDownload && preferMp4Once.remove(rawId)
            val cached = if (skipFastPath || useMp4) null else streamCacheManager.get(providerId, rawId, variant)
            if (cached != null) {
                DiagnosticLogger.logStreamUrlResolved(
                    traceId = traceId,
                    host = cached.host,
                    itag = cached.itag,
                    mimeType = cached.mimeType,
                    expiresAtMs = cached.expiresAtMs,
                )
                return ProviderResult.Success(cached.url)
            }

            val excluded = excludedFor(rawId)
            var ipv4TrialTried = false

            // 2. Fast path A: VISIONOS 1.04 (single ~180 ms POST, full-song HTTP 206 past 1 MiB)
            //    Fast path B: VISIONOS 0.1 (BitChord's anonymous Safari-UA profile, verified HTTP 206 past 1 MiB)
            if (!skipFastPath && visionOsStreamResolver != null) {
                val profiles =
                    listOf(
                        VisionOsStreamResolver.Profile.NATIVE_1_04,
                        VisionOsStreamResolver.Profile.LEGACY_0_1,
                    ).filterNot { it.id in excluded }
                for (profile in profiles) {
                    val outcome =
                        resolveAndProbe(
                            rawId = rawId,
                            clientId = profile.id,
                            allowIpv4Trial = !ipv4TrialTried,
                            fetch = {
                                withTimeoutOrNull(FAST_PATH_TIMEOUT_MS) {
                                    visionOsStreamResolver.resolveStream(
                                        rawId = rawId,
                                        traceId = traceId,
                                        tier = tier,
                                        preferMp4Container = useMp4,
                                        profile = profile,
                                    )
                                }
                            },
                        )
                    if (outcome.ipv4TrialAttempted) ipv4TrialTried = true
                    outcome.verified?.let {
                        recordVerified(traceId, rawId, it, variant, profile.id)
                        return ProviderResult.Success(it.url)
                    }
                }
            }

            // 3. NewPipeExtractor v0.27.1 (serialized Rhino JS extraction, /next stubbed, verified past 1 MiB)
            if ("NEWPIPE" !in excluded) {
                val npOutcome =
                    resolveAndProbe(
                        rawId = rawId,
                        clientId = "NEWPIPE",
                        allowIpv4Trial = !ipv4TrialTried,
                        fetch = { newPipeExtractorResolver.resolveStream(rawId, traceId, tier = tier) },
                    )
                if (npOutcome.ipv4TrialAttempted) ipv4TrialTried = true
                npOutcome.verified?.let {
                    recordVerified(traceId, rawId, it, variant, "NEWPIPE")
                    return ProviderResult.Success(it.url)
                }
            }

            // 4. Fallback: InnerTube player API chain (with PO token), probing every candidate past 1 MiB
            // so 403-after-1MiB clients (such as ANDROID_VR) are never handed to ExoPlayer.
            val poTokenResult = poTokenGenerator.getPoToken(traceId, rawId)
            val fallbackClients = YouTubeClientStrategy.FALLBACK_CHAIN.filterNot { it.name in excluded }
            val full =
                resolveWithInnerTube(
                    rawId = rawId,
                    traceId = traceId,
                    options = StreamExtractOptions(tier = tier, preferMp4Container = useMp4),
                    clients = fallbackClients,
                    timeoutMs = FULL_PATH_TIMEOUT_MS,
                    poTokenResult = poTokenResult,
                    allowIpv4Trial = !ipv4TrialTried,
                )
            if (full.info != null) {
                recordVerified(traceId, rawId, full.info, variant, full.info.clientId ?: "INNERTUBE")
                return ProviderResult.Success(full.info.url)
            }

            val lastErrorMessage = full.lastError.ifBlank { "Unknown player error" }
            DiagnosticLogger.logError(traceId, "STREAM_RESOLUTION_FAILED", lastErrorMessage)
            return ProviderResult.Error(
                message = "Failed to resolve stream for $rawId: $lastErrorMessage",
                cause = PlaybackException.StreamResolutionFailed(lastErrorMessage),
            )
        }

        private data class ProbeOutcome(
            val verified: ExtractedStreamInfo?,
            val ipv4TrialAttempted: Boolean,
        )

        /**
         * Fetches a stream URL via [fetch] and probes it past the 1 MiB auth boundary when [streamProber]
         * is installed. On a `REFUSED` verdict, runs one automatic IPv4-only trial (dual-stack mismatch
         * guard, matching BitChord's `YouTubeAddressFamily`), then excludes [clientId] for this track.
         */
        private suspend fun resolveAndProbe(
            rawId: String,
            clientId: String,
            allowIpv4Trial: Boolean,
            fetch: suspend () -> ExtractedStreamInfo?,
        ): ProbeOutcome {
            val prober = streamProber
            val first = fetch() ?: return ProbeOutcome(null, ipv4TrialAttempted = false)
            if (prober == null) return ProbeOutcome(first, ipv4TrialAttempted = false)

            val verdict = withContext(Dispatchers.IO) { prober.probe(first.url, first.userAgent) }
            if (verdict == StreamProber.Verdict.OK) {
                return ProbeOutcome(first, ipv4TrialAttempted = false)
            }

            if (verdict == StreamProber.Verdict.REFUSED && allowIpv4Trial) {
                retryWithIpv4Trial(rawId, clientId, prober, fetch)?.let { return it }
            }

            if (verdict == StreamProber.Verdict.REFUSED) {
                excludeClient(rawId, clientId)
            }
            return ProbeOutcome(null, ipv4TrialAttempted = false)
        }

        private suspend fun retryWithIpv4Trial(
            rawId: String,
            clientId: String,
            prober: StreamProber,
            fetch: suspend () -> ExtractedStreamInfo?,
        ): ProbeOutcome? {
            val trialKey = YouTubeAddressFamily.beginTrial() ?: return null
            var trialPlayed = false
            try {
                val retried = fetch()
                val retryVerdict =
                    retried?.let { withContext(Dispatchers.IO) { prober.probe(it.url, it.userAgent) } }
                trialPlayed = retryVerdict == StreamProber.Verdict.OK
                if (trialPlayed && retried != null) {
                    return ProbeOutcome(retried, ipv4TrialAttempted = true)
                }
            } finally {
                YouTubeAddressFamily.endTrial(trialKey, played = trialPlayed)
            }
            excludeClient(rawId, clientId)
            return ProbeOutcome(null, ipv4TrialAttempted = true)
        }

        private fun recordVerified(
            traceId: String,
            rawId: String,
            extracted: ExtractedStreamInfo,
            variant: String,
            clientId: String,
        ) {
            if (mintedStreams.size >= MAX_MINTED_TRACKED) mintedStreams.clear()
            mintedStreams[extracted.url] = rawId to clientId
            recordStreamSuccess(
                streamCacheManager = streamCacheManager,
                providerId = providerId,
                traceId = traceId,
                rawId = rawId,
                extracted = extracted.copy(clientId = clientId),
                variant = variant,
            )
        }

        private fun excludeClient(
            rawId: String,
            clientId: String,
        ) {
            val now = System.currentTimeMillis()
            excludedClients.getOrPut(rawId) { ConcurrentHashMap() }[clientId] = now + CLIENT_EXCLUDE_TTL_MS
        }

        private fun excludedFor(rawId: String): Set<String> {
            val map = excludedClients[rawId] ?: return emptySet()
            val now = System.currentTimeMillis()
            map.entries.removeAll { it.value <= now }
            return map.keys.toSet()
        }

        override suspend fun relatedTracks(
            trackId: String,
            limit: Int,
        ): ProviderResult<List<Track>> {
            val rawId = ProviderId.rawSourceId(providerId, trackId)
            return runCatchingCancellable {
                val tracks = LinkedHashMap<String, Track>()
                var json = executeInnerTubeNext(NextRequest.radio(rawId))
                var pages = 1
                while (true) {
                    json.toRadioTrackList()
                        .filter { ProviderId.rawSourceId(providerId, it.id) != rawId }
                        .forEach { tracks.putIfAbsent(it.id, it) }
                    val more = json.radioContinuation()
                    if (tracks.size >= limit || more == null || pages >= MAX_RADIO_PAGES) break
                    json = runCatchingCancellable { executeInnerTubeNext(NextRequest.radioPage(more)) }.getOrNull() ?: break
                    pages++
                }
                ProviderResult.Success(tracks.values.take(limit))
            }.getOrElse { e ->
                ProviderResult.Error(
                    message = "Radio failed for $rawId: ${e.message}",
                    cause = e,
                )
            }
        }

        private suspend fun executeInnerTubeNext(request: NextRequest): kotlinx.serialization.json.JsonElement {
            val manager = sessionManager ?: return api.next(request)
            val session = manager.searchSession()
            val withSession =
                request.copy(
                    context =
                        request.context.copy(
                            client =
                                request.context.client.copy(
                                    clientVersion = manager.currentClientVersion(),
                                    visitorData = session.visitor ?: request.context.client.visitorData,
                                ),
                        ),
                )
            return try {
                api.next(withSession)
            } catch (http: HttpException) {
                if (http.code() != HTTP_FORBIDDEN && http.code() != HTTP_BAD_REQUEST) throw http
                val fresh = manager.searchSession(rejected = session)
                val retryReq =
                    request.copy(
                        context =
                            request.context.copy(
                                client =
                                    request.context.client.copy(
                                        clientVersion = manager.currentClientVersion(),
                                        visitorData = fresh.visitor,
                                    ),
                            ),
                    )
                api.next(retryReq)
            }
        }

        /** Tries [clients] in order; probes each candidate past 1 MiB before accepting. */
        private suspend fun resolveWithInnerTube(
            rawId: String,
            traceId: String,
            options: StreamExtractOptions,
            clients: List<YouTubeClientConfig>,
            timeoutMs: Long,
            poTokenResult: PoTokenResult?,
            allowIpv4Trial: Boolean = true,
        ): InnerTubeAttempt {
            var lastErrorMessage = ""
            val targetPlayerApi = playerApi ?: api
            var triedIpv4 = !allowIpv4Trial
            val info =
                withTimeoutOrNull(timeoutMs) {
                    for (clientConfig in clients) {
                        val outcome =
                            resolveAndProbe(
                                rawId = rawId,
                                clientId = clientConfig.name,
                                allowIpv4Trial = !triedIpv4,
                                fetch = {
                                    DiagnosticLogger.logPlayerRequest(traceId, clientConfig.name, rawId)
                                    val requestResult =
                                        runCatchingCancellable {
                                            targetPlayerApi.player(
                                                body =
                                                    PlayerRequest.forClient(
                                                        videoId = rawId,
                                                        config = clientConfig,
                                                        poToken = poTokenResult?.poToken,
                                                        visitorData = poTokenResult?.visitorData ?: sessionManager?.currentVisitorData(),
                                                    ),
                                                userAgent = clientConfig.userAgent,
                                            )
                                        }
                                    val playerResp = requestResult.getOrNull()
                                    if (playerResp == null) {
                                        lastErrorMessage =
                                            requestResult.exceptionOrNull()?.message ?: "HTTP failure"
                                        DiagnosticLogger.logPlayerResponse(
                                            traceId,
                                            clientConfig.name,
                                            "HTTP_ERROR: $lastErrorMessage",
                                        )
                                        return@resolveAndProbe null
                                    }

                                    val status = playerResp.playabilityStatus?.status ?: "OK"
                                    DiagnosticLogger.logPlayerResponse(traceId, clientConfig.name, status)
                                    if (status == "LOGIN_REQUIRED" || status == "UNPLAYABLE" || status == "ERROR") {
                                        lastErrorMessage = playerResp.playabilityStatus?.reason ?: status
                                        if (status == "LOGIN_REQUIRED") {
                                            DiagnosticLogger.logError(traceId, "BOT_CHECK_FAILED", lastErrorMessage)
                                        }
                                        return@resolveAndProbe null
                                    }

                                    val streamingData = playerResp.streamingData
                                    if (streamingData == null) {
                                        lastErrorMessage = "No streamingData in player response"
                                        return@resolveAndProbe null
                                    }

                                    val extracted =
                                        StreamUrlDeobfuscator.extractAudioStream(
                                            streamingData = streamingData,
                                            traceId = traceId,
                                            tier = options.tier,
                                            preferMp4Container = options.preferMp4Container,
                                        )
                                    if (extracted != null) {
                                        extracted.copy(userAgent = clientConfig.userAgent, clientId = clientConfig.name)
                                    } else {
                                        lastErrorMessage = "No playable audio format in player response"
                                        null
                                    }
                                },
                            )
                        if (outcome.ipv4TrialAttempted) triedIpv4 = true
                        if (outcome.verified != null) return@withTimeoutOrNull outcome.verified
                        if (lastErrorMessage.isBlank()) lastErrorMessage = "${clientConfig.name} stream refused by CDN"
                    }
                    null
                }
            return InnerTubeAttempt(info, lastErrorMessage)
        }

        /** Bitrate (kbps) of the stream extracted for [trackId], if it's still cached. */
        fun cachedBitrateKbps(
            trackId: String,
            streamUrl: String,
        ): Int? =
            streamCacheManager.findByUrl(providerId, ProviderId.rawSourceId(providerId, trackId), streamUrl)
                ?.bitrate
                ?.takeIf { it > 0 }
                ?.div(BITS_PER_KBIT)

        /** Matching HTTP User-Agent for the client that produced [streamUrl], preventing CDN 403s. */
        fun cachedUserAgent(
            trackId: String,
            streamUrl: String,
        ): String =
            YouTubeMediaHeaders.userAgentFor(
                url = streamUrl,
                preferredUserAgent =
                    streamCacheManager.findByUrl(providerId, ProviderId.rawSourceId(providerId, trackId), streamUrl)
                        ?.userAgent,
            )

        /** Full client-matched media headers (User-Agent + Origin/Referer for web clients only). */
        fun mediaHeadersFor(
            trackId: String,
            streamUrl: String,
        ): Map<String, String> {
            val cachedUa =
                streamCacheManager.findByUrl(providerId, ProviderId.rawSourceId(providerId, trackId), streamUrl)
                    ?.userAgent
            return YouTubeMediaHeaders.headersFor(streamUrl, cachedUa)
        }

        /** Next resolve for [trackId] will drop cached URL and ask for the alternate MP4/AAC stream. */
        fun preferAlternateFormat(trackId: String) {
            val rawId = ProviderId.rawSourceId(providerId, trackId)
            preferMp4Once.add(rawId)
            streamCacheManager.invalidate(providerId, rawId)
        }

        fun invalidateCache(trackId: String) {
            val rawId = ProviderId.rawSourceId(providerId, trackId)
            bypassFastPathOnce.add(rawId)
            visionOsStreamResolver?.invalidateVisitorData()
            streamCacheManager.invalidate(providerId, rawId)
        }

        override suspend fun playlists(): ProviderResult<List<Playlist>> {
            return ProviderResult.Success(emptyList())
        }

        override suspend fun queue(): ProviderResult<List<Track>> {
            return ProviderResult.Success(emptyList())
        }
    }

private fun SearchRequest.withVersion(clientVersion: String): SearchRequest =
    copy(context = context.copy(client = context.client.copy(clientVersion = clientVersion)))

private fun BrowseRequest.withSession(
    visitorData: String?,
    clientVersion: String,
): BrowseRequest =
    copy(
        context =
            context.copy(
                client =
                    context.client.copy(
                        clientVersion = clientVersion,
                        visitorData = visitorData ?: context.client.visitorData,
                    ),
            ),
    )

private data class StreamExtractOptions(
    val tier: StreamTier,
    val preferMp4Container: Boolean = false,
)

private data class InnerTubeAttempt(
    val info: ExtractedStreamInfo?,
    val lastError: String,
)

@Suppress("LongParameterList")
private fun recordStreamSuccess(
    streamCacheManager: StreamCacheManager,
    providerId: String,
    traceId: String,
    rawId: String,
    extracted: ExtractedStreamInfo,
    variant: String,
) {
    DiagnosticLogger.logStreamFormatSelected(
        traceId = traceId,
        itag = extracted.itag,
        mimeType = extracted.mimeType,
        bitrate = extracted.bitrate,
    )
    DiagnosticLogger.logStreamUrlResolved(
        traceId = traceId,
        host = extracted.host,
        itag = extracted.itag,
        mimeType = extracted.mimeType,
        expiresAtMs = extracted.expiresAtMs,
    )
    streamCacheManager.put(providerId, rawId, extracted, variant)
}

private fun classifySearchError(error: Throwable): String =
    when (error) {
        is HttpException ->
            when (val code = error.code()) {
                HTTP_FORBIDDEN -> "Online search temporarily blocked (HTTP 403)"
                HTTP_TOO_MANY_REQUESTS -> "Rate limited (HTTP 429)"
                in HTTP_SERVER_ERROR_MIN..HTTP_SERVER_ERROR_MAX -> "YouTube Music server error (HTTP $code)"
                else -> "Online search failed (HTTP $code)"
            }
        is SocketTimeoutException, is TimeoutCancellationException -> "Online search timed out"
        is UnknownHostException -> "Unable to reach YouTube Music (DNS error)"
        is IOException -> "Connection failed"
        else -> error.message?.takeIf { it.isNotBlank() } ?: "Online search failed"
    }

private const val HTTP_BAD_REQUEST = 400
private const val HTTP_FORBIDDEN = 403
private const val HTTP_TOO_MANY_REQUESTS = 429
private const val HTTP_SERVER_ERROR_MIN = 500
private const val HTTP_SERVER_ERROR_MAX = 599
private const val BITS_PER_KBIT = 1000
private const val FAST_PATH_TIMEOUT_MS = 5_000L
private const val MAX_RADIO_PAGES = 4
private const val FULL_PATH_TIMEOUT_MS = 20_000L
private const val CLIENT_EXCLUDE_TTL_MS = 10 * 60 * 1000L
private const val MAX_MINTED_TRACKED = 64
