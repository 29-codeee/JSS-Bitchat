package com.jss.bitchat.core.bluetooth

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReconnectBackoffTest {

    @Test
    fun `reconnect delay grows and caps`() {
        val backoff = ReconnectBackoff(
            initialDelayMs = 100L,
            maxDelayMs = 1_000L,
            multiplier = 2.0,
            jitterRatio = 0.0
        )

        assertEquals(100L, backoff.delayForAttempt(1))
        assertEquals(200L, backoff.delayForAttempt(2))
        assertEquals(400L, backoff.delayForAttempt(3))
        assertEquals(800L, backoff.delayForAttempt(4))
        assertEquals(1_000L, backoff.delayForAttempt(5))
        assertEquals(1_000L, backoff.delayForAttempt(50))
    }

    @Test
    fun `jitter remains bounded`() {
        val backoff = ReconnectBackoff(
            initialDelayMs = 1_000L,
            maxDelayMs = 30_000L,
            multiplier = 2.0,
            jitterRatio = 0.2
        )

        repeat(100) {
            assertTrue(backoff.delayForAttempt(1) in 800L..1_200L)
            assertTrue(backoff.delayForAttempt(2) in 1_600L..2_400L)
        }
    }

    @Test(expected = IllegalArgumentException::class)
    fun `rejects attempt zero`() {
        ReconnectBackoff(jitterRatio = 0.0).delayForAttempt(0)
    }
}
