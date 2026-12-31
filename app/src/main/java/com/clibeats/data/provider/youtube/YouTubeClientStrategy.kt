@file:Suppress("MaxLineLength")

package com.clibeats.data.provider.youtube

data class YouTubeClientConfig(
    val name: String,
    val clientName: String,
    val clientVersion: String,
    val userAgent: String,
    val osName: String = "Android",
    val osVersion: String = "11",
    val deviceModel: String = "CliBeats",
    val requiresSignatureTimestamp: Boolean = false,
    val usesPoToken: Boolean = false,
    val supportsAuth: Boolean = false,
)

object YouTubeClientStrategy {
    val WEB_REMIX =
        YouTubeClientConfig(
            name = "WEB_REMIX",
            clientName = "WEB_REMIX",
            clientVersion = "1.20261213.16.00",
            userAgent = YouTubeMediaHeaders.WEB_USER_AGENT,
            osName = "Windows",
            osVersion = "10.0",
            requiresSignatureTimestamp = true,
            usesPoToken = true,
            supportsAuth = true,
        )

    val MWEB =
        YouTubeClientConfig(
            name = "MWEB",
            clientName = "MWEB",
            clientVersion = "2.20260707.01.00",
            userAgent =
                "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 " +
                    "(KHTML, like Gecko) Chrome/141.0.0.0 Mobile Safari/537.36",
            osName = "Android",
            osVersion = "14",
            deviceModel = "Pixel 8",
            requiresSignatureTimestamp = true,
            usesPoToken = true,
        )

    val TVHTML5 =
        YouTubeClientConfig(
            name = "TVHTML5",
            clientName = "TVHTML5",
            clientVersion = "7.20260707.07.00",
            userAgent =
                "Mozilla/5.0(SMART-TV; Linux; Tizen 4.0.0.2) AppleWebkit/605.1.15 " +
                    "(KHTML, like Gecko) SamsungBrowser/9.2 TV Safari/605.1.15",
            osName = "Tizen",
            osVersion = "4.0.0.2",
            deviceModel = "SmartTV",
            requiresSignatureTimestamp = true,
        )

    val ANDROID_VR =
        YouTubeClientConfig(
            name = "ANDROID_VR",
            clientName = "ANDROID_VR",
            clientVersion = "1.65.10",
            userAgent =
                "com.google.android.apps.youtube.vr.oculus/1.65.10 " +
                    "(Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip",
            osName = "Android",
            osVersion = "12L",
            deviceModel = "Quest 3",
        )

    /**
     * Ordered anonymous InnerTube fallback clients used only when fast-path VISIONOS and NewPipe
     * extraction cannot serve a verified >1 MiB stream. Every web client receives a real
     * `signatureTimestamp` and BotGuard `poToken` (and JS signature/`n` deobfuscation) so
     * YouTube never rejects them with "The page needs to be reloaded." or cipher-only formats.
     */
    val FALLBACK_CHAIN = listOf(MWEB, TVHTML5, WEB_REMIX, ANDROID_VR)
}
