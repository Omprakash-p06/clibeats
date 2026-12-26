@file:Suppress("MagicNumber", "ReturnCount", "TooManyFunctions", "TooGenericExceptionCaught")

package com.clibeats.data.lyrics

import android.os.Build
import android.util.Log
import com.clibeats.domain.model.Lyrics
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Adds a translation (into the phone's language) and a pronunciation in Latin letters to each lyric line.
 * - Uses multiple independent Google Translate endpoints (`client=at` on googleapis/google, `client=gtx`, and
 *   `clients5` for translations) with per-endpoint 429 cooldowns so a rate-limited endpoint never stalls or fails
 *   the user.
 * - Runs translations and pronunciations in parallel and emits progressive updates so whichever finishes first
 *   renders immediately.
 * - Uses recursive batch halving instead of sequential per-line calls if a batch line count ever mismatches,
 *   avoiding HTTP 429 storms on shared mobile/Wi-Fi IPs.
 * - Falls back to Android's built-in ICU transliterator for non-Kanji scripts if every online endpoint is offline.
 */
@Singleton
class LyricsTranslator
    @Inject
    constructor(
        okHttpClient: OkHttpClient,
    ) {
        private val http =
            okHttpClient
                .newBuilder()
                .connectTimeout(CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                .readTimeout(READ_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                .callTimeout(REQUEST_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                .build()
        private val json = Json { ignoreUnknownKeys = true }

        /** Per-endpoint rate-limit cooldown deadlines (epoch ms) so 429'd endpoints are skipped immediately. */
        private val cooldownUntilMs = ConcurrentHashMap<String, Long>()

        /**
         * Result of enriching lyrics: [lyrics] is the updated model, and [fromOnline] is false only when
         * pronunciation fell back to offline ICU transliteration (so callers can keep trying online later).
         */
        data class EnrichedResult(
            val lyrics: Lyrics,
            val fromOnline: Boolean = true,
        )

        /** [lyrics] with translations (when [translate]) and pronunciations (when [pronounce]) filled in. */
        suspend fun enrich(
            lyrics: Lyrics,
            translate: Boolean,
            pronounce: Boolean,
            targetLanguage: String,
        ): Lyrics =
            withContext(Dispatchers.IO) {
                val texts = extractTexts(lyrics)
                val oldTranslations = extractTranslations(lyrics, texts.size)
                val oldPronunciations = extractPronunciations(lyrics, texts.size)
                val (translations, pronunciations) =
                    coroutineScope {
                        val tDeferred =
                            async {
                                if (translate) translations(texts, oldTranslations, targetLanguage) else oldTranslations
                            }
                        val pDeferred =
                            async {
                                if (pronounce) pronunciations(texts, oldPronunciations).first else oldPronunciations
                            }
                        tDeferred.await() to pDeferred.await()
                    }
                applyExtras(lyrics, translations, pronunciations)
            }

        /**
         * Enriches [lyrics] with translations and pronunciations running in parallel, emitting an updated
         * [EnrichedResult] as soon as either finishes so the UI updates immediately without waiting for both.
         */
        fun enrichProgressively(
            lyrics: Lyrics,
            translate: Boolean,
            pronounce: Boolean,
            targetLanguage: String,
        ): Flow<EnrichedResult> =
            channelFlow {
                val startedAt = System.currentTimeMillis()
                val texts = extractTexts(lyrics)
                var currentTranslations = extractTranslations(lyrics, texts.size)
                var currentPronunciations = extractPronunciations(lyrics, texts.size)
                var allOnline = true
                val mergeLock = Mutex()

                coroutineScope {
                    if (translate) {
                        launch(Dispatchers.IO) {
                            val updated = translations(texts, currentTranslations, targetLanguage)
                            mergeLock.withLock {
                                currentTranslations = updated
                                send(
                                    EnrichedResult(
                                        lyrics = applyExtras(lyrics, currentTranslations, currentPronunciations),
                                        fromOnline = allOnline,
                                    ),
                                )
                            }
                        }
                    }
                    if (pronounce) {
                        launch(Dispatchers.IO) {
                            val (updated, online) = pronunciations(texts, currentPronunciations)
                            mergeLock.withLock {
                                currentPronunciations = updated
                                if (!online) allOnline = false
                                send(
                                    EnrichedResult(
                                        lyrics = applyExtras(lyrics, currentTranslations, currentPronunciations),
                                        fromOnline = allOnline,
                                    ),
                                )
                            }
                        }
                    }
                }
                logPerf(
                    "ENRICH_DONE lines=${texts.size} translate=$translate pronounce=$pronounce " +
                        "online=$allOnline elapsedMs=${System.currentTimeMillis() - startedAt}",
                )
            }

        private suspend fun translations(
            texts: List<String>,
            existing: List<String?>,
            target: String,
        ): List<String?> = fill(texts, existing) { translateBatch(it, target) }

        /** Returns `(pronunciations, cameFromOnline)`. Falls back to on-device ICU if every online endpoint fails. */
        private suspend fun pronunciations(
            texts: List<String>,
            existing: List<String?>,
        ): Pair<List<String?>, Boolean> {
            val online = fill(texts, existing, ::needsPronunciation, ::romanizeBatch)
            val stillMissing =
                texts.indices.filter {
                    online.getOrNull(it) == null && texts[it].isNotBlank() && needsPronunciation(texts[it])
                }
            if (stillMissing.isEmpty()) return online to true
            val fallback = online.toMutableList()
            var filledAnyOffline = false
            for (index in stillMissing) {
                val transliterated = offlineTransliterate(texts[index]) ?: continue
                if (!sameText(transliterated, texts[index])) {
                    fallback[index] = transliterated
                    filledAnyOffline = true
                }
            }
            return fallback to !filledAnyOffline
        }

        /**
         * [existing] with the gaps filled for lines that want one ([wanted]). "" marks "nothing to show" (same as
         * the line, or no letters), so it isn't asked for again.
         */
        private suspend fun fill(
            texts: List<String>,
            existing: List<String?>,
            wanted: (String) -> Boolean = { it.any(Char::isLetter) },
            fetch: suspend (List<String>) -> List<String?>,
        ): List<String?> {
            val missing = texts.indices.filter { existing.getOrNull(it) == null && texts[it].isNotBlank() }
            if (missing.isEmpty()) return existing
            val result = existing.toMutableList()
            val toAsk = missing.filter { wanted(texts[it]) }
            missing.filterNot { wanted(texts[it]) }.forEach { result[it] = "" }
            if (toAsk.isEmpty()) return result
            val chunks = chunked(toAsk, texts)
            val chunkAnswers =
                if (chunks.size == 1) {
                    listOf(fetch(chunks[0].map { texts[it] }))
                } else {
                    coroutineScope {
                        chunks.map { chunk -> async { fetch(chunk.map { texts[it] }) } }.map { it.await() }
                    }
                }
            chunks.forEachIndexed { chunkIdx, chunk ->
                val answers = chunkAnswers[chunkIdx]
                chunk.forEachIndexed { n, index ->
                    val answer = answers.getOrNull(n)?.trim()?.takeIf { it.isNotEmpty() } ?: return@forEachIndexed
                    result[index] = if (sameText(answer, texts[index])) "" else answer
                }
            }
            return result
        }

        /**
         * Translations of [lines], in order (null where one couldn't be had).
         * If Google merges/splits a line in a batch, recursively halves the batch in parallel instead of firing
         * dozens of sequential single-line requests (which trigger HTTP 429).
         */
        private suspend fun translateBatch(
            lines: List<String>,
            target: String,
            depth: Int = 0,
        ): List<String?> {
            if (lines.isEmpty()) return emptyList()
            val joined = lines.joinToString("\n")
            val rawText = requestTranslationText(joined, target) ?: return List(lines.size) { null }
            val translated = rawText.split('\n').map { it.trim() }
            if (translated.size == lines.size) return translated
            // Trim trailing empty line if Google appended an extra newline.
            val trimmed =
                if (translated.size == lines.size + 1 && translated.last().isEmpty()) {
                    translated.dropLast(1)
                } else {
                    null
                }
            if (trimmed != null) return trimmed
            if (lines.size == 1) return listOf(rawText.replace('\n', ' ').trim().takeIf { it.isNotEmpty() })
            if (depth >= MAX_SPLIT_DEPTH) {
                // Best-effort prefix alignment if deeply nested, avoiding single-line 429 floods.
                return List(lines.size) { i -> translated.getOrNull(i)?.takeIf { it.isNotEmpty() } }
            }
            val mid = lines.size / 2
            return coroutineScope {
                val left = async { translateBatch(lines.subList(0, mid), target, depth + 1) }
                val right = async { translateBatch(lines.subList(mid, lines.size), target, depth + 1) }
                left.await() + right.await()
            }
        }

        /**
         * Pronunciations of [lines]: sent joined by " ¦ " (Google keeps that mark), then split back apart.
         * Uses recursive batch halving on mismatch rather than sequential single-line calls.
         */
        private suspend fun romanizeBatch(
            lines: List<String>,
            depth: Int = 0,
        ): List<String?> {
            if (lines.isEmpty()) return emptyList()
            val query = if (lines.size == 1) lines[0] else lines.joinToString(SEPARATOR)
            val answer = requestSingleSegments(query, "en", "rm") ?: return List(lines.size) { null }
            val romanized = romanizedText(answer)
            if (lines.size == 1) {
                return listOf(romanized?.trim()?.takeIf { it.isNotEmpty() })
            }
            val parts = splitRomanized(romanized, lines)
            if (parts != null) return parts
            if (depth >= MAX_SPLIT_DEPTH) {
                return List(lines.size) { null }
            }
            val mid = lines.size / 2
            return coroutineScope {
                val left = async { romanizeBatch(lines.subList(0, mid), depth + 1) }
                val right = async { romanizeBatch(lines.subList(mid, lines.size), depth + 1) }
                left.await() + right.await()
            }
        }

        /** Requests translated text for [text] across `translate_a/single` endpoints and `clients5/translate_a/t`. */
        private suspend fun requestTranslationText(
            text: String,
            target: String,
        ): String? {
            requestSingleSegments(text, target, "t")?.let { segments ->
                val joined = segments.mapNotNull { segmentPart(it, 0) }.joinToString("")
                if (joined.isNotBlank()) return joined
            }
            return requestClients5Translation(text, target)
        }

        /**
         * Calls Google Translate `translate_a/single`, rotating across healthy endpoints (`client=at` on
         * googleapis, `client=at` on google.com, `client=gtx` on googleapis) and cooling down any 429'd host.
         */
        private suspend fun requestSingleSegments(
            text: String,
            target: String,
            kind: String,
        ): JsonArray? {
            val now = System.currentTimeMillis()
            val candidates =
                SINGLE_ENDPOINTS.sortedBy { ep ->
                    val blockedUntil = cooldownUntilMs[ep.id] ?: 0L
                    if (blockedUntil > now) 1 else 0
                }
            for (ep in candidates) {
                val raw = executePost(ep.id, ep.url(target, kind), ep.userAgent, text) ?: continue
                val segments = parseSingleSegments(raw)
                if (segments != null) return segments
            }
            // One brief retry on the primary endpoint for transient network blips.
            delay(TRANSIENT_RETRY_DELAY_MS)
            val fallbackEp = candidates.first()
            val retryRaw = executePost(fallbackEp.id, fallbackEp.url(target, kind), fallbackEp.userAgent, text)
            return retryRaw?.let(::parseSingleSegments)
        }

        /** Independent `clients5` fallback for translations when `translate_a/single` fails. */
        private fun requestClients5Translation(
            text: String,
            target: String,
        ): String? {
            val url = "$CLIENTS5_ENDPOINT?client=dict-chrome-ex&sl=auto&tl=$target"
            val raw = executePost("clients5", url, BROWSER_USER_AGENT, text) ?: return null
            return parseClients5(raw)
        }

        private fun executePost(
            endpointId: String,
            url: String,
            userAgent: String,
            text: String,
        ): String? =
            runCatching {
                val body = FormBody.Builder().add("q", text).build()
                val request =
                    Request.Builder()
                        .url(url)
                        .header("User-Agent", userAgent)
                        .post(body)
                        .build()
                http.newCall(request).execute().use { response ->
                    when {
                        response.isSuccessful -> {
                            cooldownUntilMs.remove(endpointId)
                            response.body?.string()
                        }
                        response.code == HTTP_TOO_MANY_REQUESTS -> {
                            cooldownUntilMs[endpointId] = System.currentTimeMillis() + RATE_LIMIT_COOLDOWN_MS
                            logPerf("TRANSLATE_429 endpoint=$endpointId")
                            null
                        }
                        else -> {
                            logPerf("TRANSLATE_HTTP_ERR endpoint=$endpointId code=${response.code}")
                            null
                        }
                    }
                }
            }.onFailure { err ->
                logPerf("TRANSLATE_NET_ERR endpoint=$endpointId err=${err.javaClass.simpleName}")
            }.getOrNull()

        private fun parseSingleSegments(raw: String): JsonArray? =
            runCatching {
                (json.parseToJsonElement(raw) as? JsonArray)?.getOrNull(0) as? JsonArray
            }.getOrNull()

        /**
         * `clients5.google.com/translate_a/t` returns either `[["translated text", "ja"]]` or `["translated text"]`.
         */
        internal fun parseClients5(raw: String): String? =
            runCatching {
                val root = json.parseToJsonElement(raw) as? JsonArray ?: return@runCatching null
                val first = root.getOrNull(0) ?: return@runCatching null
                when (first) {
                    is JsonArray -> (first.getOrNull(0) as? JsonPrimitive)?.contentOrNull
                    is JsonPrimitive -> first.contentOrNull
                    else -> null
                }?.takeIf { it.isNotBlank() }
            }.getOrNull()

        private data class SingleEndpoint(
            val id: String,
            val baseUrl: String,
            val client: String,
            val userAgent: String,
        ) {
            fun url(
                target: String,
                kind: String,
            ): String = "$baseUrl?client=$client&sl=auto&tl=$target&dt=$kind"
        }

        private companion object {
            const val CONNECT_TIMEOUT_MS = 5_000L
            const val READ_TIMEOUT_MS = 8_000L
            const val REQUEST_TIMEOUT_MS = 9_000L
            const val MAX_SPLIT_DEPTH = 4
            const val HTTP_TOO_MANY_REQUESTS = 429
            const val RATE_LIMIT_COOLDOWN_MS = 10 * 60 * 1_000L
            const val TRANSIENT_RETRY_DELAY_MS = 400L
            const val SEPARATOR = " ¦ "
            const val ANDROID_TRANSLATE_UA =
                "AndroidTranslate/5.3.0.RC02.130475354-53000263 5.1 phone TRANSLATE_OPM5_TEST_1"
            const val BROWSER_USER_AGENT = "Mozilla/5.0"
            const val CLIENTS5_ENDPOINT = "https://clients5.google.com/translate_a/t"
            const val PERF_TAG = "CliBeatsPerf"

            val SINGLE_ENDPOINTS =
                listOf(
                    SingleEndpoint(
                        id = "googleapis_at",
                        baseUrl = "https://translate.googleapis.com/translate_a/single",
                        client = "at",
                        userAgent = ANDROID_TRANSLATE_UA,
                    ),
                    SingleEndpoint(
                        id = "google_at",
                        baseUrl = "https://translate.google.com/translate_a/single",
                        client = "at",
                        userAgent = ANDROID_TRANSLATE_UA,
                    ),
                    SingleEndpoint(
                        id = "googleapis_gtx",
                        baseUrl = "https://translate.googleapis.com/translate_a/single",
                        client = "gtx",
                        userAgent = BROWSER_USER_AGENT,
                    ),
                )

            fun logPerf(message: String) {
                runCatching { Log.i(PERF_TAG, message) }
            }
        }
    }

private const val CHUNK_CHARS = 1_800

private fun extractTexts(lyrics: Lyrics): List<String> =
    when (lyrics) {
        is Lyrics.Synced -> lyrics.lines.map { it.text }
        is Lyrics.Plain -> lyrics.text.lines()
    }

private fun extractTranslations(
    lyrics: Lyrics,
    size: Int,
): List<String?> =
    when (lyrics) {
        is Lyrics.Synced -> lyrics.lines.map { it.translation }
        is Lyrics.Plain -> padded(lyrics.translations, size)
    }

private fun extractPronunciations(
    lyrics: Lyrics,
    size: Int,
): List<String?> =
    when (lyrics) {
        is Lyrics.Synced -> lyrics.lines.map { it.pronunciation }
        is Lyrics.Plain -> padded(lyrics.pronunciations, size)
    }

private fun padded(
    list: List<String?>,
    size: Int,
): List<String?> = List(size) { list.getOrNull(it) }

private fun applyExtras(
    lyrics: Lyrics,
    translations: List<String?>,
    pronunciations: List<String?>,
): Lyrics =
    when (lyrics) {
        is Lyrics.Synced ->
            lyrics.copy(
                lines =
                    lyrics.lines.mapIndexed { i, line ->
                        line.copy(translation = translations[i], pronunciation = pronunciations[i])
                    },
            )
        is Lyrics.Plain -> lyrics.copy(translations = translations, pronunciations = pronunciations)
    }

private fun chunked(
    indexes: List<Int>,
    texts: List<String>,
): List<List<Int>> {
    val chunks = mutableListOf<MutableList<Int>>()
    var size = 0
    for (i in indexes) {
        if (chunks.isEmpty() || size + texts[i].length > CHUNK_CHARS) {
            chunks += mutableListOf<Int>()
            size = 0
        }
        chunks.last() += i
        size += texts[i].length + 3
    }
    return chunks
}

private fun splitRomanized(
    romanized: String?,
    lines: List<String>,
): List<String>? {
    if (romanized.isNullOrBlank()) return null
    val byBrokenBar = romanized.split('¦').map { it.trim() }
    if (byBrokenBar.size == lines.size) return byBrokenBar
    // Some Google backends normalize '¦' to '|' or fullwidth '｜'; accept when input doesn't contain them.
    if (lines.none { '|' in it || '｜' in it }) {
        val byPipe = romanized.split('|', '｜').map { it.trim() }
        if (byPipe.size == lines.size) return byPipe
    }
    val byNewline = romanized.split('\n').map { it.trim() }.filter { it.isNotEmpty() }
    if (byNewline.size == lines.size) return byNewline
    return null
}

private fun romanizedText(segments: JsonArray): String? {
    val joined = segments.mapNotNull { segmentPart(it, 3) }.joinToString("")
    return joined.takeIf { it.isNotBlank() }
}

/** True for lines with letters outside the Latin alphabet (Japanese, Hindi, Korean, Kannada, Cyrillic…). */
internal fun needsPronunciation(text: String): Boolean =
    text.any { ch ->
        ch.isLetter() && Character.UnicodeScript.of(ch.code) !in LATIN_SCRIPTS
    }

/** Same words, ignoring case, spaces and punctuation. */
internal fun sameText(
    a: String,
    b: String,
): Boolean {
    fun key(s: String) = s.lowercase().filter(Char::isLetterOrDigit)
    return key(a) == key(b)
}

private val icuTransliterator: Any? by lazy {
    runCatching {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            null
        } else {
            android.icu.text.Transliterator.getInstance("Any-Latin; Latin-ASCII")
        }
    }.getOrNull()
}

/**
 * Offline on-device romanization using Android's ICU [android.icu.text.Transliterator] (API 29+).
 * Used only when every online endpoint is unreachable, and never overwrites Room cache so online Kanji
 * romanization always upgrades it once back online.
 */
internal fun offlineTransliterate(text: String): String? =
    runCatching {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        val transliterator = icuTransliterator as? android.icu.text.Transliterator ?: return null
        transliterator.transliterate(text)?.trim()?.takeIf { it.isNotEmpty() }
    }.getOrNull()

private val LATIN_SCRIPTS = setOf(Character.UnicodeScript.LATIN, Character.UnicodeScript.COMMON)

/** Item [index] of one answer segment (`[translated, original, …, romanized]`), as text. */
private fun segmentPart(
    segment: kotlinx.serialization.json.JsonElement,
    index: Int,
): String? {
    val item = (segment as? JsonArray)?.getOrNull(index) ?: return null
    return runCatching { item.jsonPrimitive.contentOrNull }.getOrNull()
}
