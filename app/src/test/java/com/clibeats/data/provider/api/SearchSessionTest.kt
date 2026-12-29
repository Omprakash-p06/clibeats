package com.clibeats.data.provider.api

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Test

class SearchSessionTest {
    @Test
    fun simultaneousFailuresRefreshOnceAndOldResponsesCannotOverwriteTheNewSession() =
        runTest {
            MockWebServer().use { server ->
                val session = InnerTubeSessionManager(server.url("/visitor_id").toString())
                session.attachClient(OkHttpClient())
                server.enqueue(MockResponse().setBody("""{"responseContext":{"visitorData":"old"}}"""))
                server.enqueue(MockResponse().setBody("""{"responseContext":{"visitorData":"fresh"}}"""))
                val old = List(4) { async { session.searchSession() } }.awaitAll()
                assertEquals(1, server.requestCount)
                val fresh = old.map { async { session.searchSession(it) } }.awaitAll()
                assertEquals(2, server.requestCount)
                assertEquals(listOf("fresh"), fresh.map { it.visitor }.distinct())
                session.accept(old.first(), "stale")
                assertEquals("fresh", session.currentVisitorData())
            }
        }
}
