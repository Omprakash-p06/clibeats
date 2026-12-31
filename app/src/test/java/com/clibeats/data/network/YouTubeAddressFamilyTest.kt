@file:Suppress("ForbiddenImport", "MagicNumber")

package com.clibeats.data.network

import com.google.common.truth.Truth.assertThat
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress

class YouTubeAddressFamilyTest {
    private var stored: String? = null

    private val memoryStore =
        object : YouTubeAddressFamily.Store {
            override fun read(): String? = stored

            override fun write(value: String) {
                stored = value
            }
        }

    @Before
    fun setUp() {
        stored = null
        YouTubeAddressFamily.reset()
        YouTubeAddressFamily.install(memoryStore)
        YouTubeAddressFamily.networkKey = { "wifi:net-1" }
    }

    @After
    fun tearDown() {
        YouTubeAddressFamily.reset()
    }

    @Test
    fun `unpinned network returns all addresses unchanged`() {
        val v4 = InetAddress.getByName("142.250.190.46")
        val v6 = InetAddress.getByName("2607:f8b0:4005:80b::200e")
        val result = YouTubeAddressFamily.addressesFor("rr1.googlevideo.com", listOf(v6, v4))
        assertThat(result).containsExactly(v6, v4).inOrder()
    }

    @Test
    fun `confirmed trial pins YouTube hosts to IPv4 and persists across reload`() {
        var evicted = 0
        YouTubeAddressFamily.evictConnections = { evicted++ }

        val key = YouTubeAddressFamily.beginTrial(nowMs = 1_000L)
        assertThat(key).isEqualTo("wifi:net-1")
        assertThat(evicted).isEqualTo(1)
        assertThat(YouTubeAddressFamily.ipv4Only()).isTrue()

        val v4 = InetAddress.getByName("142.250.190.46") as Inet4Address
        val v6 = InetAddress.getByName("2607:f8b0:4005:80b::200e") as Inet6Address
        assertThat(YouTubeAddressFamily.addressesFor("rr1.googlevideo.com", listOf(v6, v4)))
            .containsExactly(v4)
        // Non-YouTube hosts remain dual-stack even when YouTube is pinned.
        assertThat(YouTubeAddressFamily.addressesFor("open.spotify.com", listOf(v6, v4)))
            .containsExactly(v6, v4)
            .inOrder()

        YouTubeAddressFamily.endTrial(key!!, played = true, nowMs = 2_000L)
        assertThat(stored).contains("wifi:net-1")

        // Reloading from store restores pinning on that network only.
        YouTubeAddressFamily.reset()
        YouTubeAddressFamily.install(memoryStore)
        YouTubeAddressFamily.networkKey = { "wifi:net-1" }
        assertThat(YouTubeAddressFamily.ipv4Only()).isTrue()
        YouTubeAddressFamily.networkKey = { "cell:net-2" }
        assertThat(YouTubeAddressFamily.ipv4Only()).isFalse()
    }

    @Test
    fun `failed trial reverts pinning and enforces cooldown`() {
        val key = YouTubeAddressFamily.beginTrial(nowMs = 10_000L)
        assertThat(key).isNotNull()

        YouTubeAddressFamily.endTrial(key!!, played = false, nowMs = 11_000L)
        assertThat(YouTubeAddressFamily.ipv4Only()).isFalse()
        assertThat(stored).isNull()

        // Immediate retry within 30 min cooldown is suppressed.
        assertThat(YouTubeAddressFamily.beginTrial(nowMs = 12_000L)).isNull()
        // After cooldown expires, a fresh trial is allowed.
        assertThat(YouTubeAddressFamily.beginTrial(nowMs = 11_000L + 31 * 60 * 1000L)).isEqualTo("wifi:net-1")
    }

    @Test
    fun `falls back to IPv6-only addresses when DNS returns no IPv4 records`() {
        YouTubeAddressFamily.beginTrial(nowMs = 1_000L)
        val v6 = InetAddress.getByName("2607:f8b0:4005:80b::200e")
        assertThat(YouTubeAddressFamily.addressesFor("music.youtube.com", listOf(v6))).containsExactly(v6)
    }
}
