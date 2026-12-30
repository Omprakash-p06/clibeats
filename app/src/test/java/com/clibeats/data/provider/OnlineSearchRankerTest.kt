@file:Suppress("ForbiddenImport", "MagicNumber")

package com.clibeats.data.provider

import com.clibeats.data.provider.dto.SearchResponse
import com.clibeats.data.provider.mapper.toTrackList
import com.clibeats.domain.model.Track
import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.json.Json
import org.junit.Test

class OnlineSearchRankerTest {
    private val json = Json { ignoreUnknownKeys = true }

    private fun ytTrack(
        id: String,
        title: String,
        artist: String = "Artist",
        album: String = "",
        isVideo: Boolean = false,
    ) = Track(
        id = id,
        title = title,
        artist = artist,
        album = album,
        durationMs = 240_000L,
        artworkUrl = null,
        streamUrl = null,
        providerId = "youtube_music",
        isVideo = isVideo,
    )

    @Test
    fun `exact movie title song ranks first ahead of other movie songs and slowed noise`() {
        val raw =
            listOf(
                ytTrack("s1", "Srigandada Gombe", "Rajesh Krishnan & K.S.Chitra", "Yejamana"),
                ytTrack("s2", "Yajamana (Slowed + Reverb)", "Lofi Mix", ""),
                ytTrack("s3", "Yajamana (From \"Yajamana\")", "V. Harikrishna & Vijay Prakash", "Yajamana"),
                ytTrack("s4", "Namma Maneyalli", "Rajesh Krishnan", "Yejamana"),
                ytTrack("s5", "Ondu Munjane (From \"Yajamana\")", "Sonu Nigam", "Yajamana"),
            )

        val ranked = OnlineSearchRanker.rank("Yajamana", raw)

        assertThat(ranked.first().id).isEqualTo("s3")
        assertThat(ranked.last().id).isEqualTo("s2")
    }

    @Test
    fun `hasStrongTitleMatch detects when filtered Songs results missed the queried song`() {
        val unrelated =
            listOf(
                ytTrack("1", "Srigandada Gombe", "Rajesh Krishnan", "Yejamana"),
                ytTrack("2", "Namma Maneyalli", "Rajesh Krishnan", "Yejamana"),
            )
        assertThat(OnlineSearchRanker.hasStrongTitleMatch("Yajamana", unrelated)).isFalse()

        val withExact = unrelated + ytTrack("3", "Yajamana (From \"Yajamana\")", "Vijay Prakash")
        assertThat(OnlineSearchRanker.hasStrongTitleMatch("Yajamana", withExact)).isTrue()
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
                                "title": {"runs": [{"text": "Yajamana"}]},
                                "subtitle": {"runs": [{"text": "Song"}, {"text": " • "}, {"text": "Vijay Prakash"}, {"text": " • "}, {"text": "4:03"}]},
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
        assertThat(tracks.first().title).isEqualTo("Yajamana")
        assertThat(tracks.first().artist).isEqualTo("Vijay Prakash")
    }

    @Test
    fun `toTrackList extracts itemSectionRenderer rows and ranker demotes 29-min jukeboxes`() {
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

        val jukebox =
            ytTrack("jb1", "Yajamana Kannada Movie Songs - Video Jukebox", "SGV")
                .copy(durationMs = 29 * 60_000L, isVideo = true)
        val ranked = OnlineSearchRanker.rank("Yajamana", listOf(jukebox, parsed.first()))
        assertThat(ranked.first().id).isEqualTo("itemSec1234")
    }
}
