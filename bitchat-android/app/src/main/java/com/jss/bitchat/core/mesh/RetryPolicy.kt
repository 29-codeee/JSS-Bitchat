package com.jss.bitchat.core.mesh

import kotlin.math.pow
import kotlin.math.roundToLong
import kotlin.random.Random

/**
 * Bounded exponential backoff with jitter for end-to-end message retries.
 *
 * The first retry waits [initialDelayMs]; every later retry multiplies the
 * delay by [multiplier], capped at [maxDelayMs]. Jitter spreads retries from
 * multiple nodes so a reconnect or partition does not create a synchronized
 * retry storm.
 *
 * Retry volume itself is bounded by [AckManager.maxRetries]; this class only
 * decides how long each retry waits.
 */
class RetryPolicy(
    private val initialDelayMs: Long = 1_000L,
    private val maxDelayMs: Long = 30_000L,
    private val multiplier: Double = 2.0,
    private val jitterRatio: Double = 0.2,
    private val random: Random = Random.Default
) {
    init {
        require(initialDelayMs > 0L) { "initialDelayMs must be positive" }
        require(maxDelayMs >= initialDelayMs) { "maxDelayMs must be >= initialDelayMs" }
        require(multiplier >= 1.0) { "multiplier must be >= 1.0" }
        require(jitterRatio in 0.0..1.0) { "jitterRatio must be between 0.0 and 1.0" }
    }

    /**
     * Delay before retry number [retryNumber], where 1 is the first retry after
     * the initial transmission.
     */
    fun delayBeforeRetry(retryNumber: Int): Long {
        require(retryNumber >= 1) { "retryNumber must be >= 1" }
        val exponent = (retryNumber - 1).coerceAtMost(MAX_EXPONENT)
        val base = (initialDelayMs * multiplier.pow(exponent))
            .coerceAtMost(maxDelayMs.toDouble())
        if (jitterRatio == 0.0) return base.roundToLong()

        val jitter = (base * jitterRatio).roundToLong().coerceAtLeast(1L)
        val jittered = base.roundToLong() + random.nextLong(-jitter, jitter + 1)
        return jittered.coerceIn(1L, maxDelayMs)
    }

    private companion object {
        const val MAX_EXPONENT = 30
    }
}
