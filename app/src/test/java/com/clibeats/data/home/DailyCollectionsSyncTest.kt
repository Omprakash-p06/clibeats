@file:Suppress("ForbiddenImport")

package com.clibeats.data.home

import com.clibeats.domain.model.Track
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.LocalDate

class DailyCollectionsSyncTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun track(id: String) =
        Track(
            id = id,
            title = "Track $id",
            artist = "Artist",
            album = "",
            durationMs = 180_000L,
            artworkUrl = null,
            streamUrl = null,
            providerId = "youtube_music",
        )

    @Test
    fun `forceRefresh and invalidatePage fetch live updated YouTube playlist tracks`() =
        runTest {
            val today = LocalDate.of(2026, 12, 30)
            val cache = DailyCollections(tempFolder.newFolder("daily"), today = { today })
            var fetchCount = 0

            val initial =
                cache.page("VL_MY_PLAYLIST", forceRefresh = false) {
                    fetchCount++
                    "My Playlist" to listOf(track("v1"), track("v2"))
                }
            assertThat(initial?.second?.map { it.id }).containsExactly("v1", "v2").inOrder()
            assertThat(fetchCount).isEqualTo(1)

            // Normal reopen same day serves from daily cache without hitting network.
            val cached =
                cache.page("VL_MY_PLAYLIST", forceRefresh = false) {
                    fetchCount++
                    "My Playlist" to listOf(track("v1"), track("v2"), track("v3"))
                }
            assertThat(cached?.second?.map { it.id }).containsExactly("v1", "v2").inOrder()
            assertThat(fetchCount).isEqualTo(1)

            // Explicit Sync (forceRefresh = true) pulls updated tracks live and updates the cache.
            val synced =
                cache.page("VL_MY_PLAYLIST", forceRefresh = true) {
                    fetchCount++
                    "My Playlist" to listOf(track("v1"), track("v2"), track("v3"))
                }
            assertThat(synced?.second?.map { it.id }).containsExactly("v1", "v2", "v3").inOrder()
            assertThat(fetchCount).isEqualTo(2)

            // invalidatePage drops today's cache so the next open fetches live too.
            cache.invalidatePage("VL_MY_PLAYLIST")
            val afterInvalidate =
                cache.page("VL_MY_PLAYLIST", forceRefresh = false) {
                    fetchCount++
                    "My Playlist" to listOf(track("v1"), track("v2"), track("v3"), track("v4"))
                }
            assertThat(afterInvalidate?.second?.map { it.id }).containsExactly("v1", "v2", "v3", "v4").inOrder()
            assertThat(fetchCount).isEqualTo(3)
        }

    @Test
    fun `stale schemaVersion daily cache is automatically refreshed on first open`() =
        runTest {
            val today = LocalDate.of(2026, 12, 30)
            val cache = DailyCollections(tempFolder.newFolder("daily_schema"), today = { today })
            cache.access("page:VL_KANNADA") { entry ->
                entry.save(
                    DailyCollection(
                        title = "Kannada",
                        tracks = listOf(track("old_1"), track("old_2")),
                        completed = true,
                        schemaVersion = 1,
                    ),
                )
            }

            val refreshed =
                cache.page("VL_KANNADA", forceRefresh = false) {
                    "Kannada" to listOf(track("real_1"))
                }
            assertThat(refreshed?.second?.map { it.id }).containsExactly("real_1")
        }
}
