@file:Suppress("ForbiddenImport")

package com.clibeats.data.provider.api

import com.clibeats.data.auth.SapisidAuth
import com.clibeats.data.auth.YouTubeAuthStore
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
        private val authStore: YouTubeAuthStore? = null,
    ) : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            val original = chain.request()
            val builder = original.newBuilder()
            val forceAnonymous = original.header(ANONYMOUS_HEADER) != null
            if (forceAnonymous) builder.removeHeader(ANONYMOUS_HEADER)
            if (original.header("User-Agent") == null) {
                applyWebRemixHeaders(original, builder, forceAnonymous)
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

        private fun applyWebRemixHeaders(
            original: okhttp3.Request,
            builder: okhttp3.Request.Builder,
            forceAnonymous: Boolean,
        ) {
            val auth = if (forceAnonymous) null else authStore?.currentSession()
            val clientVersion =
                if (forceAnonymous) {
                    sessionManager?.anonymousClientVersion ?: InnerTubeSessionManager.WEB_REMIX_CLIENT_VERSION
                } else {
                    auth?.clientVersion
                        ?: sessionManager?.currentClientVersion()
                        ?: InnerTubeSessionManager.WEB_REMIX_CLIENT_VERSION
                }
            builder.header("User-Agent", InnerTubeSessionManager.WEB_REMIX_USER_AGENT)
            builder.headerIfAbsent(original, "X-YouTube-Client-Name", InnerTubeSessionManager.WEB_REMIX_CLIENT_ID)
            builder.headerIfAbsent(original, "X-YouTube-Client-Version", clientVersion)
            val visitor =
                if (forceAnonymous) {
                    sessionManager?.currentVisitorData(includeAuth = false)
                } else {
                    auth?.visitorData ?: sessionManager?.currentVisitorData()
                }
            visitor?.let { builder.headerIfAbsent(original, "X-Goog-Visitor-Id", it) }
            builder.headerIfAbsent(original, "X-Origin", InnerTubeSessionManager.MUSIC_ORIGIN)
            builder.headerIfAbsent(original, "Origin", InnerTubeSessionManager.MUSIC_ORIGIN)
            builder.headerIfAbsent(original, "Referer", InnerTubeSessionManager.MUSIC_REFERER)
            if (auth != null) {
                builder.header("Cookie", auth.cookie)
                builder.header("X-Goog-AuthUser", auth.authUser)
                auth.pageId?.let { builder.header("X-Goog-PageId", it) }
                SapisidAuth.sapisidFrom(auth.cookie)?.let { sapisid ->
                    builder.header(
                        "Authorization",
                        SapisidAuth.sapisidHash(sapisid, InnerTubeSessionManager.MUSIC_ORIGIN),
                    )
                }
            }
        }

        private fun okhttp3.Request.Builder.headerIfAbsent(
            original: okhttp3.Request,
            name: String,
            value: String,
        ) {
            if (original.header(name) == null) header(name, value)
        }

        companion object {
            const val ANONYMOUS_HEADER = "X-CliBeats-Anonymous"
        }
    }
