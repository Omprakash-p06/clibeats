package com.clibeats.data.provider

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Test

class SearchPriorityTest {
    @Test
    fun foregroundGoesFirstAndMatchingConcurrencyIsBounded() =
        runTest {
            val gate = SearchPriority()
            val release = CompletableDeferred<Unit>()
            val active = launch { gate.run { release.await() } }
            var started = 0
            val finish = CompletableDeferred<Unit>()
            val jobs =
                List(5) {
                    async(PlaylistMatching) {
                        gate.run {
                            started++
                            finish.await()
                        }
                    }
                }
            yield()
            assertEquals(0, started)
            release.complete(Unit)
            active.join()
            yield()
            assertEquals(2, started)
            finish.complete(Unit)
            jobs.awaitAll()
            assertEquals(5, started)
        }
}
