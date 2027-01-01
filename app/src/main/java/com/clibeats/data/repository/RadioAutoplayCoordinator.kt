// ForbiddenImport: data-layer self-imports are legitimate
@file:Suppress("ForbiddenImport")

package com.clibeats.data.repository

import com.clibeats.data.auth.YouTubeAuthStore
import com.clibeats.data.network.NetworkMonitor
import com.clibeats.data.preferences.AppPreferences
import com.clibeats.domain.model.RepeatMode
import com.clibeats.domain.model.Track
import com.clibeats.domain.provider.ProviderId
import com.clibeats.domain.provider.ProviderRegistry
import com.clibeats.domain.provider.ProviderResult
import com.clibeats.domain.radio.RadioLanguage
import com.clibeats.domain.repository.HistoryRepository
import com.clibeats.domain.repository.LibraryRepository
import com.clibeats.domain.search.LocalTrackMatcher
import com.clibeats.playback.PlayerAdapter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Drives queue autoplay / continuous radio batching extracted from [PlaybackRepositoryImpl].
 * When signed in with Google / YouTube Music, requests personalized audio-only Automix radio,
 * resets anonymous sessions on auth change, boosts familiar liked/top artists softly within
 * the active language, deduplicates across raw IDs and alternate releases, and paces artists
 * so the same artist doesn't repeat back-to-back.
 */
@Suppress("LongParameterList")
@Singleton
class RadioAutoplayCoordinator
    @Inject
    constructor(
        private val appPreferences: AppPreferences,
        private val historyRepository: HistoryRepository,
        private val providerRegistry: ProviderRegistry,
        private val networkMonitor: NetworkMonitor,
        private val youTubeAuthStore: YouTubeAuthStore? = null,
        private val libraryRepository: LibraryRepository? = null,
    ) {
        private class RadioSession(
            val generation: Int,
            val seedId: String,
            val signedIn: Boolean,
            val language: String?,
            val pending: ArrayDeque<Track>,
            val knownRawIds: MutableSet<String>,
        )

        private var radio: RadioSession? = null
        private val radioMutex = Mutex()

        @Suppress("ReturnCount")
        suspend fun checkAutoplay(
            current: Track,
            playerAdapter: PlayerAdapter,
        ) {
            val enabled = runCatching { appPreferences.autoplayEnabled.first() }.getOrDefault(false)
            if (!enabled) return
            if (playerAdapter.playbackState.value.repeatMode != RepeatMode.OFF) return
            if (!networkMonitor.isOnline.value) networkMonitor.isOnline.first { it }
            val queue = playerAdapter.queueFlow.value
            val stateIdx = playerAdapter.playbackState.value.currentIndex
            val currentIndex =
                if (stateIdx in queue.indices && queue[stateIdx].id == current.id) {
                    stateIdx
                } else {
                    queue.indexOfFirst { it.id == current.id }
                }
            if (currentIndex < 0 || currentIndex < queue.lastIndex - 1) return
            radioMutex.withLock { addRadioBatch(current, playerAdapter) }
        }

        suspend fun refreshRadio(playerAdapter: PlayerAdapter) {
            val current = playerAdapter.playbackState.value.currentTrack ?: return
            withContext(Dispatchers.Main) { playerAdapter.removeUpcomingRadio() }
            radioMutex.withLock {
                radio = null
                addRadioBatch(current, playerAdapter)
            }
        }

        @Suppress("CyclomaticComplexMethod")
        private suspend fun addRadioBatch(
            current: Track,
            playerAdapter: PlayerAdapter,
        ) {
            val generation = playerAdapter.queueGeneration
            val signedIn = youTubeAuthStore?.isSignedIn == true
            val currentRawId = rawIdOf(current)
            val existing =
                radio?.takeIf {
                    it.generation == generation &&
                        it.signedIn == signedIn &&
                        (currentRawId == it.seedId || currentRawId in it.knownRawIds)
                }
            var session: RadioSession =
                existing ?: startRadio(current, generation, signedIn, inheritedLanguage = null) ?: return

            val recentTracks =
                runCatching {
                    historyRepository.getRecentlyPlayedTracks(AUTOPLAY_HISTORY_DEDUP_LIMIT).first()
                }.getOrNull().orEmpty()
            val queueTracks = playerAdapter.queueFlow.value
            val skipRawIds = (queueTracks + recentTracks).mapTo(mutableSetOf()) { rawIdOf(it) }
            val skipSignatures = (queueTracks + recentTracks).mapNotNullTo(mutableSetOf()) { songSignature(it) }
            val lastArtist = primaryArtist(queueTracks.lastOrNull() ?: current)
            val batch = takeBatch(session, skipRawIds, skipSignatures, lastArtist)
            if (batch.size < RADIO_BATCH && session.pending.isEmpty()) {
                session =
                    topUpRadioBatch(
                        current = current,
                        queueTracks = queueTracks,
                        session = session,
                        generation = generation,
                        signedIn = signedIn,
                        batch = batch,
                        skipRawIds = skipRawIds,
                        skipSignatures = skipSignatures,
                    )
            }
            radio = session
            if (batch.isEmpty()) return
            withContext(Dispatchers.Main) {
                if (playerAdapter.playbackState.value.currentTrack?.id == current.id &&
                    playerAdapter.queueGeneration == generation
                ) {
                    playerAdapter.addAutoplayTracks(batch)
                }
            }
        }

        @Suppress("LongParameterList")
        private suspend fun topUpRadioBatch(
            current: Track,
            queueTracks: List<Track>,
            session: RadioSession,
            generation: Int,
            signedIn: Boolean,
            batch: MutableList<Track>,
            skipRawIds: MutableSet<String>,
            skipSignatures: MutableSet<String>,
        ): RadioSession {
            val seed =
                queueTracks.lastOrNull {
                    rawIdOf(it) in session.knownRawIds && RadioLanguage.languageOf(it) == session.language
                } ?: queueTracks.lastOrNull() ?: current
            val next =
                startRadio(
                    seed = seed,
                    generation = generation,
                    signedIn = signedIn,
                    inheritedLanguage = session.language ?: NO_LANGUAGE,
                ) ?: return session
            batch.forEach { added ->
                skipRawIds += rawIdOf(added)
                songSignature(added)?.let { skipSignatures += it }
            }
            val tailArtist = primaryArtist(batch.lastOrNull() ?: queueTracks.lastOrNull() ?: current)
            batch += takeBatch(next, skipRawIds, skipSignatures, tailArtist)
            return next
        }

        @Suppress("ReturnCount")
        private suspend fun startRadio(
            seed: Track,
            generation: Int,
            signedIn: Boolean,
            inheritedLanguage: String?,
        ): RadioSession? {
            val provider: com.clibeats.domain.provider.MusicProvider? =
                providerRegistry.getProvider(seed.providerId) ?: providerRegistry.defaultProvider()
            if (provider == null) return null
            val result = provider.relatedTracks(seed.id, RADIO_FETCH_LIMIT)
            val related = (result as? ProviderResult.Success)?.data.orEmpty()
            if (related.isEmpty()) return null
            val language =
                when (inheritedLanguage) {
                    null -> RadioLanguage.forRadio(seed, related)
                    NO_LANGUAGE -> null
                    else -> inheritedLanguage
                }
            val languageOrdered = RadioLanguage.preferSameLanguage(language, related)
            val curated =
                if (signedIn) {
                    val tasteArtists = loadTasteArtists()
                    applyTasteBoost(languageOrdered, language, tasteArtists)
                } else {
                    languageOrdered
                }
            val seedRawId = rawIdOf(seed)
            return RadioSession(
                generation = generation,
                seedId = seedRawId,
                signedIn = signedIn,
                language = language,
                pending = ArrayDeque(curated),
                knownRawIds = curated.mapTo(mutableSetOf()) { rawIdOf(it) }.apply { add(seedRawId) },
            )
        }

        private suspend fun loadTasteArtists(): Set<String> {
            val liked = runCatching { libraryRepository?.getLikedSongs()?.first().orEmpty() }.getOrDefault(emptyList())
            val top =
                runCatching { historyRepository.getMostPlayedTracks(TASTE_PROFILE_LIMIT).first() }
                    .getOrDefault(emptyList())
            return (liked + top).mapNotNullTo(mutableSetOf()) { track ->
                primaryArtist(track).takeIf { it.isNotEmpty() }
            }
        }

        private fun takeBatch(
            session: RadioSession,
            skipRawIds: MutableSet<String>,
            skipSignatures: MutableSet<String>,
            previousArtist: String,
        ): MutableList<Track> {
            val candidates = mutableListOf<Track>()
            val scanLimit = RADIO_BATCH * CANDIDATE_WINDOW_MULTIPLIER
            while (candidates.size < scanLimit && session.pending.isNotEmpty()) {
                val next = session.pending.removeFirst()
                val rawId = rawIdOf(next)
                val sig = songSignature(next)
                val duplicate = rawId in skipRawIds || (sig != null && sig in skipSignatures)
                if (!duplicate) {
                    skipRawIds += rawId
                    if (sig != null) skipSignatures += sig
                    candidates += next
                }
            }
            if (candidates.isEmpty()) return mutableListOf()
            val paced = paceByArtist(candidates, previousArtist)
            val picked = paced.take(RADIO_BATCH).toMutableList()
            val overflow = paced.drop(RADIO_BATCH)
            for (i in overflow.indices.reversed()) {
                val item = overflow[i]
                skipRawIds.remove(rawIdOf(item))
                songSignature(item)?.let { skipSignatures.remove(it) }
                session.pending.addFirst(item)
            }
            return picked
        }

        companion object {
            private const val AUTOPLAY_HISTORY_DEDUP_LIMIT = 25
            private const val TASTE_PROFILE_LIMIT = 30
            private const val RADIO_BATCH = 15
            private const val RADIO_FETCH_LIMIT = 80
            private const val CANDIDATE_WINDOW_MULTIPLIER = 2
            private const val TASTE_BOOST_SLOTS = 4
            private const val TOP_PRESERVE_COUNT = 2
            private const val NO_LANGUAGE = ""

            internal fun rawIdOf(track: Track): String = ProviderId.rawSourceId(track.providerId, track.id)

            internal fun primaryArtist(track: Track): String =
                LocalTrackMatcher.normalize(
                    track.artist
                        .substringBefore(",")
                        .substringBefore("&")
                        .substringBefore(" feat.")
                        .substringBefore(" ft."),
                )

            internal fun songSignature(track: Track): String? {
                val title = LocalTrackMatcher.normalize(track.title)
                val artist = primaryArtist(track)
                return if (title.isNotEmpty() && artist.isNotEmpty()) "$title::$artist" else null
            }

            /**
             * Softly promotes tracks from the signed-in user's liked/most-played artists within the same
             * language group while keeping YouTube Music's top 2 immediate matches pinned at the front.
             */
            internal fun applyTasteBoost(
                tracks: List<Track>,
                radioLanguage: String?,
                tasteArtists: Set<String>,
            ): List<Track> {
                if (tasteArtists.isEmpty() || tracks.size <= TOP_PRESERVE_COUNT) return tracks
                return tracks
                    .withIndex()
                    .sortedWith(
                        compareBy<IndexedValue<Track>> { (_, track) ->
                            when {
                                radioLanguage == null -> 0
                                RadioLanguage.languageOf(track) == radioLanguage -> 0
                                RadioLanguage.languageOf(track) == null -> 1
                                else -> 2
                            }
                        }.thenBy { (index, track) ->
                            if (index < TOP_PRESERVE_COUNT) {
                                index
                            } else if (primaryArtist(track) in tasteArtists) {
                                (index - TASTE_BOOST_SLOTS).coerceAtLeast(TOP_PRESERVE_COUNT)
                            } else {
                                index
                            }
                        }.thenBy { (_, track) ->
                            if (primaryArtist(track) in tasteArtists) 0 else 1
                        }.thenBy { it.index },
                    )
                    .map { it.value }
            }

            /** Reorders [candidates] slightly so the same primary artist does not play back-to-back. */
            internal fun paceByArtist(
                candidates: List<Track>,
                initialArtist: String,
            ): List<Track> {
                if (candidates.size <= 1) return candidates
                val pool = candidates.toMutableList()
                val out = mutableListOf<Track>()
                var lastArtist = initialArtist
                while (pool.isNotEmpty()) {
                    val idx =
                        if (lastArtist.isNotEmpty()) {
                            pool.indexOfFirst { primaryArtist(it) != lastArtist }.takeIf { it >= 0 } ?: 0
                        } else {
                            0
                        }
                    val chosen = pool.removeAt(idx)
                    out += chosen
                    lastArtist = primaryArtist(chosen)
                }
                return out
            }
        }
    }
