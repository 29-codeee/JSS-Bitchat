package com.jss.bitchat.core.bluetooth

import kotlin.math.pow
import kotlin.math.roundToLong
import kotlin.random.Random

/**
 * Exponential backoff with jitter for reconnecting to the same BLE address.
 *
 * Android BLE address values may rotate, so this backoff only throttles retries
 * to a known address. Discovery remains the primary way new addresses appear.
 */
class ReconnectBackoff(
    private val initialDelayMs: Long = 500L,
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
     * Delay before reconnect attempt [attempt], where 1 is the first retry.
     */
    fun delayForAttempt(attempt: Int): Long {
        require(attempt >= 1) { "attempt must be >= 1" }
        val exponent = (attempt - 1).coerceAtMost(MAX_EXPONENT)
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
