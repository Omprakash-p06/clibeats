@file:Suppress("ForbiddenImport", "MaxLineLength", "ReturnCount", "CyclomaticComplexMethod")

package com.clibeats.data.provider.youtube

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.util.Locale

/**
 * Matches the exact HTTP headers and byte-range cap that `googlevideo.com` expects for a stream
 * URL based on the `c=` and `cver=` parameters baked into the URL.
 *
 * `googlevideo.com` validates that the media fetch carries the same client identity that minted
 * the URL: native app clients (`VISIONOS`, `IOS`, `ANDROID_VR`, `ANDROID_MUSIC`, `ANDROID`) must
 * NOT send browser `Origin`/`Referer` headers, while web clients (`WEB_REMIX`, `WEB`, `TVHTML5`)
 * must carry them.
 */
object YouTubeMediaHeaders {
    private const val MUSIC_ORIGIN = "https://music.youtube.com"
    private const val YOUTUBE_ORIGIN = "https://www.youtube.com"

    const val WEB_USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/141.0.0.0 Safari/537.36"

    const val VISIONOS_LEGACY_USER_AGENT =
        "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 " +
            "(KHTML, like Gecko) Version/17.0 Safari/605.1.15"

    private const val IOS_21_29_UA =
        "com.google.ios.youtube/21.29.1 (iPhone16,2; U; CPU iOS 18_5 like Mac OS X;)"
    private const val IOS_21_26_UA =
        "com.google.ios.youtube/21.26.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)"
    private const val IOS_20_10_UA =
        "com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)"

    private const val ANDROID_UA =
        "com.google.android.youtube/21.26.364 " +
            "(Linux; U; Android 15; en_US; Pixel 9 Pro; Build/AP4A.250205.002; Cronet/132.0.6834.79) gzip"

    private const val ANDROID_MUSIC_UA =
        "com.google.android.apps.youtube.music/8.39.42 " +
            "(Linux; U; Android 15; en_US; Pixel 9 Pro; Build/AP4A.250205.002) gzip"

    private const val ANDROID_VR_1_65_UA =
        "com.google.android.apps.youtube.vr.oculus/1.65.10 " +
            "(Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip"

    private const val ANDROID_VR_1_43_UA =
        "com.google.android.apps.youtube.vr.oculus/1.43.32 " +
            "(Linux; U; Android 12; en_US; Quest 3; Build/SQ3A.220605.009.A1; Cronet/107.0.5284.2)"

    private const val TVHTML5_UA =
        "Mozilla/5.0(SMART-TV; Linux; Tizen 4.0.0.2) AppleWebkit/605.1.15 " +
            "(KHTML, like Gecko) SamsungBrowser/9.2 TV Safari/605.1.15"

    const val STANDARD_RANGE_BYTES = 1_048_576L // 1 MiB
    const val NARROW_RANGE_BYTES = 524_288L // 512 KiB

    data class ClientIdentity(
        val clientName: String,
        val userAgent: String,
        val origin: String? = null,
    ) {
        fun mediaHeaders(): Map<String, String> =
            buildMap {
                put("User-Agent", userAgent)
                origin?.let {
                    put("Origin", it)
                    put("Referer", "$it/")
                }
            }
    }

    fun identityFor(
        url: String,
        preferredUserAgent: String? = null,
    ): ClientIdentity {
        val parsed = url.toHttpUrlOrNull()
        val name = parsed?.queryParameter("c")?.uppercase(Locale.ROOT)
        val version = parsed?.queryParameter("cver")
        return when {
            name == "VISIONOS" -> {
                val ua =
                    when {
                        !preferredUserAgent.isNullOrBlank() -> preferredUserAgent
                        version == "0.1" -> VISIONOS_LEGACY_USER_AGENT
                        else -> VisionOsStreamResolver.currentUserAgent()
                    }
                ClientIdentity("VISIONOS", ua)
            }
            name?.startsWith("IOS") == true -> {
                val ua =
                    when {
                        !preferredUserAgent.isNullOrBlank() -> preferredUserAgent
                        version == "21.29.1" -> IOS_21_29_UA
                        version == "20.10.4" -> IOS_20_10_UA
                        else -> IOS_21_26_UA
                    }
                ClientIdentity("IOS", ua)
            }
            name == "ANDROID_VR" -> {
                val ua =
                    when {
                        !preferredUserAgent.isNullOrBlank() -> preferredUserAgent
                        version == "1.43.32" -> ANDROID_VR_1_43_UA
                        else -> ANDROID_VR_1_65_UA
                    }
                ClientIdentity("ANDROID_VR", ua)
            }
            name == "ANDROID_MUSIC" -> ClientIdentity("ANDROID_MUSIC", preferredUserAgent ?: ANDROID_MUSIC_UA)
            name?.startsWith("ANDROID") == true -> ClientIdentity("ANDROID", preferredUserAgent ?: ANDROID_UA)
            name?.startsWith("TVHTML5") == true ->
                ClientIdentity(name, preferredUserAgent ?: TVHTML5_UA, origin = YOUTUBE_ORIGIN)
            name == "WEB_REMIX" ->
                ClientIdentity("WEB_REMIX", preferredUserAgent ?: WEB_USER_AGENT, origin = MUSIC_ORIGIN)
            name?.startsWith("WEB") == true || name == "MWEB" ->
                ClientIdentity(name, preferredUserAgent ?: WEB_USER_AGENT, origin = YOUTUBE_ORIGIN)
            else -> ClientIdentity(name ?: "UNKNOWN", preferredUserAgent ?: VisionOsStreamResolver.currentUserAgent())
        }
    }

    fun headersFor(
        url: String,
        preferredUserAgent: String? = null,
    ): Map<String, String> = identityFor(url, preferredUserAgent).mediaHeaders()

    fun userAgentFor(
        url: String,
        preferredUserAgent: String? = null,
    ): String = identityFor(url, preferredUserAgent).userAgent

    /** Largest single byte-range googlevideo reliably serves without throttling or 403 for [url]'s client. */
    fun rangeBytesFor(url: String): Long {
        val parsed = url.toHttpUrlOrNull() ?: return STANDARD_RANGE_BYTES
        if (!parsed.host.lowercase(Locale.ROOT).endsWith("googlevideo.com")) return Long.MAX_VALUE
        val name = parsed.queryParameter("c")?.uppercase(Locale.ROOT)
        return if (name == "ANDROID_VR" || name?.startsWith("TVHTML5_SIMPLY") == true) {
            NARROW_RANGE_BYTES
        } else {
            STANDARD_RANGE_BYTES
        }
    }
}
