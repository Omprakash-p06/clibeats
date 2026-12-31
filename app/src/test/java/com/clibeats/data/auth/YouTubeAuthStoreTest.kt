@file:Suppress("ForbiddenImport", "MagicNumber")

package com.clibeats.data.auth

import com.clibeats.data.provider.api.InnerTubeHeaderInterceptor
import com.clibeats.data.provider.api.InnerTubeSessionManager
import com.google.common.truth.Truth.assertThat
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Before
import org.junit.Test

class YouTubeAuthStoreTest {
    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `extracts SAPISID from standard and Secure cookie variants and formats SAPISIDHASH`() {
        assertThat(SapisidAuth.sapisidFrom("HSID=abc; SAPISID=tok123/xyz; SID=foo"))
            .isEqualTo("tok123/xyz")
        assertThat(SapisidAuth.sapisidFrom("__Secure-3PAPISID=sec3tok; OTHER=1"))
            .isEqualTo("sec3tok")
        assertThat(SapisidAuth.sapisidFrom("OTHER=1; SID=2")).isNull()

        val hash = SapisidAuth.sapisidHash("tok123/xyz", timestampSec = 1_700_000_000L)
        assertThat(hash).startsWith("SAPISIDHASH 1700000000_")
        assertThat(hash.substringAfter('_')).hasLength(40)
    }

    @Test
    fun `normalizes dataSyncId and stores session in memory`() {
        assertThat(SapisidAuth.normalizeDataSyncId("12345||")).isEqualTo("12345")
        assertThat(SapisidAuth.normalizeDataSyncId("12345||67890")).isEqualTo("12345||67890")
        assertThat(SapisidAuth.normalizeDataSyncId("   ")).isNull()

        val store = YouTubeAuthStore()
        assertThat(store.isSignedIn).isFalse()
        assertThat(store.save(YouTubeAccountSession(cookie = "NO_SAPISID=1"))).isFalse()
        assertThat(store.isSignedIn).isFalse()

        val saved =
            store.save(
                YouTubeAccountSession(
                    cookie = "SAPISID=abc123; SID=xyz",
                    dataSyncId = "999||",
                    pageId = "100200",
                    authUser = "1",
                    visitorData = "CgSignedInVisitor",
                    clientVersion = "1.20261213.16.00",
                ),
            )
        assertThat(saved).isTrue()
        assertThat(store.isSignedIn).isTrue()
        assertThat(store.currentSession()?.dataSyncId).isEqualTo("999")

        store.updateProfile("Aditya", "@aditya", "https://example.com/a.jpg")
        assertThat(store.currentSession()?.accountName).isEqualTo("Aditya")

        store.clear()
        assertThat(store.isSignedIn).isFalse()
    }

    @Test
    fun `header interceptor signs WEB_REMIX calls with SAPISIDHASH and omits cookies on native clients`() {
        val store = YouTubeAuthStore()
        store.save(
            YouTubeAccountSession(
                cookie = "SAPISID=mysecret; SID=s1",
                pageId = "brand123",
                authUser = "2",
                visitorData = "CgSignedVisitor",
            ),
        )
        val sessionManager = InnerTubeSessionManager(store)
        val client =
            OkHttpClient.Builder()
                .addInterceptor(InnerTubeHeaderInterceptor(sessionManager, store))
                .build()

        server.enqueue(MockResponse().setBody("{}"))
        client.newCall(Request.Builder().url(server.url("/browse")).build()).execute().use { it.body?.string() }
        val authed = server.takeRequest()
        assertThat(authed.getHeader("Cookie")).isEqualTo("SAPISID=mysecret; SID=s1")
        assertThat(authed.getHeader("Authorization")).startsWith("SAPISIDHASH ")
        assertThat(authed.getHeader("X-Goog-AuthUser")).isEqualTo("2")
        assertThat(authed.getHeader("X-Goog-PageId")).isEqualTo("brand123")
        assertThat(authed.getHeader("X-Goog-Visitor-Id")).isEqualTo("CgSignedVisitor")

        // Native /player calls with custom User-Agent MUST NOT receive cookies or Authorization.
        server.enqueue(MockResponse().setBody("{}"))
        val nativeReq =
            Request.Builder()
                .url(server.url("/player"))
                .header("User-Agent", "com.google.ios.youtube/1.04")
                .build()
        client.newCall(nativeReq).execute().use { it.body?.string() }
        val nativeRecorded = server.takeRequest()
        assertThat(nativeRecorded.getHeader("Cookie")).isNull()
        assertThat(nativeRecorded.getHeader("Authorization")).isNull()
    }
}
