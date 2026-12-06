package com.jss.bitchat.core.bluetooth

import com.jss.bitchat.core.mesh.PeerId
import com.jss.bitchat.core.protocol.MeshPacket
import com.jss.bitchat.core.protocol.PacketCodec
import com.jss.bitchat.core.protocol.PacketIdGenerator
import com.jss.bitchat.core.protocol.PacketType
import com.jss.bitchat.core.protocol.ProtocolLimits
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class BleFramingTest {

    private lateinit var fragmenter: FrameFragmenter
    private lateinit var reassembler: FrameReassembler
    private var currentTimeMs = 1_000L

    private val peerA = PeerId("11111111111111111111111111111111")
    private val peerB = PeerId("22222222222222222222222222222222")

    @Before
    fun setUp() {
        currentTimeMs = 1_000L
        fragmenter = FrameFragmenter()
        reassembler = FrameReassembler(timeProvider = { currentTimeMs })
    }

    @Test
    fun `single fragment frame round-trips cleanly`() {
        val original = ByteArray(100) { it.toByte() }
        val fragments = fragmenter.fragment(original, usableAttPayloadBytes = 244)

        assertEquals(1, fragments.size)
        assertTrue(fragments[0].size <= 244)

        val result = reassembler.onFragmentReceived(peerA, fragments[0])
        assertTrue(result is ReassemblyResult.Complete)
        assertArrayEquals(original, (result as ReassemblyResult.Complete).frame)
        assertEquals(0, reassembler.activeTransferCount(peerA))
    }

    @Test
    fun `two fragment and many fragment encoded MeshPacket round-trips at minimum MTU`() {
        val codec = PacketCodec()
        val idGen = PacketIdGenerator()
        val packet = MeshPacket(
            protocolVersion = ProtocolLimits.PROTOCOL_VERSION,
            packetId = idGen.generateId(),
            messageId = idGen.generateId(),
            sourceId = peerA.toByteArray(),
            destinationId = peerB.toByteArray(),
            packetType = PacketType.DATA,
            ttl = ProtocolLimits.INITIAL_TTL,
            sequenceNumber = 42L,
            payload = "Multi-fragment BLE test payload over small ATT MTU".toByteArray()
        )
        val encodedPacket = codec.encode(packet)

        // Default usable ATT payload = 20 bytes (17 header + 3 payload bytes per chunk)
        val fragments = fragmenter.fragment(
            logicalFrame = encodedPacket,
            usableAttPayloadBytes = BleFramingConstants.MIN_USABLE_ATT_PAYLOAD_BYTES
        )
        assertTrue(fragments.size > 10)
        assertTrue(fragments.all { it.size <= BleFramingConstants.MIN_USABLE_ATT_PAYLOAD_BYTES })

        var finalResult: ReassemblyResult? = null
        for (i in fragments.indices) {
            finalResult = reassembler.onFragmentReceived(peerA, fragments[i])
            if (i < fragments.lastIndex) {
                assertTrue(finalResult is ReassemblyResult.Incomplete)
            }
        }

        assertTrue(finalResult is ReassemblyResult.Complete)
        val assembledBytes = (finalResult as ReassemblyResult.Complete).frame
        assertArrayEquals(encodedPacket, assembledBytes)
        assertEquals(packet, codec.decode(assembledBytes))
    }

    @Test
    fun `maximum 4096 byte packet round-trips across fragments`() {
        val maxFrame = ByteArray(ProtocolLimits.DEFAULT_MAX_PACKET_SIZE_BYTES) { (it % 251).toByte() }
        val fragments = fragmenter.fragment(maxFrame, usableAttPayloadBytes = 244)

        assertTrue(fragments.size > 1)
        var result: ReassemblyResult? = null
        for (fragment in fragments) {
            result = reassembler.onFragmentReceived(peerA, fragment)
        }

        assertTrue(result is ReassemblyResult.Complete)
        assertArrayEquals(maxFrame, (result as ReassemblyResult.Complete).frame)
    }

    @Test
    fun `out-of-order fragments reassemble in correct byte order`() {
        val original = ByteArray(50) { (it + 1).toByte() }
        val fragments = fragmenter.fragment(original, usableAttPayloadBytes = 30) // 13 bytes payload/chunk -> 4 fragments
        assertEquals(4, fragments.size)

        assertTrue(reassembler.onFragmentReceived(peerA, fragments[2]) is ReassemblyResult.Incomplete)
        assertTrue(reassembler.onFragmentReceived(peerA, fragments[0]) is ReassemblyResult.Incomplete)
        assertTrue(reassembler.onFragmentReceived(peerA, fragments[3]) is ReassemblyResult.Incomplete)

        val complete = reassembler.onFragmentReceived(peerA, fragments[1])
        assertTrue(complete is ReassemblyResult.Complete)
        assertArrayEquals(original, (complete as ReassemblyResult.Complete).frame)
    }

    @Test
    fun `duplicate fragment is ignored safely without corrupting transfer`() {
        val original = ByteArray(40) { it.toByte() }
        val fragments = fragmenter.fragment(original, usableAttPayloadBytes = 37) // 20 bytes/chunk -> 2 fragments
        assertEquals(2, fragments.size)

        assertTrue(reassembler.onFragmentReceived(peerA, fragments[0]) is ReassemblyResult.Incomplete)
        val dup = reassembler.onFragmentReceived(peerA, fragments[0])
        assertTrue(dup is ReassemblyResult.DuplicateFragment)
        assertEquals(0, (dup as ReassemblyResult.DuplicateFragment).fragmentIndex)

        val complete = reassembler.onFragmentReceived(peerA, fragments[1])
        assertTrue(complete is ReassemblyResult.Complete)
        assertArrayEquals(original, (complete as ReassemblyResult.Complete).frame)

        // Late duplicate after completion is also flagged as duplicate
        val lateDup = reassembler.onFragmentReceived(peerA, fragments[1])
        assertTrue(lateDup is ReassemblyResult.DuplicateFragment)
    }

    @Test
    fun `rejects oversized declared total length before buffering`() {
        val raw = ByteBuffer.allocate(BleFramingConstants.HEADER_SIZE_BYTES + 10)
            .order(ByteOrder.BIG_ENDIAN)
            .put(BleFramingConstants.FRAMING_VERSION)
            .put(fragmenter.generateTransferId())
            .putShort(0)
            .putShort(2)
            .putInt(ProtocolLimits.DEFAULT_MAX_PACKET_SIZE_BYTES + 1)
            .put(ByteArray(10))
            .array()

        val result = reassembler.onFragmentReceived(peerA, raw)
        assertTrue(result is ReassemblyResult.Rejected)
        assertEquals(0, reassembler.activeTransferCount(peerA))
    }

    @Test
    fun `rejects inconsistent metadata on second fragment of same transfer`() {
        val original = ByteArray(40) { it.toByte() }
        val transferId = fragmenter.generateTransferId()
        val fragments = fragmenter.fragment(original, usableAttPayloadBytes = 37, transferId = transferId)

        assertTrue(reassembler.onFragmentReceived(peerA, fragments[0]) is ReassemblyResult.Incomplete)

        // Tamper with totalLength field in second fragment
        val tampered = fragments[1].copyOf()
        ByteBuffer.wrap(tampered).order(ByteOrder.BIG_ENDIAN).putInt(13, 99)

        val result = reassembler.onFragmentReceived(peerA, tampered)
        assertTrue(result is ReassemblyResult.Rejected)
    }

    @Test
    fun `rejects when declared byte count does not match assembled bytes`() {
        val transferId = fragmenter.generateTransferId()
        // Declare total length = 20 across 2 fragments, but send only 5 + 5 = 10 bytes
        fun makeFrag(index: Int, payloadSize: Int): ByteArray {
            return ByteBuffer.allocate(BleFramingConstants.HEADER_SIZE_BYTES + payloadSize)
                .order(ByteOrder.BIG_ENDIAN)
                .put(BleFramingConstants.FRAMING_VERSION)
                .put(transferId)
                .putShort(index.toShort())
                .putShort(2.toShort())
                .putInt(20)
                .put(ByteArray(payloadSize) { 1 })
                .array()
        }

        assertTrue(reassembler.onFragmentReceived(peerA, makeFrag(0, 5)) is ReassemblyResult.Incomplete)
        val result = reassembler.onFragmentReceived(peerA, makeFrag(1, 5))
        assertTrue(result is ReassemblyResult.Rejected)
        assertEquals(0, reassembler.activeTransferCount(peerA))
    }

    @Test
    fun `enforces max concurrent transfers per peer and isolates peers`() {
        val data = ByteArray(40) { 1 }
        // Start 4 incomplete transfers from peerA
        repeat(BleFramingConstants.MAX_CONCURRENT_TRANSFERS_PER_PEER) {
            val fragments = fragmenter.fragment(data, usableAttPayloadBytes = 37)
            assertTrue(reassembler.onFragmentReceived(peerA, fragments[0]) is ReassemblyResult.Incomplete)
        }
        assertEquals(4, reassembler.activeTransferCount(peerA))

        // 5th concurrent transfer from peerA must be rejected
        val fifthFragments = fragmenter.fragment(data, usableAttPayloadBytes = 37)
        val fifthResult = reassembler.onFragmentReceived(peerA, fifthFragments[0])
        assertTrue(fifthResult is ReassemblyResult.Rejected)

        // peerB still has its own budget
        val peerBFragments = fragmenter.fragment(data, usableAttPayloadBytes = 37)
        assertTrue(reassembler.onFragmentReceived(peerB, peerBFragments[0]) is ReassemblyResult.Incomplete)
        assertEquals(1, reassembler.activeTransferCount(peerB))
    }

    @Test
    fun `expires stale incomplete transfers after timeout and clears on disconnect`() {
        val data = ByteArray(40) { 1 }
        val fragments1 = fragmenter.fragment(data, usableAttPayloadBytes = 37)
        val fragments2 = fragmenter.fragment(data, usableAttPayloadBytes = 37)

        assertTrue(reassembler.onFragmentReceived(peerA, fragments1[0]) is ReassemblyResult.Incomplete)
        assertEquals(1, reassembler.activeTransferCount(peerA))

        // Advance past 30s timeout
        currentTimeMs += BleFramingConstants.REASSEMBLY_TIMEOUT_MS + 1L
        assertEquals(1, reassembler.purgeExpired())
        assertEquals(0, reassembler.activeTransferCount(peerA))

        // Start transfer from peerB and clear on disconnect
        assertTrue(reassembler.onFragmentReceived(peerB, fragments2[0]) is ReassemblyResult.Incomplete)
        assertEquals(1, reassembler.activeTransferCount(peerB))

        reassembler.clearPeer(peerB)
        assertEquals(0, reassembler.activeTransferCount(peerB))
    }
}
