package com.jss.bitchat.core.mesh

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RetryPolicyTest {

    @Test
    fun `delay grows exponentially with the retry number`() {
        val policy = RetryPolicy(
            initialDelayMs = 100L,
            maxDelayMs = 10_000L,
            multiplier = 2.0,
            jitterRatio = 0.0
        )

        assertEquals(100L, policy.delayBeforeRetry(1))
        assertEquals(200L, policy.delayBeforeRetry(2))
        assertEquals(400L, policy.delayBeforeRetry(3))
        assertEquals(800L, policy.delayBeforeRetry(4))
    }

    @Test
    fun `delay is capped at maxDelayMs`() {
        val policy = RetryPolicy(
            initialDelayMs = 1_000L,
            maxDelayMs = 3_000L,
            multiplier = 2.0,
            jitterRatio = 0.0
        )

        assertEquals(1_000L, policy.delayBeforeRetry(1))
        assertEquals(2_000L, policy.delayBeforeRetry(2))
        assertEquals(3_000L, policy.delayBeforeRetry(3))
        assertEquals(3_000L, policy.delayBeforeRetry(20))
    }

    @Test
    fun `jitter stays inside the configured ratio`() {
        val policy = RetryPolicy(
            initialDelayMs = 1_000L,
            maxDelayMs = 30_000L,
            multiplier = 2.0,
            jitterRatio = 0.2
        )

        repeat(100) {
            assertTrue(policy.delayBeforeRetry(1) in 800L..1_200L)
            assertTrue(policy.delayBeforeRetry(2) in 1_600L..2_400L)
        }
    }

    @Test(expected = IllegalArgumentException::class)
    fun `rejects retry number zero`() {
        RetryPolicy(jitterRatio = 0.0).delayBeforeRetry(0)
    }
}
