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

    @Test
    fun `short playlist without shelf continuation does not follow sectionList suggestions continuation`() {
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
                                "contents": [${trackRowJson("song_79", "Kannada Song", "Artist")}]
                              }
                            },
                            {
                              "continuationItemRenderer": {
                                "continuationEndpoint": {
                                  "continuationCommand": {"token": "SUGGESTIONS_SHELF_TOKEN"}
                                }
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
        assertThat(page1.playlistTracks().map { it.id }).containsExactly("song_79")
        assertThat(page1.playlistContinuation()).isNull()
    }

    @Test
    fun `parseTrack recovers videoId from play overlay when playlistItemData is absent`() {
        val page =
            json.decodeFromString<BrowseResponse>(
                """
                {
                  "contents": {
                    "musicPlaylistShelfRenderer": {
                      "contents": [
                        {
                          "musicResponsiveListItemRenderer": {
                            "overlay": {
                              "musicItemThumbnailOverlayRenderer": {
                                "content": {
                                  "musicPlayButtonRenderer": {
                                    "playNavigationEndpoint": {"watchEndpoint": {"videoId": "overlay_vid"}}
                                  }
                                }
                              }
                            },
                            "flexColumns": [
                              {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Hidden "}, {"text": "Track"}]}}},
                              {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Artist"}]}}}
                            ]
                          }
                        }
                      ]
                    }
                  }
                }
                """.trimIndent(),
            )
        val tracks = page.playlistTracks()
        assertThat(tracks).hasSize(1)
        assertThat(tracks[0].id).isEqualTo("overlay_vid")
        assertThat(tracks[0].title).isEqualTo("Hidden Track")
    }

    @Test
    fun `playlistEntries preserves duplicate songs with distinct playlistSetVideoId`() {
        val page =
            json.decodeFromString<BrowseResponse>(
                """
                {
                  "contents": {
                    "musicPlaylistShelfRenderer": {
                      "contents": [
                        {
                          "musicResponsiveListItemRenderer": {
                            "playlistItemData": {"videoId": "dup_vid", "playlistSetVideoId": "set_1"},
                            "flexColumns": [
                              {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Same Song"}]}}},
                              {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Artist"}]}}}
                            ]
                          }
                        },
                        {
                          "musicResponsiveListItemRenderer": {
                            "playlistItemData": {"videoId": "dup_vid", "playlistSetVideoId": "set_2"},
                            "flexColumns": [
                              {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Same Song"}]}}},
                              {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Artist"}]}}}
                            ]
                          }
                        },
                        {
                          "musicResponsiveListItemRenderer": {
                            "playlistItemData": {"videoId": "dup_vid", "playlistSetVideoId": "set_2"},
                            "flexColumns": [
                              {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Same Song"}]}}},
                              {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Artist"}]}}}
                            ]
                          }
                        }
                      ]
                    }
                  }
                }
                """.trimIndent(),
            )
        val entries = page.playlistEntries()
        assertThat(entries.map { it.first }).containsExactly("set:set_1", "set:set_2").inOrder()
        assertThat(entries.map { it.second.id }).containsExactly("dup_vid", "dup_vid")
    }

    @Test
    fun `continuationEntries ignores nested suggestions shelf inside appendContinuationItemsAction`() {
        val page2 =
            json.decodeFromString<BrowseResponse>(
                """
                {
                  "onResponseReceivedActions": [
                    {
                      "appendContinuationItemsAction": {
                        "continuationItems": [
                          ${trackRowJson("song_117", "Song 117", "Artist 117")},
                          {
                            "musicShelfRenderer": {
                              "title": {"runs": [{"text": "Suggestions"}]},
                              "contents": [${trackRowJson("suggested_85", "Suggested", "Random")}]
                            }
                          }
                        ]
                      }
                    }
                  ]
                }
                """.trimIndent(),
            )
        assertThat(page2.continuationEntries().map { it.second.id }).containsExactly("song_117")
    }
}
