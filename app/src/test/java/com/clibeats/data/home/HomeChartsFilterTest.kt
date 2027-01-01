package com.clibeats.data.home

import com.clibeats.domain.model.CollectionKind
import com.clibeats.domain.model.HomeItem
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class HomeChartsFilterTest {
    private fun chart(
        id: String,
        title: String,
        subtitle: String = "YouTube Music",
    ) = HomeItem.Collection(
        browseId = id,
        title = title,
        subtitle = subtitle,
        artworkUrl = null,
        kind = CollectionKind.PLAYLIST,
    )

    @Test
    fun `india user with kannada japanese english hindi hides haryanvi punjabi tamil weekly videos`() {
        val picked =
            setOf(
                HomeLanguage.KANNADA,
                HomeLanguage.JAPANESE,
                HomeLanguage.ENGLISH,
                HomeLanguage.HINDI,
            )
        val cards =
            listOf(
                chart("1", "Top Songs - Global"),
                chart("2", "Trending - Global"),
                chart("3", "Top Songs - India"),
                chart("4", "Daily Top Music Videos - India"),
                chart("5", "Top 50 - Global", "Spotify · 50 songs"),
                chart("6", "Top 50 - India", "Spotify · 50 songs"),
                chart("7", "Top 50 - Japan", "Spotify · 50 songs"),
                chart("8", "Top Weekly Videos - Kannada"),
                chart("9", "Top Weekly Videos - Hindi"),
                chart("10", "Top Weekly Videos - Haryanvi"),
                chart("11", "Top Weekly Videos - Punjabi"),
                chart("12", "Top Weekly Videos - Tamil"),
                chart("13", "Top Weekly Videos - Telugu"),
            )

        val filtered = HomeFeedRepository.filterChartCards(cards, picked, homeCountryName = "India")
        val titles = filtered.map { it.title }

        assertThat(titles).containsExactly(
            "Top Songs - Global",
            "Trending - Global",
            "Top Songs - India",
            "Daily Top Music Videos - India",
            "Top 50 - Global",
            "Top 50 - India",
            "Top 50 - Japan",
            "Top Weekly Videos - Kannada",
            "Top Weekly Videos - Hindi",
        ).inOrder()
    }

    @Test
    fun `no languages selected keeps global and country charts while hiding regional language weekly videos`() {
        val cards =
            listOf(
                chart("1", "Top Songs - Global"),
                chart("2", "Top Songs - India"),
                chart("3", "Top 50 - Global", "Spotify · 50 songs"),
                chart("4", "Top 50 - India", "Spotify · 50 songs"),
                chart("5", "Top Weekly Videos - Haryanvi"),
                chart("6", "Top Weekly Videos - Punjabi"),
                chart("7", "Top Weekly Videos - Tamil"),
            )

        val filtered = HomeFeedRepository.filterChartCards(cards, emptySet(), homeCountryName = "India")
        assertThat(filtered.map { it.title }).containsExactly(
            "Top Songs - Global",
            "Top Songs - India",
            "Top 50 - Global",
            "Top 50 - India",
        ).inOrder()
    }
}
