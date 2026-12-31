@file:Suppress("ForbiddenImport")

package com.clibeats.data.provider.api

import com.google.common.truth.Truth.assertThat
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Before
import org.junit.Test

class InnerTubeHeaderInterceptorTest {
    private lateinit var server: MockWebServer
    private lateinit var client: OkHttpClient

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        client =
            OkHttpClient.Builder()
                .addInterceptor(InnerTubeHeaderInterceptor())
                .build()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `interceptor attaches consistent WEB_REMIX headers and visitor id when known`() {
        val session = InnerTubeSessionManager()
        session.recordVisitorData("CgtTEST_VISITOR")
        val sessionClient =
            OkHttpClient.Builder()
                .addInterceptor(InnerTubeHeaderInterceptor(session))
                .build()
        server.enqueue(MockResponse().setBody("{}"))

        val request = Request.Builder().url(server.url("/test")).build()
        sessionClient.newCall(request).execute().use { it.body?.string() }

        val recordedRequest = server.takeRequest()
        assertThat(recordedRequest.getHeader("User-Agent")).isEqualTo(InnerTubeSessionManager.WEB_REMIX_USER_AGENT)
        assertThat(recordedRequest.getHeader("Content-Type")).isEqualTo("application/json")
        assertThat(recordedRequest.getHeader("X-YouTube-Client-Name"))
            .isEqualTo(InnerTubeSessionManager.WEB_REMIX_CLIENT_ID)
        assertThat(recordedRequest.getHeader("X-YouTube-Client-Version"))
            .isEqualTo(InnerTubeSessionManager.WEB_REMIX_CLIENT_VERSION)
        assertThat(recordedRequest.getHeader("X-Goog-Visitor-Id")).isEqualTo("CgtTEST_VISITOR")
        assertThat(recordedRequest.getHeader("Origin")).isEqualTo(InnerTubeSessionManager.MUSIC_ORIGIN)
        assertThat(recordedRequest.getHeader("X-Origin")).isEqualTo(InnerTubeSessionManager.MUSIC_ORIGIN)
        assertThat(recordedRequest.getHeader("Referer")).isEqualTo(InnerTubeSessionManager.MUSIC_REFERER)
    }

    @Test
    fun `interceptor does not leak WEB_REMIX headers onto custom User-Agent calls`() {
        server.enqueue(MockResponse().setBody("{}"))

        val request =
            Request.Builder()
                .url(server.url("/player"))
                .header("User-Agent", "com.google.android.apps.youtube.vr.oculus/1.65.10")
                .build()
        client.newCall(request).execute().use { it.body?.string() }

        val recorded = server.takeRequest()
        assertThat(recorded.getHeader("User-Agent")).isEqualTo("com.google.android.apps.youtube.vr.oculus/1.65.10")
        assertThat(recorded.getHeader("X-YouTube-Client-Name")).isNull()
        assertThat(recorded.getHeader("X-YouTube-Client-Version")).isNull()
        assertThat(recorded.getHeader("Origin")).isNull()
        assertThat(recorded.getHeader("X-Origin")).isNull()
        assertThat(recorded.getHeader("Referer")).isNull()
    }

    @Test
    fun `anonymous header strips Google auth cookies and signed-in visitorData`() {
        val authStore =
            com.clibeats.data.auth.YouTubeAuthStore().apply {
                save(
                    com.clibeats.data.auth.YouTubeAccountSession(
                        cookie = "SAPISID=secret_sapisid; SID=secret_sid",
                        visitorData = "AUTH_VISITOR_ID",
                        clientVersion = "1.20250101.00.00",
                    ),
                )
            }
        val session = InnerTubeSessionManager(authStore)
        session.recordVisitorData("ANON_VISITOR_ID")
        val authClient =
            OkHttpClient.Builder()
                .addInterceptor(InnerTubeHeaderInterceptor(session, authStore))
                .build()
        server.enqueue(MockResponse().setBody("{}"))

        val request =
            Request.Builder()
                .url(server.url("/search"))
                .header(InnerTubeHeaderInterceptor.ANONYMOUS_HEADER, "1")
                .build()
        authClient.newCall(request).execute().use { it.body?.string() }

        val recorded = server.takeRequest()
        assertThat(recorded.getHeader("Cookie")).isNull()
        assertThat(recorded.getHeader("Authorization")).isNull()
        assertThat(recorded.getHeader("X-Goog-AuthUser")).isNull()
        assertThat(recorded.getHeader("X-Goog-Visitor-Id")).isEqualTo("ANON_VISITOR_ID")
        assertThat(recorded.getHeader("X-YouTube-Client-Version"))
            .isEqualTo(InnerTubeSessionManager.WEB_REMIX_CLIENT_VERSION)
    }
}
