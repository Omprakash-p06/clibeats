@file:Suppress("ForbiddenImport")

package com.clibeats.data.lyrics

import com.clibeats.domain.model.LyricLine
import com.clibeats.domain.model.Lyrics
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Test
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicInteger

class LyricsTranslatorTest {
    private val sampleLyrics =
        Lyrics.Synced(
            lines =
                listOf(
                    LyricLine(0, 2_000, "誰が袖に咲く幻花"),
                    LyricLine(2_000, 4_000, "ただそこに藍を落とした"),
                    LyricLine(4_000, 6_000, "選ばれなければ 選べばいい"),
                ),
            source = "LRCLIB",
        )

    private fun readFormQ(request: Request): String {
        val buf = Buffer()
        request.body?.writeTo(buf)
        val raw = buf.readUtf8()
        return raw.removePrefix("q=").let { URLDecoder.decode(it, StandardCharsets.UTF_8.name()) }
    }

    private fun jsonResponse(
        request: Request,
        code: Int,
        body: String,
    ): Response =
        Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message(if (code == 200) "OK" else "ERR")
            .body(body.toResponseBody("application/json".toMediaType()))
            .build()

    @Test
    fun `falls back immediately to alternate endpoint when primary returns HTTP 429`() =
        runTest {
            val hits = mutableListOf<String>()
            val client =
                OkHttpClient.Builder().addInterceptor { chain ->
                    val req = chain.request()
                    val url = req.url.toString()
                    hits += "${req.url.host}:${req.url.queryParameter("client")}:${req.url.queryParameter("dt")}"
                    when {
                        req.url.host == "translate.googleapis.com" && req.url.queryParameter("client") == "at" ->
                            jsonResponse(req, 429, "Too Many Requests")
                        req.url.queryParameter("dt") == "t" ->
                            jsonResponse(
                                req,
                                200,
                                """[[["Phantom flower\n","a\n"],["Dropped indigo\n","b\n"],["Just choose","c"]]]""",
                            )
                        req.url.queryParameter("dt") == "rm" ->
                            jsonResponse(
                                req,
                                200,
                                """[[[null,null,null,"Dare ga sode ¦ tada soko ni ¦ eraba renakereba"]]]""",
                            )
                        else -> jsonResponse(req, 404, "")
                    }
                }.build()

            val translator = LyricsTranslator(client)
            val result = translator.enrich(sampleLyrics, translate = true, pronounce = true, targetLanguage = "en")
            val synced = result as Lyrics.Synced

            assertThat(synced.lines.map { it.translation }).containsExactly(
                "Phantom flower",
                "Dropped indigo",
                "Just choose",
            ).inOrder()
            assertThat(synced.lines.map { it.pronunciation }).containsExactly(
                "Dare ga sode",
                "tada soko ni",
                "eraba renakereba",
            ).inOrder()
            assertThat(hits.any { it.startsWith("translate.google.com:at:") }).isTrue()
        }

    @Test
    fun `falls back to clients5 when all translate_a single endpoints return 429`() =
        runTest {
            val client =
                OkHttpClient.Builder().addInterceptor { chain ->
                    val req = chain.request()
                    if (req.url.host == "clients5.google.com") {
                        jsonResponse(req, 200, """[["Line one\nLine two\nLine three","ja"]]""")
                    } else {
                        jsonResponse(req, 429, "Too Many Requests")
                    }
                }.build()

            val translator = LyricsTranslator(client)
            val result =
                translator.enrich(sampleLyrics, translate = true, pronounce = false, targetLanguage = "en")
                    as Lyrics.Synced

            assertThat(result.lines.map { it.translation }).containsExactly("Line one", "Line two", "Line three")
                .inOrder()
        }

    @Test
    fun `recursively halves mismatched batch instead of flooding one request per line`() =
        runTest {
            val requestCount = AtomicInteger(0)
            val fourLines =
                Lyrics.Synced(
                    lines =
                        listOf(
                            LyricLine(0, 1_000, "一番目の行"),
                            LyricLine(1_000, 2_000, "二番目の行"),
                            LyricLine(2_000, 3_000, "三番目の行"),
                            LyricLine(3_000, 4_000, "四番目の行"),
                        ),
                )
            val client =
                OkHttpClient.Builder().addInterceptor { chain ->
                    val req = chain.request()
                    requestCount.incrementAndGet()
                    val q = readFormQ(req)
                    val inputLines = q.split('\n')
                    // Simulate Google merging lines only on the 4-line batch; 2-line halves succeed cleanly.
                    val body =
                        if (inputLines.size == 4) {
                            """[[["Merged line one and two\nLine three\nLine four","x"]]]"""
                        } else {
                            val translated = inputLines.joinToString("\n") { "EN:$it" }
                            """[[["${translated.replace("\n", "\\n")}","x"]]]"""
                        }
                    jsonResponse(req, 200, body)
                }.build()

            val translator = LyricsTranslator(client)
            val result =
                translator.enrich(fourLines, translate = true, pronounce = false, targetLanguage = "en")
                    as Lyrics.Synced

            assertThat(result.lines.map { it.translation }).containsExactly(
                "EN:一番目の行",
                "EN:二番目の行",
                "EN:三番目の行",
                "EN:四番目の行",
            ).inOrder()
            // 1 initial 4-line call + 2 half-batch calls = 3 total (never 1 + 4 single-line calls).
            assertThat(requestCount.get()).isEqualTo(3)
        }

    @Test
    fun `romanize accepts pipe separator normalization and multi-segment responses`() =
        runTest {
            val client =
                OkHttpClient.Builder().addInterceptor { chain ->
                    val req = chain.request()
                    jsonResponse(
                        req,
                        200,
                        """[[[null,null,null,"Dare ga sode | "],[null,null,null,"tada soko ni | eraba renakereba"]]]""",
                    )
                }.build()

            val translator = LyricsTranslator(client)
            val result =
                translator.enrich(sampleLyrics, translate = false, pronounce = true, targetLanguage = "en")
                    as Lyrics.Synced

            assertThat(result.lines.map { it.pronunciation }).containsExactly(
                "Dare ga sode",
                "tada soko ni",
                "eraba renakereba",
            ).inOrder()
        }

    @Test
    fun `enrichProgressively emits translations and pronunciations as each finishes`() =
        runTest {
            val client =
                OkHttpClient.Builder().addInterceptor { chain ->
                    val req = chain.request()
                    if (req.url.queryParameter("dt") == "t") {
                        jsonResponse(req, 200, """[[["One\nTwo\nThree","x"]]]""")
                    } else {
                        jsonResponse(req, 200, """[[[null,null,null,"ichi ¦ ni ¦ san"]]]""")
                    }
                }.build()

            val translator = LyricsTranslator(client)
            val emissions =
                translator.enrichProgressively(
                    sampleLyrics,
                    translate = true,
                    pronounce = true,
                    targetLanguage = "en",
                ).toList()

            assertThat(emissions).hasSize(2)
            val finalSynced = emissions.last().lyrics as Lyrics.Synced
            assertThat(finalSynced.lines.map { it.translation }).containsExactly("One", "Two", "Three").inOrder()
            assertThat(finalSynced.lines.map { it.pronunciation }).containsExactly("ichi", "ni", "san").inOrder()
            assertThat(emissions.last().fromOnline).isTrue()
        }
}
