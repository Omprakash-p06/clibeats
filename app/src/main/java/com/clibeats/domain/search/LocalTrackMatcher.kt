package com.clibeats.domain.search

import com.clibeats.domain.model.Track
import java.text.Normalizer

/**
 * Unicode- and punctuation-aware local search matcher and pre-normalized index.
 *
 * Handles hyphens, en/em dashes, slashes, apostrophes, extra whitespace, case, and Latin diacritics
 * while preserving international non-Latin scripts (Devanagari, Kana/Kanji, Hangul, Cyrillic, etc.).
 * Supports single-field and cross-field (e.g. "Artist Title") matching plus compact matching
 * ("NodKrai" -> "Nod-Krai", "acdc" -> "AC/DC", "dont start now" -> "Don't Start Now").
 */
object LocalTrackMatcher {
    private val COMBINING_MARKS = Regex("\\p{Mn}+")
    private val APOSTROPHES = Regex("['’`ʼ]")
    private val NON_ALNUM = Regex("[^\\p{L}\\p{N}\\s]")
    private val WHITESPACE = Regex("\\s+")

    /** Normalizes text: NFKD, diacritics removed, apostrophes elided, punctuation mapped to spaces. */
    fun normalize(value: String): String {
        if (value.isBlank()) return ""
        val decomposed = Normalizer.normalize(value, Normalizer.Form.NFKD)
        val withoutMarks = COMBINING_MARKS.replace(decomposed, "")
        val withoutApostrophes = APOSTROPHES.replace(withoutMarks, "")
        val spaced = NON_ALNUM.replace(withoutApostrophes.lowercase(), " ")
        return WHITESPACE.replace(spaced, " ").trim()
    }

    /** Space-stripped form of [normalized] for matching joined queries like "NodKrai" or "acdc". */
    fun compact(normalized: String): String {
        return if (normalized.isEmpty()) "" else WHITESPACE.replace(normalized, "")
    }

    /** Pre-computed normalized fields for one [Track] so keystrokes never re-normalize the library. */
    data class IndexedTrack(
        val track: Track,
        val normTitle: String,
        val compactTitle: String,
        val normArtist: String,
        val compactArtist: String,
        val normAlbum: String,
        val compactAlbum: String,
        val combinedNorm: String,
        val combinedCompact: String,
    )

    fun index(tracks: List<Track>): List<IndexedTrack> =
        tracks.map { track ->
            val nt = normalize(track.title)
            val na = normalize(track.artist)
            val nb = normalize(track.album)
            val ct = compact(nt)
            val ca = compact(na)
            val cb = compact(nb)
            val combined = listOf(nt, na, nb).filter { it.isNotEmpty() }.joinToString(" ")
            IndexedTrack(
                track = track,
                normTitle = nt,
                compactTitle = ct,
                normArtist = na,
                compactArtist = ca,
                normAlbum = nb,
                compactAlbum = cb,
                combinedNorm = combined,
                combinedCompact = ct + ca + cb,
            )
        }

    /** Matches and ranks [indexed] tracks against raw [query]; returns matching tracks best-first. */
    fun search(
        indexed: List<IndexedTrack>,
        query: String,
    ): List<Track> {
        val needle = normalize(query)
        val compactNeedle = compact(needle)
        if (needle.isEmpty() || indexed.isEmpty()) return emptyList()
        val tokens = needle.split(' ').filter { it.isNotEmpty() }
        val scored =
            indexed.mapNotNull { entry ->
                val bucket = matchBucket(needle, compactNeedle, tokens, entry) ?: return@mapNotNull null
                bucket to entry.track
            }
        return scored
            .sortedWith(
                compareBy<Pair<Int, Track>> { it.first }
                    .thenBy { it.second.title.lowercase() }
                    .thenBy { it.second.artist.lowercase() },
            ).map { it.second }
    }

    /** Relevance bucket for a single field (`title`, `artist`, `album`, or playlist name); null if no match. */
    fun fieldMatchBucket(
        needle: String,
        compactNeedle: String,
        tokens: List<String>,
        normHaystack: String,
        compactHaystack: String,
    ): Int? {
        if (normHaystack.isEmpty() && compactHaystack.isEmpty()) return null
        val exactOrPrefix = matchExactOrPrefix(needle, compactNeedle, normHaystack, compactHaystack)
        return exactOrPrefix ?: matchSubstringOrTokens(needle, compactNeedle, tokens, normHaystack, compactHaystack)
    }

    private fun matchExactOrPrefix(
        needle: String,
        compactNeedle: String,
        normHaystack: String,
        compactHaystack: String,
    ): Int? =
        when {
            normHaystack == needle || (compactNeedle.isNotEmpty() && compactHaystack == compactNeedle) -> BUCKET_EXACT
            normHaystack.startsWith(needle) -> BUCKET_PREFIX
            compactNeedle.isNotEmpty() && compactHaystack.startsWith(compactNeedle) -> BUCKET_PREFIX
            else -> null
        }

    private fun matchSubstringOrTokens(
        needle: String,
        compactNeedle: String,
        tokens: List<String>,
        normHaystack: String,
        compactHaystack: String,
    ): Int? =
        when {
            normHaystack.split(' ').any { it == needle } -> BUCKET_WORD
            tokens.size > 1 && tokens.all { normHaystack.contains(it) } -> BUCKET_ALL_TOKENS
            normHaystack.contains(needle) -> BUCKET_SUBSTRING
            compactNeedle.length >= MIN_COMPACT_LENGTH && compactHaystack.contains(compactNeedle) -> BUCKET_COMPACT
            else -> null
        }

    @Suppress("ReturnCount")
    private fun matchBucket(
        needle: String,
        compactNeedle: String,
        tokens: List<String>,
        entry: IndexedTrack,
    ): Int? {
        fieldMatchBucket(needle, compactNeedle, tokens, entry.normTitle, entry.compactTitle)?.let { return it }
        fieldMatchBucket(needle, compactNeedle, tokens, entry.normArtist, entry.compactArtist)?.let {
            return ARTIST_BUCKET_OFFSET + it
        }
        fieldMatchBucket(needle, compactNeedle, tokens, entry.normAlbum, entry.compactAlbum)?.let {
            return ALBUM_BUCKET_OFFSET + it
        }
        val crossFieldTokens =
            tokens.size > 1 && tokens.all { token -> entry.combinedNorm.contains(token) }
        if (crossFieldTokens) return COMBINED_TOKEN_BUCKET
        if (compactNeedle.length >= MIN_COMPACT_LENGTH && entry.combinedCompact.contains(compactNeedle)) {
            return COMBINED_COMPACT_BUCKET
        }
        return null
    }

    private const val MIN_COMPACT_LENGTH = 2
    private const val BUCKET_EXACT = 0
    private const val BUCKET_PREFIX = 1
    private const val BUCKET_WORD = 2
    private const val BUCKET_ALL_TOKENS = 3
    private const val BUCKET_SUBSTRING = 4
    private const val BUCKET_COMPACT = 5
    private const val ARTIST_BUCKET_OFFSET = 10
    private const val ALBUM_BUCKET_OFFSET = 20
    private const val COMBINED_TOKEN_BUCKET = 15
    private const val COMBINED_COMPACT_BUCKET = 26
}
