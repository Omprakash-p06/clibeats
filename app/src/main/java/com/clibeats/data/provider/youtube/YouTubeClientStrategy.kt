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
)

object YouTubeClientStrategy {
    val PRIMARY =
        YouTubeClientConfig(
            name = "IOS",
            clientName = "IOS",
            clientVersion = "21.29.1",
            userAgent = "com.google.ios.youtube/21.29.1 (iPhone16,2; U; CPU iOS 18_5 like Mac OS X;)",
            osName = "iOS",
            osVersion = "18.5.22F76",
            deviceModel = "iPhone16,2",
        )

    val SECONDARY =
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

    val TERTIARY =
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
        )

    val QUATERNARY =
        YouTubeClientConfig(
            name = "WEB_REMIX",
            clientName = "WEB_REMIX",
            clientVersion = "1.20261213.16.00",
            userAgent = YouTubeMediaHeaders.WEB_USER_AGENT,
            osName = "Windows",
            osVersion = "10.0",
        )

    val FALLBACK_CHAIN = listOf(PRIMARY, SECONDARY, TERTIARY, QUATERNARY)
}
