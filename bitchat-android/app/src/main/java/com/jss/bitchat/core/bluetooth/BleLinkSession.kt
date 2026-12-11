package com.jss.bitchat.core.bluetooth

import com.jss.bitchat.core.mesh.PeerId

/**
 * Pure, platform-independent state machine for one BLE link.
 *
 * The session enforces the minimum MTU needed to exchange the 27-byte
 * [BleHandshake] unfragmented, tracks the negotiated logical packet size, and
 * only reports READY after both sides have exchanged compatible handshakes.
 */
class BleLinkSession(
    val localHandshake: BleHandshake,
    val role: BleLinkRole,
    val remoteAddress: String,
    private val minHandshakeMtu: Int = MIN_HANDSHAKE_MTU
) {
    @Volatile
    var state: BleLinkState = BleLinkState.DISCOVERED
        private set

    @Volatile
    var mtu: Int = DEFAULT_ATT_MTU
        private set

    @Volatile
    var remoteHandshake: BleHandshake? = null
        private set

    @Volatile
    var remotePeerId: PeerId? = null
        private set

    @Volatile
    var negotiatedMaxPacketSize: Int = localHandshake.maxLogicalPacketSize
        private set

    @Volatile
    var failureReason: String? = null
        private set

    val isReady: Boolean
        get() = state == BleLinkState.READY

    /**
     * Usable characteristic value size for fragment payloads.
     *
     * Android's ATT write/notification payload is MTU - 3 bytes, and the
     * Bluetooth Core Spec / Android 14 BluetoothGatt hard-caps any single
     * characteristic attribute value at 512 bytes (even when MTU is 517).
     */
    fun usableAttPayloadBytes(): Int {
        return (mtu - ATT_OVERHEAD_BYTES).coerceIn(
            BleFramingConstants.MIN_USABLE_ATT_PAYLOAD_BYTES,
            MAX_GATT_ATTRIBUTE_VALUE_BYTES
        )
    }

    @Synchronized
    fun markConnecting() {
        if (state == BleLinkState.DISCOVERED) {
            state = BleLinkState.CONNECTING
        }
    }

    @Synchronized
    fun onConnected() {
        if (state == BleLinkState.DISCOVERED || state == BleLinkState.CONNECTING) {
            state = BleLinkState.CONNECTED
        }
    }

    @Synchronized
    fun onMtuChanged(newMtu: Int) {
        mtu = maxOf(DEFAULT_ATT_MTU, newMtu)
    }

    /**
     * Produces the local handshake bytes and moves the link into HANDSHAKING.
     *
     * A link whose negotiated MTU is too small to carry the 27-byte handshake
     * is failed instead of silently sending a value the GATT stack will reject.
     */
    @Synchronized
    fun beginHandshake(): Result<ByteArray> {
        if (state == BleLinkState.FAILED) {
            return Result.failure(IllegalStateException(failureReason ?: "Link already failed"))
        }
        if (state != BleLinkState.CONNECTED) {
            return Result.failure(
                IllegalStateException("Cannot begin handshake in state $state; expected CONNECTED")
            )
        }
        if (mtu < minHandshakeMtu) {
            val reason = "Negotiated MTU $mtu is below minimum $minHandshakeMtu required for " +
                "${BleHandshake.WIRE_SIZE_BYTES}-byte handshake"
            fail(reason)
            return Result.failure(IllegalStateException(reason))
        }

        state = BleLinkState.HANDSHAKING
        return Result.success(localHandshake.toByteArray())
    }

    /**
     * Parses and validates the remote handshake.
     *
     * On success the link becomes READY and the remote PeerId becomes the
     * permanent identity for this link. Any incompatibility fails the link.
     */
    @Synchronized
    fun onRemoteHandshake(bytes: ByteArray): HandshakeNegotiationResult {
        if (state == BleLinkState.FAILED) {
            return HandshakeNegotiationResult.Incompatible(
                failureReason ?: "Link already failed"
            )
        }
        if (state == BleLinkState.READY) {
            return HandshakeNegotiationResult.Incompatible("Handshake already completed")
        }
        if (state != BleLinkState.CONNECTED && state != BleLinkState.HANDSHAKING) {
            val reason = "Cannot accept handshake in state $state"
            fail(reason)
            return HandshakeNegotiationResult.Incompatible(reason)
        }
        if (mtu < minHandshakeMtu) {
            val reason = "Negotiated MTU $mtu is below minimum $minHandshakeMtu required for handshake"
            fail(reason)
            return HandshakeNegotiationResult.Incompatible(reason)
        }

        val remote = BleHandshake.fromByteArray(bytes)
        if (remote == null) {
            val reason = "Malformed remote handshake (${bytes.size} bytes)"
            fail(reason)
            return HandshakeNegotiationResult.Incompatible(reason)
        }

        val result = BleHandshakeNegotiator.negotiate(localHandshake, remote)
        when (result) {
            is HandshakeNegotiationResult.Compatible -> {
                remoteHandshake = result.remoteHandshake
                remotePeerId = result.remotePeerId
                negotiatedMaxPacketSize = result.negotiatedMaxPacketSize
                state = BleLinkState.READY
            }

            is HandshakeNegotiationResult.Incompatible -> {
                fail(result.reason)
            }
        }
        return result
    }

    @Synchronized
    fun onDisconnected(reason: String?) {
        state = BleLinkState.DISCONNECTED
        if (reason != null) {
            failureReason = reason
        }
    }

    @Synchronized
    fun fail(reason: String) {
        failureReason = reason
        state = BleLinkState.FAILED
    }

    companion object {
        const val DEFAULT_ATT_MTU: Int = 23
        const val ATT_OVERHEAD_BYTES: Int = 3

        /**
         * Bluetooth Core Spec & Android 14 BluetoothGatt.GATT_MAX_ATTR_LEN cap.
         * Passing >512 bytes to BluetoothGatt.writeCharacteristic throws
         * IllegalArgumentException on Android 14+ when MTU negotiates to 517.
         */
        const val MAX_GATT_ATTRIBUTE_VALUE_BYTES: Int = 512

        /**
         * Minimum MTU for a 27-byte CONTROL write/read/notification.
         *
         * Write/notification max = MTU - 3, so MTU 30 gives exactly 27 usable
         * bytes. The handshake is intentionally unfragmented for MVP bring-up.
         */
        const val MIN_HANDSHAKE_MTU: Int = BleHandshake.WIRE_SIZE_BYTES + ATT_OVERHEAD_BYTES
    }
}
