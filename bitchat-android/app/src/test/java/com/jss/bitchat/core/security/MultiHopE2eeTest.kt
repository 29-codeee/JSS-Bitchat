package com.jss.bitchat.core.security

import com.google.common.truth.Truth.assertThat
import com.jss.bitchat.core.mesh.MeshEvent
import com.jss.bitchat.core.mesh.PeerId
import com.jss.bitchat.core.protocol.MeshAppPayload
import com.jss.bitchat.core.protocol.MeshAppPayloadCodec
import com.jss.bitchat.simulation.SimulatedNetwork
import kotlinx.coroutines.runBlocking
import org.junit.Assert.fail
import org.junit.Test
import java.security.GeneralSecurityException

class MultiHopE2eeTest {

    @Test
    fun `middle relay node forwards multi-hop message but cannot read or decrypt it`() = runBlocking {
        val network = SimulatedNetwork()
        val peerA = PeerId("11111111111111111111111111111111") // Sender
        val peerB = PeerId("22222222222222222222222222222222") // Middle relay
        val peerC = PeerId("33333333333333333333333333333333") // Destination

        val keysA = MeshE2eeCrypto.generateKeyPair()
        val keysB = MeshE2eeCrypto.generateKeyPair()
        val keysC = MeshE2eeCrypto.generateKeyPair()

        val nodeA = network.createNode(peerA)
        val nodeB = network.createNode(peerB)
        val nodeC = network.createNode(peerC)
        network.startAll()

        try {
            // Multi-hop topology: A <-> B <-> C (A and C have NO direct link)
            network.createLink(peerA, peerB)
            network.createLink(peerB, peerC)

            val secretText = "Top secret exam hall seat: Block B Room 204"
            val innerChat = MeshAppPayload.Chat(
                conversationId = peerA.value,
                isGroup = false,
                senderName = "Shreya",
                senderInitials = "SR",
                senderColor = "avatar-me",
                text = secretText,
                sentAtEpochMs = 1_700_000_555_000L
            )
            val plainBytes = MeshAppPayloadCodec.encode(innerChat)

            // Sender A encrypts specifically for Destination C using ECDH(A_priv, C_pub) + AES-256-GCM
            val encryptedBox = MeshE2eeCrypto.encrypt(
                myKeyPair = keysA,
                recipientPublicKeyBase64 = keysC.publicKeyBase64,
                senderPeerHex = peerA.value,
                recipientPeerHex = peerC.value,
                plaintext = plainBytes
            )
            val wireEnvelope = MeshAppPayload.EncryptedEnvelope(
                senderPublicKeyBase64 = encryptedBox.senderPublicKeyBase64,
                ivBase64 = encryptedBox.ivBase64,
                ciphertextBase64 = encryptedBox.ciphertextBase64
            )
            val wireBytes = MeshAppPayloadCodec.encode(wireEnvelope)

            // 1. Plaintext must NOT appear anywhere in the wire bytes crossing the relay
            assertThat(wireBytes.toString(Charsets.UTF_8)).doesNotContain("exam hall")
            assertThat(wireBytes.toString(Charsets.UTF_8)).doesNotContain(secretText)

            val msgId = nodeA.router.sendMessage(peerC, wireBytes)
            network.runUntilIdle()

            // 2. Middle relay B relayed the packet, and did NOT deliver it to B's app layer
            val relayedByB = nodeB.recordedMeshEvents.filterIsInstance<MeshEvent.PacketRelayed>()
            assertThat(relayedByB).isNotEmpty()
            val deliveredToB = nodeB.recordedMeshEvents.filterIsInstance<MeshEvent.MessageDelivered>()
            assertThat(deliveredToB).isEmpty()

            // 3. Even if a malicious middle relay B intercepts the wire envelope and tries to decrypt it,
            // AES-GCM authentication MUST fail cryptographically.
            try {
                MeshE2eeCrypto.decrypt(
                    myPrivateKeyBase64 = keysB.privateKeyBase64,
                    senderPublicKeyBase64 = wireEnvelope.senderPublicKeyBase64,
                    senderPeerHex = peerA.value,
                    recipientPeerHex = peerC.value,
                    ivBase64 = wireEnvelope.ivBase64,
                    ciphertextBase64 = wireEnvelope.ciphertextBase64
                )
                fail("Middle relay B should NEVER be able to decrypt a message addressed to C")
            } catch (_: GeneralSecurityException) {
                // Expected: AEADBadTagException
            }

            // 4. Destination C receives the relayed packet, decrypts the exact plaintext, and A receives E2E ACK
            val deliveredToC = nodeC.recordedMeshEvents
                .filterIsInstance<MeshEvent.MessageDelivered>()
                .single()
            val receivedEnvelope = MeshAppPayloadCodec.decode(deliveredToC.packet.payload)
                as MeshAppPayload.EncryptedEnvelope
            val decryptedBytes = MeshE2eeCrypto.decrypt(
                myPrivateKeyBase64 = keysC.privateKeyBase64,
                senderPublicKeyBase64 = receivedEnvelope.senderPublicKeyBase64,
                senderPeerHex = peerA.value,
                recipientPeerHex = peerC.value,
                ivBase64 = receivedEnvelope.ivBase64,
                ciphertextBase64 = receivedEnvelope.ciphertextBase64
            )
            val decryptedChat = MeshAppPayloadCodec.decode(decryptedBytes) as MeshAppPayload.Chat
            assertThat(decryptedChat).isEqualTo(innerChat)

            val ackAtA = nodeA.recordedMeshEvents
                .filterIsInstance<MeshEvent.EndToEndAckReceived>()
                .any { it.messageId == msgId && it.acknowledgedBy == peerC }
            assertThat(ackAtA).isTrue()
        } finally {
            network.stopAll()
        }
    }
}
