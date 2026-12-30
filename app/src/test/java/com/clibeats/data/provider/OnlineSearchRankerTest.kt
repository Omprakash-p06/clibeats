@file:Suppress("ForbiddenImport", "MagicNumber")

package com.clibeats.data.provider

import com.clibeats.data.auth.YouTubeAccountSession
import com.clibeats.data.auth.YouTubeAuthStore
import com.clibeats.data.provider.api.InnerTubeApi
import com.clibeats.data.provider.api.InnerTubeSessionManager
import com.clibeats.data.provider.dto.SearchResponse
import com.clibeats.data.provider.mapper.toTrackList
import com.clibeats.data.provider.youtube.NewPipeExtractorResolver
import com.clibeats.data.provider.youtube.PoTokenGenerator
import com.clibeats.data.provider.youtube.StreamCacheManager
import com.clibeats.domain.provider.ProviderResult
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

class OnlineSearchRankerTest {
    private val json = Json { ignoreUnknownKeys = true }

    private fun songsResponse(vararg tracks: Triple<String, String, String>): SearchResponse {
        val rows =
            tracks.joinToString(",") { (id, title, artist) ->
                """
                {
                  "musicResponsiveListItemRenderer": {
                    "playlistItemData": {"videoId": "$id"},
                    "flexColumns": [
                      {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "$title"}]}}},
                      {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "$artist"}, {"text": " • "}, {"text": "3:22"}]}}}
                    ]
                  }
                }
                """.trimIndent()
            }
        val payload =
            """
            {
              "contents": {
                "tabbedSearchResultsRenderer": {
                  "tabs": [{
                    "tabRenderer": {
                      "content": {
                        "sectionListRenderer": {
                          "contents": [{
                            "musicShelfRenderer": {
                              "title": {"runs": [{"text": "Songs"}]},
                              "contents": [$rows]
                            }
                          }]
                        }
                      }
                    }
                  }]
                }
              }
            }
            """.trimIndent()
        return json.decodeFromString(SearchResponse.serializer(), payload)
    }

    @Test
    fun `online search preserves YouTube Music native order for Blinding Lights without extra calls`() =
        runTest {
            val api = mock<InnerTubeApi>()
            val response =
                songsResponse(
                    Triple("J7p4bzqLvCw", "Blinding Lights", "The Weeknd"),
                    Triple("wyl7ZI60Oyg", "blinding lights (Best Part)", "érror"),
                    Triple("N_tKsE6SAnY", "Blinding Lights", "ordinary mondays"),
                )
            whenever(api.search(any())).thenReturn(response)

            val provider =
                YouTubeMusicProvider(
                    api = api,
                    poTokenGenerator = mock<PoTokenGenerator>(),
                    streamCacheManager = StreamCacheManager(),
                    newPipeExtractorResolver = mock<NewPipeExtractorResolver>(),
                )

            val result = provider.search("Blinding Lights") as ProviderResult.Success
            assertThat(result.data.map { it.id })
                .containsExactly("J7p4bzqLvCw", "wyl7ZI60Oyg", "N_tKsE6SAnY")
                .inOrder()
            assertThat(result.data.first().artist).isEqualTo("The Weeknd")
            verify(api, times(1)).search(any())
        }

    @Test
    fun `signed-in online search always runs anonymously so Google cookies never skew results`() =
        runTest {
            val api = mock<InnerTubeApi>()
            val authStore =
                YouTubeAuthStore().apply {
                    save(
                        YouTubeAccountSession(
                            cookie = "SAPISID=test_sapisid_value",
                            visitorData = "AUTH_VISITOR_SHOULD_NOT_BE_USED",
                            clientVersion = "1.20250101.00.00",
                        ),
                    )
                }
            val sessionManager = InnerTubeSessionManager(authStore)
            val official = songsResponse(Triple("J7p4bzqLvCw", "Blinding Lights", "The Weeknd"))
            whenever(api.searchAnonymous(any(), any())).thenReturn(official)

            val provider =
                YouTubeMusicProvider(
                    api = api,
                    poTokenGenerator = mock<PoTokenGenerator>(),
                    streamCacheManager = StreamCacheManager(),
                    newPipeExtractorResolver = mock<NewPipeExtractorResolver>(),
                    sessionManager = sessionManager,
                    authStore = authStore,
                )

            val result = provider.search("Blinding Lights") as ProviderResult.Success
            assertThat(result.data.map { it.id }).containsExactly("J7p4bzqLvCw")
            assertThat(result.data.first().artist).isEqualTo("The Weeknd")
            verify(api, times(1)).searchAnonymous(any(), any())
            verify(api, times(0)).search(any())
        }

    @Test
    fun `SearchRequest always encodes hl and gl locale fields in serialized JSON`() {
        val req = com.clibeats.data.provider.dto.SearchRequest.forQuery("Yajamana")
        val encoded = json.encodeToString(com.clibeats.data.provider.dto.SearchRequest.serializer(), req)
        assertThat(encoded).contains("\"hl\":")
        assertThat(encoded).contains("\"gl\":")
        assertThat(encoded).contains("\"params\":\"EgWKAQIIAWoMEA4QChADEAQQCRAF\"")
    }

    @Test
    fun `toTrackList extracts Top result musicCardShelfRenderer before secondary shelves`() {
        val payload =
            """
            {
              "contents": {
                "tabbedSearchResultsRenderer": {
                  "tabs": [{
                    "tabRenderer": {
                      "content": {
                        "sectionListRenderer": {
                          "contents": [
                            {
                              "musicCardShelfRenderer": {
                                "title": {"runs": [{"text": "Blinding Lights"}]},
                                "subtitle": {"runs": [{"text": "Song"}, {"text": " • "}, {"text": "The Weeknd"}, {"text": " • "}, {"text": "3:22"}]},
                                "onTap": {"watchEndpoint": {"videoId": "topVid12345"}}
                              }
                            },
                            {
                              "musicShelfRenderer": {
                                "title": {"runs": [{"text": "Songs"}]},
                                "contents": [{
                                  "musicResponsiveListItemRenderer": {
                                    "playlistItemData": {"videoId": "shelfVid678"},
                                    "flexColumns": [
                                      {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Other Song"}]}}},
                                      {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Artist"}, {"text": " • "}, {"text": "3:30"}]}}}
                                    ]
                                  }
                                }]
                              }
                            }
                          ]
                        }
                      }
                    }
                  }]
                }
              }
            }
            """.trimIndent()
        val response = json.decodeFromString(SearchResponse.serializer(), payload)
        val tracks = response.toTrackList()

        assertThat(tracks.map { it.id }).containsExactly("topVid12345", "shelfVid678").inOrder()
        assertThat(tracks.first().title).isEqualTo("Blinding Lights")
        assertThat(tracks.first().artist).isEqualTo("The Weeknd")
    }

    @Test
    fun `toTrackList extracts itemSectionRenderer rows cleanly`() {
        val payload =
            """
            {
              "contents": {
                "tabbedSearchResultsRenderer": {
                  "tabs": [{
                    "tabRenderer": {
                      "content": {
                        "sectionListRenderer": {
                          "contents": [
                            {
                              "itemSectionRenderer": {
                                "contents": [{
                                  "musicResponsiveListItemRenderer": {
                                    "playlistItemData": {"videoId": "itemSec1234"},
                                    "flexColumns": [
                                      {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Yajamana (From \"Yajamana\")"}]}}},
                                      {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Vijay Prakash"}, {"text": " • "}, {"text": "4:03"}]}}}
                                    ]
                                  }
                                }]
                              }
                            }
                          ]
                        }
                      }
                    }
                  }]
                }
              }
            }
            """.trimIndent()
        val response = json.decodeFromString(SearchResponse.serializer(), payload)
        val parsed = response.toTrackList()
        assertThat(parsed.map { it.id }).containsExactly("itemSec1234")
    }
}
