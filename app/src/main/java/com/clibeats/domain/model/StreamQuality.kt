package com.clibeats.domain.model

/** The stream picked for a song: best, a middle bitrate (about 128 kbps), or the smallest. */
enum class StreamTier { HIGH, MEDIUM, LOW }

/** Settings → Streaming quality, chosen separately for Wi-Fi (High default) and mobile data (High default). */
enum class StreamQualityChoice(
    val label: String,
) {
    /** Follows the connection: high on a fast one, medium or low as it slows or with Data Saver on. */
    AUTO("Auto"),
    HIGH("High"),
    LOW("Low"),
    ;

    companion object {
        fun fromStored(name: String?): StreamQualityChoice? = entries.firstOrNull { it.name == name }
    }
}

/**
 * The tier to stream at: the Wi-Fi choice on Wi-Fi (or any unmetered network), the mobile one otherwise.
 * High and Low are followed whatever the speed; Auto uses real observed download throughput when available
 * (falling back to conservative capping against Android's reported link speed, which often overstates
 * real throughput on congested Wi-Fi/cellular links) and always respects Data Saver on metered networks.
 */
@Suppress("LongParameterList")
fun streamTierFor(
    unmetered: Boolean,
    wifi: StreamQualityChoice,
    mobile: StreamQualityChoice,
    dataSaver: Boolean,
    downstreamKbps: Int?,
    observedThroughputKbps: Int? = null,
): StreamTier {
    val setting = if (unmetered) wifi else mobile
    val effectiveKbps =
        when {
            observedThroughputKbps != null && observedThroughputKbps > 0 -> observedThroughputKbps
            else -> downstreamKbps
        }
    return when {
        setting == StreamQualityChoice.HIGH -> StreamTier.HIGH
        setting == StreamQualityChoice.LOW -> StreamTier.LOW
        dataSaver && !unmetered -> StreamTier.LOW
        effectiveKbps == null || effectiveKbps <= 0 -> StreamTier.MEDIUM
        effectiveKbps >= AUTO_HIGH_KBPS -> StreamTier.HIGH
        effectiveKbps >= AUTO_MEDIUM_KBPS -> StreamTier.MEDIUM
        else -> StreamTier.LOW
    }
}

/** Auto streams high from this connection speed (kbps) up... */
const val AUTO_HIGH_KBPS = 5_000

/** ...medium from this one, and low below it. */
const val AUTO_MEDIUM_KBPS = 1_000

/** The most a medium stream may be (bits per second): YouTube's 128k AAC and 70k Opus fit, 160k Opus doesn't. */
const val MEDIUM_MAX_BPS = 140_000
