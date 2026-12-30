@file:Suppress("ReturnCount", "MaxLineLength", "MagicNumber")

package com.clibeats.data.provider.youtube

import com.clibeats.domain.model.MEDIUM_MAX_BPS
import com.clibeats.domain.model.StreamTier
import com.clibeats.util.DiagnosticLogger
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.URI
import java.net.URLDecoder

data class ExtractedStreamInfo(
    val url: String,
    val host: String,
    val itag: Int,
    val mimeType: String,
    val bitrate: Int,
    val expiresAtMs: Long,
    val userAgent: String? = null,
    val clientId: String? = null,
)

object StreamUrlDeobfuscator {
    /**
     * Picks the best playable audio format from a player response and returns its direct URL.
     *
     * YouTube splits audio across `adaptiveFormats` (and sometimes `formats`); only the first
     * array used to be read, so responses with the audio in `formats` failed even though a
     * playable stream was present. Formats that only carry `signatureCipher` are skipped: their
     * signature must be deobfuscated by the player JS, and pretending to do that produced URLs
     * that always failed with 403 at playback time.
     */
    fun extractAudioStream(
        streamingData: JsonElement,
        traceId: String,
        tier: StreamTier = StreamTier.HIGH,
        preferMp4Container: Boolean = false,
    ): ExtractedStreamInfo? {
        val obj = runCatching { streamingData.jsonObject }.getOrNull() ?: return null
        val formats =
            (obj["adaptiveFormats"] as? JsonArray).orEmpty() +
                (obj["formats"] as? JsonArray).orEmpty()
        val audio =
            formats.filter { format ->
                format.stringField("mimeType").startsWith("audio/")
            }
        if (audio.isEmpty()) {
            DiagnosticLogger.logError(traceId, "STREAM_RESOLUTION_FAILED", "No audio formats in streamingData")
            return null
        }
        val mp4First =
            compareByDescending<JsonElement> { it.stringField("mimeType").contains("mp4", ignoreCase = true) }
        val bitrateComparator =
            when (tier) {
                StreamTier.HIGH ->
                    if (preferMp4Container) {
                        mp4First.thenByDescending { it.bitrateOrZero() }
                    } else {
                        compareByDescending<JsonElement> { it.bitrateOrZero() }.then(mp4First)
                    }
                // Low: lowest known bitrate, unknown bitrates last.
                StreamTier.LOW ->
                    compareBy<JsonElement> { if (it.bitrateOrZero() <= 0) 1 else 0 }
                        .thenBy { it.bitrateOrZero() }
                        .then(mp4First)
                // Medium: the best stream up to MEDIUM_MAX_BPS, then the smallest above it, unknown last.
                StreamTier.MEDIUM ->
                    compareBy<JsonElement> { mediumRank(it.bitrateOrZero()) }
                        .thenBy { mediumOrder(it.bitrateOrZero()) }
                        .then(mp4First)
            }
        audio.sortedWith(bitrateComparator).forEach { format ->
            deobfuscateStreamUrl(format, traceId)?.let { return it }
        }
        return null
    }

    /**
     * Suspend variant of [extractAudioStream] that can deobfuscate `signatureCipher` formats and
     * `n` throttling parameters via [deobfuscate] (backed by NewPipe's player JS evaluator) and
     * optionally append `&pot=` for web clients.
     */
    @Suppress("LongParameterList")
    suspend fun extractAudioStreamWithDeobfuscator(
        streamingData: JsonElement,
        traceId: String,
        tier: StreamTier = StreamTier.HIGH,
        preferMp4Container: Boolean = false,
        poToken: String? = null,
        deobfuscate: suspend (rawUrl: String?, signatureCipher: String?) -> String?,
    ): ExtractedStreamInfo? {
        val sorted = sortedAudioFormats(streamingData, traceId, tier, preferMp4Container) ?: return null
        return sorted.firstNotNullOfOrNull { format ->
            resolveFormatCandidate(format, poToken, deobfuscate)
        }
    }

    private suspend fun resolveFormatCandidate(
        format: JsonElement,
        poToken: String?,
        deobfuscate: suspend (rawUrl: String?, signatureCipher: String?) -> String?,
    ): ExtractedStreamInfo? {
        val obj = runCatching { format.jsonObject }.getOrNull() ?: return null
        val itag = obj["itag"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 0
        val mimeType = obj["mimeType"]?.jsonPrimitive?.contentOrNull ?: "audio/unknown"
        val bitrate = format.averageBitrateOrZero()
        val rawUrl = obj["url"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
        val cipher =
            obj["signatureCipher"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                ?: obj["cipher"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
        if (rawUrl == null && cipher == null) return null
        val resolved = deobfuscate(rawUrl, cipher)?.takeIf { it.isNotBlank() } ?: return null
        val finalUrl = appendPoTokenParam(resolved, poToken)
        return buildExtractedStreamInfo(finalUrl, itag, mimeType, bitrate)
    }

    private fun sortedAudioFormats(
        streamingData: JsonElement,
        traceId: String,
        tier: StreamTier,
        preferMp4Container: Boolean,
    ): List<JsonElement>? {
        val obj = runCatching { streamingData.jsonObject }.getOrNull() ?: return null
        val formats =
            (obj["adaptiveFormats"] as? JsonArray).orEmpty() +
                (obj["formats"] as? JsonArray).orEmpty()
        val audio = formats.filter { it.stringField("mimeType").startsWith("audio/") }
        if (audio.isEmpty()) {
            DiagnosticLogger.logError(traceId, "STREAM_RESOLUTION_FAILED", "No audio formats in streamingData")
            return null
        }
        val mp4First =
            compareByDescending<JsonElement> { it.stringField("mimeType").contains("mp4", ignoreCase = true) }
        val bitrateComparator =
            when (tier) {
                StreamTier.HIGH ->
                    if (preferMp4Container) {
                        mp4First.thenByDescending { it.bitrateOrZero() }
                    } else {
                        compareByDescending<JsonElement> { it.bitrateOrZero() }.then(mp4First)
                    }
                StreamTier.LOW ->
                    compareBy<JsonElement> { if (it.bitrateOrZero() <= 0) 1 else 0 }
                        .thenBy { it.bitrateOrZero() }
                        .then(mp4First)
                StreamTier.MEDIUM ->
                    compareBy<JsonElement> { mediumRank(it.bitrateOrZero()) }
                        .thenBy { mediumOrder(it.bitrateOrZero()) }
                        .then(mp4First)
            }
        return audio.sortedWith(bitrateComparator)
    }

    fun deobfuscateStreamUrl(
        format: JsonElement,
        traceId: String,
    ): ExtractedStreamInfo? {
        val obj = runCatching { format.jsonObject }.getOrNull() ?: return null
        val itag = obj["itag"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 0
        val mimeType = obj["mimeType"]?.jsonPrimitive?.contentOrNull ?: "audio/unknown"
        val bitrate = format.averageBitrateOrZero()

        val rawUrl = obj["url"]?.jsonPrimitive?.contentOrNull
        if (rawUrl.isNullOrBlank()) {
            val hasCipher =
                !obj["cipher"]?.jsonPrimitive?.contentOrNull.isNullOrBlank() ||
                    !obj["signatureCipher"]?.jsonPrimitive?.contentOrNull.isNullOrBlank()
            val reason =
                if (hasCipher) {
                    "Signature-ciphered format (itag $itag) is not supported"
                } else {
                    "Empty stream URL in format"
                }
            DiagnosticLogger.logError(traceId, "STREAM_RESOLUTION_FAILED", reason)
            return null
        }

        val uri = runCatching { URI.create(rawUrl) }.getOrNull()
        val host = uri?.host ?: "googlevideo.com"
        val expireParam = extractQueryParam(rawUrl, "expire")?.toLongOrNull()
        val expiresAtMs =
            if (expireParam != null) {
                expireParam * 1000L
            } else {
                System.currentTimeMillis() + 4 * 3600 * 1000L
            }

        return ExtractedStreamInfo(
            url = rawUrl,
            host = host,
            itag = itag,
            mimeType = mimeType,
            bitrate = bitrate,
            expiresAtMs = expiresAtMs,
        )
    }

    private fun JsonElement.stringField(name: String): String =
        runCatching { jsonObject[name]?.jsonPrimitive?.contentOrNull }.getOrNull().orEmpty()

    private fun JsonElement.bitrateOrZero(): Int =
        averageBitrateOrZero().takeIf { it > 0 }
            ?: (stringField("bitrate").toIntOrNull() ?: 0)

    private fun JsonElement.averageBitrateOrZero(): Int {
        stringField("averageBitrate").toIntOrNull()?.takeIf { it > 0 }?.let { return it }
        val length = stringField("contentLength").toLongOrNull()?.takeIf { it > 0 } ?: return 0
        val duration = stringField("approxDurationMs").toLongOrNull()?.takeIf { it > 0 } ?: return 0
        return averageAudioBitrate(length, duration)
    }

    private fun extractQueryParam(
        url: String,
        paramName: String,
    ): String? = extractUrlQueryParam(url, paramName)
}

private fun appendPoTokenParam(
    url: String,
    poToken: String?,
): String {
    val clean = poToken?.trim()?.takeIf { it.isNotEmpty() } ?: return url
    if ("&pot=" in url || "?pot=" in url) return url
    val separator = if ('?' in url) '&' else '?'
    return "$url${separator}pot=$clean"
}

private fun buildExtractedStreamInfo(
    url: String,
    itag: Int,
    mimeType: String,
    bitrate: Int,
): ExtractedStreamInfo {
    val uri = runCatching { URI.create(url) }.getOrNull()
    val host = uri?.host ?: "googlevideo.com"
    val expireParam = extractUrlQueryParam(url, "expire")?.toLongOrNull()
    val expiresAtMs =
        if (expireParam != null) {
            expireParam * 1000L
        } else {
            System.currentTimeMillis() + 4 * 3600 * 1000L
        }
    return ExtractedStreamInfo(
        url = url,
        host = host,
        itag = itag,
        mimeType = mimeType,
        bitrate = bitrate,
        expiresAtMs = expiresAtMs,
    )
}

private fun extractUrlQueryParam(
    url: String,
    paramName: String,
): String? {
    val query = url.substringAfter("?", "")
    if (query.isBlank()) return null
    return query.split("&")
        .map { it.split("=", limit = 2) }
        .firstOrNull { it.firstOrNull() == paramName }
        ?.getOrNull(1)
        ?.let { runCatching { URLDecoder.decode(it, "UTF-8") }.getOrDefault(it) }
}

internal fun averageAudioBitrate(
    contentLength: Long,
    durationMs: Long,
): Int = if (contentLength > 0 && durationMs > 0) (contentLength * 8_000 / durationMs).toInt() else 0

/** Medium order: streams within the cap first, then bigger ones, then unknown bitrates. */
private fun mediumRank(bitrate: Int): Int =
    when {
        bitrate <= 0 -> 2
        bitrate <= MEDIUM_MAX_BPS -> 0
        else -> 1
    }

/** Within the cap the biggest first; above it the smallest first. */
private fun mediumOrder(bitrate: Int): Int = if (bitrate <= MEDIUM_MAX_BPS) -bitrate else bitrate
