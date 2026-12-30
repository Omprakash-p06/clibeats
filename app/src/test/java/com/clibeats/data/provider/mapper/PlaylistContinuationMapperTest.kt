@file:Suppress("ForbiddenImport")

package com.clibeats.data.provider.mapper

import com.clibeats.data.provider.dto.BrowseResponse
import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.json.Json
import org.junit.Test

class PlaylistContinuationMapperTest {
    private val json = Json { ignoreUnknownKeys = true }

    private fun trackRowJson(
        id: String,
        title: String,
        artist: String,
    ): String =
        """
        {
          "musicResponsiveListItemRenderer": {
            "playlistItemData": {"videoId": "$id"},
            "flexColumns": [
              {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "$title"}]}}},
              {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "$artist"}]}}}
            ]
          }
        }
        """.trimIndent()

    @Test
    fun `playlistTracks excludes trailing suggestions shelf and extracts modern continuation token`() {
        val page1 =
            json.decodeFromString<BrowseResponse>(
                """
                {
                  "contents": {
                    "twoColumnBrowseResultsRenderer": {
                      "secondaryContents": {
                        "sectionListRenderer": {
                          "contents": [
                            {
                              "musicPlaylistShelfRenderer": {
                                "contents": [
                                  ${trackRowJson("song_1", "Song 1", "Artist 1")},
                                  {
                                    "continuationItemRenderer": {
                                      "continuationEndpoint": {
                                        "continuationCommand": {"token": "MODERN_NEXT_TOKEN"}
                                      }
                                    }
                                  }
                                ]
                              }
                            },
                            {
                              "musicShelfRenderer": {
                                "title": {"runs": [{"text": "Suggestions"}]},
                                "contents": [${trackRowJson("suggested_99", "Suggested", "Random")}]
                              }
                            }
                          ]
                        }
                      }
                    }
                  }
                }
                """.trimIndent(),
            )
        assertThat(page1.playlistTracks().map { it.id }).containsExactly("song_1")
        assertThat(page1.playlistContinuation()).isEqualTo("MODERN_NEXT_TOKEN")
    }

    @Test
    fun `continuationTracks reads modern onResponseReceivedActions appendContinuationItemsAction`() {
        val page2 =
            json.decodeFromString<BrowseResponse>(
                """
                {
                  "onResponseReceivedActions": [
                    {
                      "appendContinuationItemsAction": {
                        "continuationItems": [${trackRowJson("song_117", "Song 117", "Artist 117")}]
                      }
                    }
                  ]
                }
                """.trimIndent(),
            )
        assertThat(page2.continuationTracks().map { it.id }).containsExactly("song_117")
        assertThat(page2.playlistContinuation()).isNull()
    }
}
