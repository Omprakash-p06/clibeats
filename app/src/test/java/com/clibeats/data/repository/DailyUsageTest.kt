package com.clibeats.data.repository

import android.content.SharedPreferences
import android.content.SharedPreferences.OnSharedPreferenceChangeListener
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class DailyUsageTest {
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
    fun `sends empty POST to active once per UTC day and matches worker headers`() {
        server.enqueue(MockResponse().setResponseCode(204))
        var day = 20_500L
        val prefs = InMemorySharedPreferences()
        val usage =
            DailyUsage(
                prefs = prefs,
                endpointUrl = server.url("").toString().trimEnd('/'),
                nowMs = { 1_000L },
                epochDay = { day },
                clientProvider = { OkHttpClient() },
            )
        usage.enabled = true

        assertTrue(usage.sendIfDue())
        assertFalse(usage.sendIfDue()) // Already reported today

        val req = server.takeRequest()
        assertEquals("POST", req.method)
        assertEquals("/active", req.path)
        assertEquals("CLIBeats", req.getHeader("User-Agent"))
        assertEquals("0", req.getHeader("Content-Length"))
        assertNull(req.getHeader("Transfer-Encoding"))
        assertEquals(0L, req.bodySize)

        // Next UTC day sends again
        day++
        server.enqueue(MockResponse().setResponseCode(204))
        assertTrue(usage.sendIfDue())
        assertEquals(2, server.requestCount)
    }

    @Test
    fun `failed ping does not permanently burn the UTC day quota`() {
        server.enqueue(MockResponse().setResponseCode(500))
        server.enqueue(MockResponse().setResponseCode(204))
        val prefs = InMemorySharedPreferences()
        val usage =
            DailyUsage(
                prefs = prefs,
                endpointUrl = server.url("").toString().trimEnd('/'),
                nowMs = { 1_000L },
                epochDay = { 20_500L },
                clientProvider = { OkHttpClient() },
            )
        usage.enabled = true

        assertFalse(usage.sendIfDue())
        assertTrue(usage.sendIfDue())
        assertFalse(usage.sendIfDue())
        assertEquals(2, server.requestCount)
    }

    @Test
    fun `consent prompt ask later snoozes for 3 days and never opts out permanently`() {
        var now = 10_000_000L
        val prefs = InMemorySharedPreferences()
        val usage =
            DailyUsage(
                prefs = prefs,
                endpointUrl = "https://example.workers.dev",
                nowMs = { now },
                epochDay = { 20_500L },
                clientProvider = { OkHttpClient() },
            )

        assertTrue(usage.shouldPrompt.value)

        // Ask me later -> hidden for 3 days
        usage.askLaterFromPrompt()
        assertFalse(usage.shouldPrompt.value)
        assertFalse(usage.enabled)

        // 2 days later -> still hidden
        now += 2L * 24 * 60 * 60 * 1000L
        usage.refreshPromptState()
        assertFalse(usage.shouldPrompt.value)

        // 3 days later -> shows again
        now += 1L * 24 * 60 * 60 * 1000L
        usage.refreshPromptState()
        assertTrue(usage.shouldPrompt.value)

        // Never -> hidden forever and sharing remains off
        usage.declineForeverFromPrompt()
        assertFalse(usage.shouldPrompt.value)
        assertFalse(usage.enabled)

        now += 30L * 24 * 60 * 60 * 1000L
        usage.refreshPromptState()
        assertFalse(usage.shouldPrompt.value)
    }

    @Test
    fun `accepting from prompt enables sharing and suppresses future prompts`() {
        val prefs = InMemorySharedPreferences()
        val usage =
            DailyUsage(
                prefs = prefs,
                endpointUrl = "https://example.workers.dev",
                nowMs = { 1_000L },
                epochDay = { 20_500L },
                clientProvider = { OkHttpClient() },
            )

        assertTrue(usage.shouldPrompt.value)
        usage.acceptFromPrompt()
        assertTrue(usage.enabled)
        assertTrue(usage.enabledFlow.value)
        assertFalse(usage.shouldPrompt.value)
    }
}

private class InMemorySharedPreferences : SharedPreferences {
    private val map = LinkedHashMap<String, Any?>()

    override fun getAll(): MutableMap<String, *> = HashMap(map)

    override fun getString(
        key: String?,
        defValue: String?,
    ): String? = map[key] as? String ?: defValue

    @Suppress("UNCHECKED_CAST")
    override fun getStringSet(
        key: String?,
        defValues: MutableSet<String>?,
    ): MutableSet<String>? = map[key] as? MutableSet<String> ?: defValues

    override fun getInt(
        key: String?,
        defValue: Int,
    ): Int = map[key] as? Int ?: defValue

    override fun getLong(
        key: String?,
        defValue: Long,
    ): Long = map[key] as? Long ?: defValue

    override fun getFloat(
        key: String?,
        defValue: Float,
    ): Float = map[key] as? Float ?: defValue

    override fun getBoolean(
        key: String?,
        defValue: Boolean,
    ): Boolean = map[key] as? Boolean ?: defValue

    override fun contains(key: String?): Boolean = map.containsKey(key)

    override fun edit(): SharedPreferences.Editor =
        object : SharedPreferences.Editor {
            private val updates = LinkedHashMap<String, Any?>()
            private val removals = HashSet<String>()
            private var clearAll = false

            override fun putString(
                key: String?,
                value: String?,
            ) = apply { if (key != null) updates[key] = value }

            override fun putStringSet(
                key: String?,
                values: MutableSet<String>?,
            ) = apply { if (key != null) updates[key] = values }

            override fun putInt(
                key: String?,
                value: Int,
            ) = apply { if (key != null) updates[key] = value }

            override fun putLong(
                key: String?,
                value: Long,
            ) = apply { if (key != null) updates[key] = value }

            override fun putFloat(
                key: String?,
                value: Float,
            ) = apply { if (key != null) updates[key] = value }

            override fun putBoolean(
                key: String?,
                value: Boolean,
            ) = apply { if (key != null) updates[key] = value }

            override fun remove(key: String?) = apply { if (key != null) removals.add(key) }

            override fun clear() = apply { clearAll = true }

            override fun commit(): Boolean {
                apply()
                return true
            }

            override fun apply() {
                if (clearAll) map.clear()
                removals.forEach { map.remove(it) }
                map.putAll(updates)
            }
        }

    override fun registerOnSharedPreferenceChangeListener(l: OnSharedPreferenceChangeListener?) = Unit

    override fun unregisterOnSharedPreferenceChangeListener(l: OnSharedPreferenceChangeListener?) = Unit
}
