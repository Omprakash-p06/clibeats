package com.clibeats.data.provider.youtube

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import okio.ByteString.Companion.toByteString
import org.junit.Test

class BotGuardPoTokenTest {
    @Test
    fun `stringToU8 and u8ToBase64 round-trip web-safe base64`() {
        assertThat(BotGuardPoTokenUtil.stringToU8("ABC")).isEqualTo("new Uint8Array([65,66,67])")
        assertThat(BotGuardPoTokenUtil.u8ToBase64("65,66,67")).isEqualTo("QUJD")
        // Verify '+' and '/' become '-' and '_'
        assertThat(BotGuardPoTokenUtil.u8ToBase64("251,239,255")).isEqualTo("--__")
    }

    @Test
    fun `parseIntegrityTokenData decodes token bytes and expiration seconds`() {
        val raw = """["QUJD", 43200]"""
        val (u8, ttl) = BotGuardPoTokenUtil.parseIntegrityTokenData(raw)
        assertThat(u8).isEqualTo("new Uint8Array([65,66,67])")
        assertThat(ttl).isEqualTo(43200L)
    }

    @Test
    fun `parseChallengeData handles scrambled +97 payload`() {
        val plain = """["msg1",["script"],null,"hash1","prog1","W.bg",null,"blob1"]"""
        val scrambledBytes = plain.toByteArray(Charsets.UTF_8).map { (it - 97).toByte() }.toByteArray()
        val encoded = scrambledBytes.toByteString().base64().replace("+", "-").replace("/", "_")
        val parsed = BotGuardPoTokenUtil.parseChallengeData("""[null,"$encoded"]""")
        assertThat(parsed).contains(""""messageId":"msg1"""")
        assertThat(parsed).contains(""""program":"prog1"""")
        assertThat(parsed).contains(""""globalName":"W.bg"""")
    }

    @Test
    fun `PoTokenGenerator reuses one minter across tracks for same session`() =
        runTest {
            var created = 0
            val mintedIds = mutableListOf<String>()
            val fakeMinter =
                object : PoTokenMinter {
                    override val isExpired = false
                    override val isDead = false

                    override suspend fun generatePoToken(identifier: String): String {
                        mintedIds += identifier
                        return "pot_$identifier"
                    }

                    override fun close() = Unit
                }
            val gen =
                PoTokenGenerator(createMinter = {
                    created++
                    fakeMinter
                })

            val first = gen.getPoToken("t1", videoOrVisitorHint = "vid1", sessionId = "sessA", visitorData = "visA")
            val second = gen.getPoToken("t2", videoOrVisitorHint = "vid2", sessionId = "sessA", visitorData = "visA")

            assertThat(created).isEqualTo(1)
            assertThat(first?.poToken).isEqualTo("pot_sessA")
            assertThat(first?.streamingDataPoToken).isEqualTo("pot_vid1")
            assertThat(second?.poToken).isEqualTo("pot_sessA")
            assertThat(second?.streamingDataPoToken).isEqualTo("pot_vid2")
            assertThat(mintedIds).containsExactly("sessA", "vid1", "vid2").inOrder()
        }

    @Test
    fun `PoTokenGenerator applies failure cooldown so retries do not spin WebView`() =
        runTest {
            var now = 1_000L
            var attempts = 0
            val gen =
                PoTokenGenerator(
                    createMinter = {
                        attempts++
                        throw PoTokenException("network down")
                    },
                    clockMs = { now },
                )

            assertThat(gen.getPoToken("t1", "vid1", sessionId = "vis1")).isNull()
            // Immediate retry during 60s cooldown must NOT recreate WebView.
            now += 10_000L
            assertThat(gen.getPoToken("t2", "vid2", sessionId = "vis1")).isNull()
            assertThat(attempts).isEqualTo(1)

            // After cooldown expires, a fresh attempt is permitted.
            now += PoTokenGenerator.FAILURE_COOLDOWN_MS
            assertThat(gen.getPoToken("t3", "vid3", sessionId = "vis1")).isNull()
            assertThat(attempts).isEqualTo(2)

            // Explicit invalidate clears cooldown immediately.
            gen.invalidate()
            assertThat(gen.getPoToken("t4", "vid4", sessionId = "vis1")).isNull()
            assertThat(attempts).isEqualTo(3)
        }
}
