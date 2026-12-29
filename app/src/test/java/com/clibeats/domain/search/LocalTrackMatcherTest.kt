@file:Suppress("ForbiddenImport", "MagicNumber")

package com.clibeats.domain.search

import com.clibeats.data.local.dao.SongDao
import com.clibeats.data.local.entity.SongEntity
import com.clibeats.data.repository.SongRepositoryImpl
import com.clibeats.domain.model.Track
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

class LocalTrackMatcherTest {
    private val library =
        listOf(
            track("1", "Nod-Krai", "HOYO-MiX", "Genshin Impact"),
            track("2", "Back In Black", "AC/DC", "Back In Black"),
            track("3", "Don't Start Now", "Dua Lipa", "Future Nostalgia"),
            track("4", "Sunflower (Spider-Man: Into the Spider-Verse)", "Post Malone & Swae Lee", "Spider-Man OST"),
            track("5", "Blinding Lights", "The Weeknd", "After Hours"),
            track("6", "Café Del Mar", "Beyoncé", "Renaissance"),
            track("7", "तुम ही हो", "अरिजीत सिंह", "आशिकी 2"),
            track("8", "夜に駆ける", "YOASOBI", "THE BOOK"),
        )

    private val indexed = LocalTrackMatcher.index(library)

    @Test
    fun `all punctuation spacing and case variants match Nod-Krai`() {
        val queries =
            listOf(
                "Nod",
                "Nod Krai",
                "Nod-Krai",
                "nod krai",
                "NOD KRAI",
                "Nod   Krai",
                "NodKrai",
                "Nod Kr",
                "Nod–Krai",
                "Nod — Krai",
            )
        for (q in queries) {
            val hits = LocalTrackMatcher.search(indexed, q)
            assertThat(hits.map { it.title }).contains("Nod-Krai")
        }
    }

    @Test
    fun `matches apostrophes slashes hyphens accents and artist-title combinations`() {
        assertThat(LocalTrackMatcher.search(indexed, "acdc").map { it.id }).containsExactly("2")
        assertThat(LocalTrackMatcher.search(indexed, "dont start now").map { it.id }).containsExactly("3")
        assertThat(LocalTrackMatcher.search(indexed, "don’t start now").map { it.id }).containsExactly("3")
        assertThat(LocalTrackMatcher.search(indexed, "spider man").map { it.id }).containsExactly("4")
        assertThat(LocalTrackMatcher.search(indexed, "blinding lights").map { it.id }).containsExactly("5")
        assertThat(LocalTrackMatcher.search(indexed, "The Weeknd Blinding Lights").map { it.id }).containsExactly("5")
        assertThat(LocalTrackMatcher.search(indexed, "weeknd after hours").map { it.id }).containsExactly("5")
        assertThat(LocalTrackMatcher.search(indexed, "Beyonce Cafe").map { it.id }).containsExactly("6")
    }

    @Test
    fun `preserves non-English scripts for Hindi and Japanese titles`() {
        assertThat(LocalTrackMatcher.search(indexed, "तुम ही").map { it.id }).containsExactly("7")
        assertThat(LocalTrackMatcher.search(indexed, "夜に駆ける").map { it.id }).containsExactly("8")
        assertThat(LocalTrackMatcher.search(indexed, "yoasobi 夜に").map { it.id }).containsExactly("8")
    }

    @Test
    fun `SongRepositoryImpl uses normalized cached index across consecutive keystrokes`() =
        runTest {
            val dao = mock<SongDao>()
            val entity =
                SongEntity(
                    id = "local:nod",
                    title = "Nod-Krai",
                    artist = "HOYO-MiX",
                    album = "OST",
                    durationMs = 210_000L,
                    artworkUrl = null,
                    streamUrl = "/music/nod-krai.flac",
                    providerId = "local",
                )
            whenever(dao.getLocalAsFlow()).thenReturn(flowOf(listOf(entity)))
            val repo = SongRepositoryImpl(dao)

            assertThat(repo.searchLocalTracksAsFlow("Nod").first().map { it.title }).containsExactly("Nod-Krai")
            assertThat(repo.searchLocalTracksAsFlow("Nod krai").first().map { it.title }).containsExactly("Nod-Krai")
            assertThat(repo.searchLocalTracksAsFlow("NodKrai").first().map { it.title }).containsExactly("Nod-Krai")
            assertThat(repo.searchLocalTracksAsFlow("hoyo nod").first().map { it.title }).containsExactly("Nod-Krai")
            // Room flow was only subscribed once; keystrokes reused the shared pre-normalized index.
            verify(dao, times(1)).getLocalAsFlow()
        }

    private fun track(
        id: String,
        title: String,
        artist: String,
        album: String,
    ) = Track(
        id = id,
        title = title,
        artist = artist,
        album = album,
        durationMs = 180_000L,
        artworkUrl = null,
        streamUrl = "/local/$id.flac",
        providerId = "local",
    )
}
