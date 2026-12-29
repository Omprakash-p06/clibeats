@file:Suppress("ForbiddenImport")

package com.clibeats.data.home

import com.clibeats.data.importer.SpotifyPlaylist
import com.clibeats.data.importer.SpotifySong
import com.clibeats.domain.model.Track
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.LocalDate

class DailyCollectionsTest {
    @get:Rule val temp = TemporaryFolder()
    private val song = Track("id", "Song", "Artist", "", 100L, null, "expired", "youtube")

    @Test
    fun reopenAcrossRestartAndRefreshAtLocalMidnight() =
        runTest {
            var day = LocalDate.of(2026, 12, 31)
            var calls = 0
            val folder = temp.newFolder()

            fun repo() = DailyCollections(folder) { day }

            suspend fun load() =
                repo().page("presenting") {
                    calls++
                    "Presenting" to listOf(song)
                }
            load()
            assertNull(load()?.second?.single()?.streamUrl)
            assertEquals(1, calls)
            day = day.plusDays(1)
            load()
            assertEquals(2, calls)
        }

    @Test
    fun failedAndEmptyResponsesDoNotStickAndConcurrentOpensShareWork() =
        runTest {
            val repo = DailyCollections(temp.newFolder())
            repo.page("id") { null }
            repo.page("id") { "" to emptyList() }
            var calls = 0
            List(3) {
                async {
                    repo.page("id") {
                        calls++
                        yield()
                        "List" to listOf(song)
                    }
                }
            }.awaitAll()
            assertEquals(1, calls)
        }

    @Test
    fun partialChartPreservesMissingPositionsAndClearingCacheWorks() =
        runTest {
            val dir = temp.newFolder()
            val row = SpotifySong("Song", listOf("Artist"), "", 100L)
            val chart = SpotifyPlaylist("Global", listOf(row, row))
            DailyCollections(dir).access("global") {
                it.save(DailyCollection("Global", listOf(null, song), chart, completed = true))
            }
            DailyCollections(dir).access("global") {
                val saved = requireNotNull(it.read())
                assertEquals(chart, saved.chart)
                assertEquals(listOf(null, song.copy(streamUrl = null)), saved.tracks)
                assertEquals(true, saved.completed)
            }
            dir.deleteRecursively()
            DailyCollections(dir).access("global") { assertNull(it.read()) }
        }

    @Test
    fun forceRefreshBypassesDailyPageCache() =
        runTest {
            val repo = DailyCollections(temp.newFolder())
            var calls = 0
            repo.page("trending") {
                calls++
                "Trending" to listOf(song)
            }
            repo.page("trending", forceRefresh = false) {
                calls++
                "Trending" to listOf(song)
            }
            assertEquals(1, calls)
            repo.page("trending", forceRefresh = true) {
                calls++
                "Trending" to listOf(song.copy(title = "Fresh"))
            }
            assertEquals(2, calls)
        }
}
