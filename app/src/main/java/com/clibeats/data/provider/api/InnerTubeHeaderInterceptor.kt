@file:Suppress("ForbiddenImport")

package com.clibeats.data.provider.api

import com.clibeats.data.provider.dto.UserLocale
import okhttp3.Interceptor
import okhttp3.Response
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class InnerTubeHeaderInterceptor
    @Inject
    constructor(
        private val sessionManager: InnerTubeSessionManager? = null,
    ) : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            val original = chain.request()
            val builder = original.newBuilder()
            val isWebRemixCall = original.header("User-Agent") == null

            if (isWebRemixCall) {
                val clientVersion =
                    sessionManager?.currentClientVersion() ?: InnerTubeSessionManager.WEB_REMIX_CLIENT_VERSION
                builder.header("User-Agent", InnerTubeSessionManager.WEB_REMIX_USER_AGENT)
                if (original.header("X-YouTube-Client-Name") == null) {
                    builder.header("X-YouTube-Client-Name", InnerTubeSessionManager.WEB_REMIX_CLIENT_ID)
                }
                if (original.header("X-YouTube-Client-Version") == null) {
                    builder.header("X-YouTube-Client-Version", clientVersion)
                }
                if (original.header("X-Goog-Visitor-Id") == null) {
                    sessionManager?.currentVisitorData()?.let { visitor ->
                        builder.header("X-Goog-Visitor-Id", visitor)
                    }
                }
                if (original.header("X-Origin") == null) {
                    builder.header("X-Origin", InnerTubeSessionManager.MUSIC_ORIGIN)
                }
                if (original.header("Origin") == null) {
                    builder.header("Origin", InnerTubeSessionManager.MUSIC_ORIGIN)
                }
                if (original.header("Referer") == null) {
                    builder.header("Referer", InnerTubeSessionManager.MUSIC_REFERER)
                }
            }
            if (original.header("Content-Type") == null) {
                builder.header("Content-Type", "application/json")
            }
            if (original.header("Accept-Language") == null) {
                builder.header(
                    "Accept-Language",
                    with(UserLocale) { "$hl-$gl,$hl;q=0.9,en;q=0.8" },
                )
            }

            return chain.proceed(builder.build())
        }
    }
