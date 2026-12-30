@file:Suppress("MagicNumber", "ReturnCount")

package com.clibeats.data.provider

import com.clibeats.domain.model.Track
import com.clibeats.domain.search.LocalTrackMatcher

/**
 * Relevance-boosts online search hits so exact/official song matches (including regional & movie
 * title tracks like `Yajamana (From "Yajamana")`) consistently rank at the very top while
 * preserving YouTube Music's popularity signal and pushing karaoke/slowed/reverb noise down.
 */
internal object OnlineSearchRanker {
    /** True when at least one track in [tracks] has an exact base-title match for [query]. */
    fun hasExactTitleMatch(
        query: String,
        tracks: List<Track>,
    ): Boolean {
        val needle = LocalTrackMatcher.normalize(query)
        if (needle.isEmpty() || tracks.isEmpty()) return false
        val tokens = needle.split(' ').filter { it.isNotEmpty() }
        val queryNoiseTerms = NOISE_TERMS.filter { it in needle }.toSet()
        return tracks.any { track ->
            titleMatchScore(needle, tokens, track) >= EXACT_TITLE_BONUS &&
                noisePenalty(track, queryNoiseTerms) == 0
        }
    }

    /** True when at least one track in [tracks] has a strong title match for [query]. */
    fun hasStrongTitleMatch(
        query: String,
        tracks: List<Track>,
    ): Boolean {
        val needle = LocalTrackMatcher.normalize(query)
        if (needle.isEmpty() || tracks.isEmpty()) return false
        val tokens = needle.split(' ').filter { it.isNotEmpty() }
        return tracks.any { track -> titleMatchScore(needle, tokens, track) >= STRONG_TITLE_THRESHOLD }
    }

    /** Re-ranks [tracks] combining query relevance, native provider position, and audio preference. */
    fun rank(
        query: String,
        tracks: List<Track>,
    ): List<Track> {
        val needle = LocalTrackMatcher.normalize(query)
        if (needle.isEmpty() || tracks.size <= 1) return tracks
        val tokens = needle.split(' ').filter { it.isNotEmpty() }
        val queryNoiseTerms = NOISE_TERMS.filter { it in needle }.toSet()

        return tracks
            .withIndex()
            .sortedByDescending { (index, track) ->
                val titleScore = titleMatchScore(needle, tokens, track)
                val fullFieldScore = combinedFieldScore(tokens, track)
                val positionScore = (MAX_POSITION_BONUS - index * POSITION_DECAY).coerceAtLeast(0)
                val audioBonus = if (!track.isVideo) AUDIO_BONUS else 0
                val noisePenalty = noisePenalty(track, queryNoiseTerms)
                titleScore + fullFieldScore + positionScore + audioBonus - noisePenalty
            }
            .map { it.value }
    }

    private fun titleMatchScore(
        needle: String,
        tokens: List<String>,
        track: Track,
    ): Int {
        val normTitle = LocalTrackMatcher.normalize(track.title)
        val baseTitle = LocalTrackMatcher.normalize(stripTitleDecorations(track.title))
        val compactNeedle = LocalTrackMatcher.compact(needle)
        val compactBase = LocalTrackMatcher.compact(baseTitle)

        return when {
            baseTitle == needle || normTitle == needle || compactBase == compactNeedle -> EXACT_TITLE_BONUS
            baseTitle.startsWith("$needle ") || normTitle.startsWith("$needle ") -> PREFIX_TITLE_BONUS
            baseTitle.startsWith(needle) || normTitle.startsWith(needle) -> PREFIX_CLOSE_BONUS
            containsPhrase(normTitle, needle) -> PHRASE_TITLE_BONUS
            tokens.isNotEmpty() && tokens.all { it in baseTitle || it in normTitle } -> ALL_TOKENS_TITLE_BONUS
            else -> 0
        }
    }

    private fun combinedFieldScore(
        tokens: List<String>,
        track: Track,
    ): Int {
        if (tokens.isEmpty()) return 0
        val combined = LocalTrackMatcher.normalize("${track.title} ${track.artist} ${track.album}")
        val matched = tokens.count { it in combined }
        return when {
            matched == tokens.size -> ALL_TOKENS_COMBINED_BONUS
            matched > 0 -> (matched * PARTIAL_TOKEN_BONUS)
            else -> 0
        }
    }

    private fun containsPhrase(
        haystack: String,
        needle: String,
    ): Boolean = " $needle " in " $haystack "

    private fun noisePenalty(
        track: Track,
        allowedNoiseTerms: Set<String>,
    ): Int {
        val lower = track.title.lowercase()
        val hasNoise = NOISE_TERMS.any { term -> term !in allowedNoiseTerms && term in lower }
        val isLongCompilation =
            track.durationMs > MAX_SINGLE_SONG_MS &&
                "jukebox" !in allowedNoiseTerms &&
                "full album" !in allowedNoiseTerms &&
                "mashup" !in allowedNoiseTerms
        return if (hasNoise || isLongCompilation) NOISE_PENALTY else 0
    }

    /** Strips movie/video suffixes so `"Yajamana (From \"Yajamana\")"` compares its core title `"Yajamana"`. */
    internal fun stripTitleDecorations(title: String): String =
        title
            .replace(PARENS_OR_BRACKETS, " ")
            .substringBefore(" | ")
            .substringBefore(" - Official")
            .replace(MULTI_SPACE, " ")
            .trim()
            .ifEmpty { title }

    private val PARENS_OR_BRACKETS = Regex("""[\(\[][^\)\]]*[\)\]]""")
    private val MULTI_SPACE = Regex("""\s{2,}""")

    private val NOISE_TERMS =
        listOf(
            "karaoke",
            "slowed",
            "reverb",
            "8d audio",
            "8d",
            "ringtone",
            "sped up",
            "nightcore",
            "instrumental",
            "whatsapp status",
            "status video",
            "reaction",
            "trailer",
            "teaser",
            "interview",
            "making of",
            "jukebox",
            "full album",
            "mashup",
            "nonstop",
            "non-stop",
            "dialogue",
            "full movie",
            "promo",
        )

    private const val MAX_SINGLE_SONG_MS = 12 * 60_000L

    private const val EXACT_TITLE_BONUS = 48
    private const val PREFIX_TITLE_BONUS = 32
    private const val PREFIX_CLOSE_BONUS = 24
    private const val PHRASE_TITLE_BONUS = 18
    private const val ALL_TOKENS_TITLE_BONUS = 16
    private const val STRONG_TITLE_THRESHOLD = 24
    private const val ALL_TOKENS_COMBINED_BONUS = 10
    private const val PARTIAL_TOKEN_BONUS = 3
    private const val MAX_POSITION_BONUS = 20
    private const val POSITION_DECAY = 2
    private const val AUDIO_BONUS = 6
    private const val NOISE_PENALTY = 70
}
