@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.jss.bitchat.core.bluetooth

import com.jss.bitchat.core.mesh.PeerId
import com.jss.bitchat.core.protocol.PacketType
import com.jss.bitchat.core.protocol.ProtocolLimits
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GattQueueAndHandshakeTest {

    private val peerA = PeerId("11111111111111111111111111111111")
    private val peerB = PeerId("22222222222222222222222222222222")

    @Test
    fun `GattOperationQueue serializes concurrent operations one at a time`() = runTest {
        val queue = GattOperationQueue(defaultTimeoutMs = 2_000L)
        val events = mutableListOf<String>()

        val job1 = async {
            queue.enqueue(GattOpType.REQUEST_MTU) {
                events.add("start-mtu")
                true
            }
        }
        runCurrent()

        val job2 = async {
            queue.enqueue(GattOpType.DISCOVER_SERVICES) {
                events.add("start-discover")
                true
            }
        }
        runCurrent()

        // Second operation must NOT initiate while first is pending
        assertEquals(listOf("start-mtu"), events)

        // Complete first operation
        assertTrue(queue.completeActive(GattOpType.REQUEST_MTU, result = GattOpResult.Success(mtu = 247)))
        runCurrent()

        assertEquals(GattOpResult.Success(mtu = 247), job1.await())
        assertEquals(listOf("start-mtu", "start-discover"), events)

        assertTrue(queue.completeActive(GattOpType.DISCOVER_SERVICES, result = GattOpResult.Success()))
        assertEquals(GattOpResult.Success(), job2.await())
    }

    @Test
    fun `GattOperationQueue rejects mismatched callback correlation keys`() = runTest {
        val queue = GattOperationQueue(defaultTimeoutMs = 2_000L)
        val rxUuid = BleUuids.RX_CHARACTERISTIC_UUID
        val wrongUuid = BleUuids.TX_CHARACTERISTIC_UUID

        val op = async {
            queue.enqueue(GattOpType.WRITE_CHARACTERISTIC, correlationKey = rxUuid) {
                true
            }
        }
        runCurrent()

        // Callback for wrong characteristic must be ignored
        assertFalse(
            queue.completeActive(
                GattOpType.WRITE_CHARACTERISTIC,
                correlationKey = wrongUuid,
                result = GattOpResult.Success()
            )
        )
        assertFalse(op.isCompleted)

        // Matching characteristic completes the operation
        assertTrue(
            queue.completeActive(
                GattOpType.WRITE_CHARACTERISTIC,
                correlationKey = rxUuid,
                result = GattOpResult.Success()
            )
        )
        assertEquals(GattOpResult.Success(), op.await())
    }

    @Test
    fun `GattOperationQueue times out stalled operation and advances queue`() = runTest {
        val queue = GattOperationQueue(defaultTimeoutMs = 1_000L)
        val op1 = async {
            queue.enqueue(GattOpType.WRITE_CHARACTERISTIC, timeoutMs = 1_000L) { true }
        }
        val op2 = async {
            delay(10)
            queue.enqueue(GattOpType.READ_CHARACTERISTIC) { true }
        }

        advanceTimeBy(1_001L)
        runCurrent()

        assertEquals(GattOpResult.Timeout(GattOpType.WRITE_CHARACTERISTIC), op1.await())

        // Queue remains healthy for subsequent operation
        assertTrue(queue.completeActive(GattOpType.READ_CHARACTERISTIC, result = GattOpResult.Success()))
        assertEquals(GattOpResult.Success(), op2.await())
    }

    @Test
    fun `GattOperationQueue cancels active and queued operations on disconnect`() = runTest {
        val queue = GattOperationQueue(defaultTimeoutMs = 5_000L)
        val initiated = mutableListOf<GattOpType>()

        val op1 = async {
            queue.enqueue(GattOpType.WRITE_DESCRIPTOR) {
                initiated.add(GattOpType.WRITE_DESCRIPTOR)
                true
            }
        }
        runCurrent()

        val op2 = async {
            queue.enqueue(GattOpType.WRITE_CHARACTERISTIC) {
                initiated.add(GattOpType.WRITE_CHARACTERISTIC)
                true
            }
        }
        runCurrent()

        queue.cancelAll("GATT disconnected")
        runCurrent()

        assertTrue(queue.isClosed())
        assertTrue(op1.await() is GattOpResult.Cancelled)
        assertTrue(op2.await() is GattOpResult.Cancelled)
        assertEquals(listOf(GattOpType.WRITE_DESCRIPTOR), initiated)
    }

    @Test
    fun `BleHandshake binary round-trip encodes 27 bytes accurately`() {
        val handshake = BleHandshake(
            protocolVersion = ProtocolLimits.PROTOCOL_VERSION,
            framingVersion = 1,
            supportedPacketTypesMask = BleHandshakeCapabilities.PACKET_TYPES_ALL_V1,
            capabilityFlags = BleHandshakeCapabilities.CAPABILITY_CAN_RELAY,
            maxLogicalPacketSize = ProtocolLimits.DEFAULT_MAX_PACKET_SIZE_BYTES,
            peerId = peerA
        )

        val bytes = handshake.toByteArray()
        assertEquals(BleHandshake.WIRE_SIZE_BYTES, bytes.size)

        val decoded = BleHandshake.fromByteArray(bytes)
        assertNotNull(decoded)
        assertEquals(handshake, decoded)
        assertTrue(decoded!!.supportsPacketType(PacketType.DATA))
        assertTrue(decoded.supportsPacketType(PacketType.ACK))
        assertTrue(decoded.supportsPacketType(PacketType.CONTROL))

        // Invalid magic or truncated bytes return null safely
        assertNull(BleHandshake.fromByteArray(bytes.copyOfRange(0, 10)))
        val badMagic = bytes.copyOf().apply { this[0] = 0x00 }
        assertNull(BleHandshake.fromByteArray(badMagic))
    }

    @Test
    fun `BleHandshakeNegotiator validates compatibility, rejects self-peer and bad versions`() {
        val local = BleHandshake(peerId = peerA, maxLogicalPacketSize = 4096)
        val compatibleRemote = BleHandshake(peerId = peerB, maxLogicalPacketSize = 2048)

        val ok = BleHandshakeNegotiator.negotiate(local, compatibleRemote)
        assertTrue(ok is HandshakeNegotiationResult.Compatible)
        ok as HandshakeNegotiationResult.Compatible
        assertEquals(peerB, ok.remotePeerId)
        assertEquals(2048, ok.negotiatedMaxPacketSize)

        // Reject self-connection
        val self = BleHandshakeNegotiator.negotiate(local, local.copy())
        assertTrue(self is HandshakeNegotiationResult.Incompatible)

        // Reject unsupported protocol version
        val badVersion = BleHandshakeNegotiator.negotiate(
            local,
            compatibleRemote.copy(protocolVersion = 2)
        )
        assertTrue(badVersion is HandshakeNegotiationResult.Incompatible)

        // Reject unsupported framing version
        val badFraming = BleHandshakeNegotiator.negotiate(
            local,
            compatibleRemote.copy(framingVersion = 9)
        )
        assertTrue(badFraming is HandshakeNegotiationResult.Incompatible)

        // Reject tiny packet size smaller than header
        val tinySize = BleHandshakeNegotiator.negotiate(
            local,
            compatibleRemote.copy(maxLogicalPacketSize = 32)
        )
        assertTrue(tinySize is HandshakeNegotiationResult.Incompatible)
    }
}
