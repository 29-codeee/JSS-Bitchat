package com.jss.bitchat.core.bluetooth

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Type of asynchronous Android BLE GATT operation executed on a connection.
 */
enum class GattOpType {
    DISCOVER_SERVICES,
    REQUEST_MTU,
    WRITE_CHARACTERISTIC,
    WRITE_DESCRIPTOR,
    READ_CHARACTERISTIC
}

/**
 * Outcome of a serialized GATT operation.
 */
sealed interface GattOpResult {
    data class Success(
        val status: Int = 0,
        val value: ByteArray? = null,
        val mtu: Int? = null
    ) : GattOpResult {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (javaClass != other?.javaClass) return false
            other as Success
            if (status != other.status) return false
            if (value != null) {
                if (other.value == null) return false
                if (!value.contentEquals(other.value)) return false
            } else if (other.value != null) return false
            if (mtu != other.mtu) return false
            return true
        }

        override fun hashCode(): Int {
            var result = status
            result = 31 * result + (value?.contentHashCode() ?: 0)
            result = 31 * result + (mtu ?: 0)
            return result
        }
    }

    data class Failure(val status: Int, val reason: String) : GattOpResult
    data class Timeout(val opType: GattOpType) : GattOpResult
    data class Cancelled(val reason: String) : GattOpResult
}

/**
 * Per-connection serializing queue for asynchronous Android GATT operations.
 *
 * Guarantees at most one outstanding GATT operation on a link at any instant,
 * correlates completion callbacks safely by operation type and optional key,
 * applies per-operation timeouts, and cancels pending work on disconnect.
 */
class GattOperationQueue(
    private val defaultTimeoutMs: Long = 5_000L
) {
    private data class ActiveOperation(
        val opType: GattOpType,
        val correlationKey: Any?,
        val deferred: CompletableDeferred<GattOpResult>
    )

    private val executionMutex = Mutex()
    private val stateLock = Any()
    private var activeOperation: ActiveOperation? = null
    private var closed = false
    private var closeReason = "Queue closed"

    /**
     * Enqueues a GATT operation and suspends until its matching callback completes,
     * times out, or is cancelled.
     *
     * [initiate] should trigger the underlying Android BluetoothGatt call and return
     * `true` if the stack accepted initiation, or `false` if initiation failed immediately.
     */
    suspend fun enqueue(
        opType: GattOpType,
        correlationKey: Any? = null,
        timeoutMs: Long = defaultTimeoutMs,
        initiate: () -> Boolean
    ): GattOpResult {
        return executionMutex.withLock {
            val existingCloseReason = synchronized(stateLock) {
                if (closed) closeReason else null
            }
            if (existingCloseReason != null) {
                return@withLock GattOpResult.Cancelled(existingCloseReason)
            }

            val deferred = CompletableDeferred<GattOpResult>()
            val pending = ActiveOperation(opType, correlationKey, deferred)

            synchronized(stateLock) {
                if (closed) {
                    return@withLock GattOpResult.Cancelled(closeReason)
                }
                activeOperation = pending
            }

            val initiated = try {
                initiate()
            } catch (t: Throwable) {
                clearIfSame(pending)
                return@withLock GattOpResult.Failure(-1, "GATT initiation threw ${t.javaClass.simpleName}: ${t.message}")
            }

            if (!initiated) {
                clearIfSame(pending)
                return@withLock GattOpResult.Failure(-1, "Failed to initiate GATT operation $opType")
            }

            try {
                withTimeoutOrNull(timeoutMs) {
                    deferred.await()
                } ?: run {
                    clearIfSame(pending)
                    GattOpResult.Timeout(opType)
                }
            } finally {
                clearIfSame(pending)
            }
        }
    }

    /**
     * Called from BluetoothGattCallback when a GATT operation finishes.
     *
     * @return true if the callback matched the active operation and completed it.
     */
    fun completeActive(
        opType: GattOpType,
        correlationKey: Any? = null,
        result: GattOpResult
    ): Boolean {
        val target = synchronized(stateLock) {
            val current = activeOperation ?: return false
            if (current.opType != opType) return false
            if (current.correlationKey != null &&
                correlationKey != null &&
                current.correlationKey != correlationKey
            ) {
                return false
            }
            activeOperation = null
            current
        }
        return target.deferred.complete(result)
    }

    /**
     * Cancels the currently active operation and rejects future queued operations,
     * typically invoked on link disconnect.
     */
    fun cancelAll(reason: String = "Link disconnected") {
        val active = synchronized(stateLock) {
            closed = true
            closeReason = reason
            val current = activeOperation
            activeOperation = null
            current
        }
        active?.deferred?.complete(GattOpResult.Cancelled(reason))
    }

    fun isClosed(): Boolean = synchronized(stateLock) { closed }

    private fun clearIfSame(expected: ActiveOperation) {
        synchronized(stateLock) {
            if (activeOperation === expected) {
                activeOperation = null
            }
        }
    }
}
