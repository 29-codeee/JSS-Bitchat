package com.jss.bitchat.simulation

import com.jss.bitchat.core.mesh.MeshEvent
import com.jss.bitchat.core.mesh.PeerId
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class BroadcastSimulationTest {

    private lateinit var network: SimulatedNetwork
    private val peerA = PeerId("11111111111111111111111111111111")
    private val peerB = PeerId("22222222222222222222222222222222")
    private val peerC = PeerId("33333333333333333333333333333333")
    private val peerD = PeerId("44444444444444444444444444444444")

    private lateinit var nodeA: SimulatedNode
    private lateinit var nodeB: SimulatedNode
    private lateinit var nodeC: SimulatedNode
    private lateinit var nodeD: SimulatedNode

    @Before
    fun setUp() {
        network = SimulatedNetwork()
        nodeA = network.createNode(peerA)
        nodeB = network.createNode(peerB)
        nodeC = network.createNode(peerC)
        nodeD = network.createNode(peerD)
        network.startAll()
    }

    @After
    fun tearDown() {
        network.stopAll()
    }

    @Test
    fun `broadcast is delivered by relays without acks or origin delivery`() = runBlocking {
        network.createLink(peerA, peerB)
        network.createLink(peerB, peerC)

        val payload = "broadcast hello".toByteArray(Charsets.UTF_8)
        val messageId = nodeA.router.sendBroadcast(payload, ttl = 5)
        network.runUntilIdle()

        val deliveredAtB = nodeB.recordedMeshEvents.filterIsInstance<MeshEvent.MessageDelivered>()
        val deliveredAtC = nodeC.recordedMeshEvents.filterIsInstance<MeshEvent.MessageDelivered>()
        assertEquals(1, deliveredAtB.size)
        assertEquals(1, deliveredAtC.size)
        assertEquals(messageId, deliveredAtC.first().messageId)
        assertEquals(peerA, deliveredAtC.first().source)

        // The origin must not deliver, ACK, or track its own broadcast.
        assertTrue(nodeA.recordedMeshEvents.none { it is MeshEvent.MessageDelivered })
        assertTrue(nodeA.recordedMeshEvents.none { it is MeshEvent.EndToEndAckReceived })
        assertTrue(nodeB.recordedMeshEvents.none { it is MeshEvent.EndToEndAckReceived })
        assertFalse(nodeA.router.ackManager.isPending(messageId))
    }

    @Test
    fun `diamond broadcast is delivered exactly once`() = runBlocking {
        network.createLink(peerA, peerB)
        network.createLink(peerA, peerC)
        network.createLink(peerB, peerD)
        network.createLink(peerC, peerD)

        nodeA.router.sendBroadcast("diamond broadcast".toByteArray(Charsets.UTF_8), ttl = 5)
        network.runUntilIdle()

        val deliveredAtD = nodeD.recordedMeshEvents.filterIsInstance<MeshEvent.MessageDelivered>()
        assertEquals(1, deliveredAtD.size)

        val duplicatesAtD = nodeD.recordedMeshEvents.filterIsInstance<MeshEvent.DuplicateDropped>()
        assertEquals(1, duplicatesAtD.size)

        assertTrue(nodeD.recordedMeshEvents.none { it is MeshEvent.EndToEndAckReceived })
    }
}
