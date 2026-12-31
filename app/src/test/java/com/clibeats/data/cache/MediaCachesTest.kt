package com.clibeats.data.cache

import org.junit.Assert.assertEquals
import org.junit.Test

class MediaCachesTest {
    @Test
    fun cachedOpusCannotBeExtendedWithAacOrDifferentOpusQuality() {
        assertEquals(true, incompatibleAudio(251L, 140L))
        assertEquals(true, incompatibleAudio(251L, 250L))
        assertEquals(false, incompatibleAudio(251L, 251L))
        assertEquals(false, incompatibleAudio(-1L, 251L))
    }

    private val keys =
        setOf(
            "clibeats://track?p=youtube_music&id=abc123",
            "clibeats://track?p=youtube_music&id=abc123#medium",
            "clibeats://track?p=youtube_music&id=abc123#low",
            "clibeats://track?p=youtube_music&id=xyz789",
            "clibeats://track?p=youtube_music&id=abc1234",
        )

    @Test
    fun trackStreamCacheKeys_matchesBaseAndTierKeysOnly() {
        assertEquals(
            listOf(
                "clibeats://track?p=youtube_music&id=abc123",
                "clibeats://track?p=youtube_music&id=abc123#medium",
                "clibeats://track?p=youtube_music&id=abc123#low",
            ),
            trackStreamCacheKeys(keys, "abc123"),
        )
    }

    @Test
    fun trackStreamCacheKeys_unknownTrackIsEmpty() {
        assertEquals(emptyList<String>(), trackStreamCacheKeys(keys, "missing"))
    }
}
