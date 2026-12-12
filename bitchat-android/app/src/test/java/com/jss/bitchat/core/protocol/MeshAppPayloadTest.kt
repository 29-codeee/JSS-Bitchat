package com.jss.bitchat.core.protocol

import com.google.common.truth.Truth.assertThat
import com.jss.bitchat.core.mesh.MeshEvent
import com.jss.bitchat.core.mesh.PeerId
import com.jss.bitchat.simulation.SimulatedNetwork
import kotlinx.coroutines.runBlocking
import org.junit.Test

class MeshAppPayloadTest {

    @Test
    fun `round-trips chat, announcement, note, profile, and file payloads within BLE limits`() {
        val payloads = listOf(
            MeshAppPayload.Profile(
                peerHexId = "a1b2c3d4e5f60001a1b2c3d4e5f60001",
                fullName = "Arjun Mehta",
                initials = "AM",
                avatarColor = "avatar-me",
                roleLabel = "Computer Science · Year 2",
                campus = "JSS Campus",
                publicKeyBase64 = "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEtest",
                isReply = true
            ),
            MeshAppPayload.Chat(
                conversationId = "study",
                isGroup = true,
                groupTitle = "CS Study Group",
                senderName = "Maya Iyer",
                senderInitials = "MI",
                senderColor = "avatar-maya",
                text = "Meet near the east library entrance at 12!",
                attachmentName = "lab_sheet.pdf",
                attachmentBadge = "PDF",
                attachmentSizeLabel = "12 KB · Tap to open",
                sentAtEpochMs = 1_700_000_000_000L,
                attachmentTransferId = "att-12345678",
                attachmentMimeType = "application/pdf",
                attachmentTotalChunks = 8,
                clientMessageId = "gmsg-1234567890ab"
            ),
            MeshAppPayload.GroupSync(
                groupId = "grp-abcd1234",
                title = "CSE Mini Project",
                avatarColor = "avatar-study",
                creatorPeerHexId = "a1b2c3d4e5f60001a1b2c3d4e5f60001",
                members = listOf(
                    MeshAppPayload.GroupMemberPayload(
                        peerHexId = "a1b2c3d4e5f60001a1b2c3d4e5f60001",
                        fullName = "Shreya R",
                        initials = "SR",
                        avatarColor = "avatar-me"
                    ),
                    MeshAppPayload.GroupMemberPayload(
                        peerHexId = "b2c3d4e5f60001a1b2c3d4e5f60001a1",
                        fullName = "Sanjay K",
                        initials = "SK",
                        avatarColor = "avatar-rohan"
                    )
                ),
                updatedAtEpochMs = 1_700_000_000_000L,
                action = "create",
                actorName = "Shreya R"
            ),
            MeshAppPayload.Announcement(
                remoteId = "ann-42",
                tag = "Academic",
                title = "Lab moved to Room 204",
                body = "Today's lab starts at 2 pm in Room 204.",
                authorName = "Prof. Sen",
                authorInitials = "PS",
                authorColor = "avatar-prof",
                createdAtEpochMs = 1_700_000_000_000L
            ),
            MeshAppPayload.SharedNote(
                remoteId = "note-99",
                category = "Computer Science",
                title = "BLE Mesh Routing Notes",
                description = "Controlled flooding with TTL and duplicate cache.",
                noteType = "Lecture notes",
                authorName = "Rohan Das",
                authorInitials = "RD",
                authorColor = "avatar-rohan",
                fileName = "ble_mesh.pdf",
                mimeType = "application/pdf",
                sizeBytes = 128_000L,
                sizeLabel = "125 KB",
                createdAtEpochMs = 1_700_000_000_000L,
                totalChunks = 84
            ),
            MeshAppPayload.FileOffer(
                transferId = "out-12345678",
                fileName = "Unit4.pdf",
                mimeType = "application/pdf",
                sizeBytes = 4096L,
                totalChunks = 2,
                senderName = "Arjun Mehta",
                senderInitials = "AM",
                senderColor = "avatar-me",
                createdAtEpochMs = 1_700_000_000_000L
            ),
            MeshAppPayload.FileResponse(transferId = "out-12345678", accepted = true),
            MeshAppPayload.FileChunk(
                transferId = "out-12345678",
                chunkIndex = 0,
                totalChunks = 2,
                dataBase64 = "SGVsbG8gSlNTIEJpdENoYXQ="
            ),
            MeshAppPayload.FileChunkRequest(
                transferId = "note-99",
                missingIndices = listOf(1, 5, 12)
            )
        )

        for (payload in payloads) {
            val encoded = MeshAppPayloadCodec.encode(payload)
            assertThat(encoded.size).isAtMost(ProtocolLimits.DEFAULT_MAX_PAYLOAD_SIZE_BYTES)
            val decoded = MeshAppPayloadCodec.decode(encoded)
            assertThat(decoded).isEqualTo(payload)
        }
    }

    @Test
    fun `decode returns null for legacy plain UTF-8 text payloads`() {
        val raw = "Hello over plain BLE text".toByteArray(Charsets.UTF_8)
        assertThat(MeshAppPayloadCodec.decode(raw)).isNull()
    }

    @Test
    fun `announcement broadcast and unicast chat traverse multi-hop simulated mesh`() = runBlocking {
        val network = SimulatedNetwork()
        val peerA = PeerId("11111111111111111111111111111111")
        val peerB = PeerId("22222222222222222222222222222222")
        val peerC = PeerId("33333333333333333333333333333333")

        val nodeA = network.createNode(peerA)
        val nodeB = network.createNode(peerB)
        val nodeC = network.createNode(peerC)
        network.startAll()
        try {
            network.createLink(peerA, peerB)
            network.createLink(peerB, peerC)

            val announcement = MeshAppPayload.Announcement(
                remoteId = "ann-mesh-1",
                tag = "Campus update",
                title = "Library open till 9 PM",
                body = "Power backup is active in the reading hall.",
                authorName = "Arjun Mehta",
                authorInitials = "AM",
                authorColor = "avatar-me",
                createdAtEpochMs = 1_700_000_123_456L
            )
            nodeA.router.sendBroadcast(MeshAppPayloadCodec.encode(announcement))
            network.runUntilIdle()

            val deliveredOnC = nodeC.recordedMeshEvents
                .filterIsInstance<MeshEvent.MessageDelivered>()
                .mapNotNull { MeshAppPayloadCodec.decode(it.packet.payload) }
            assertThat(deliveredOnC).contains(announcement)

            val chat = MeshAppPayload.Chat(
                conversationId = peerA.value,
                isGroup = false,
                senderName = "Arjun Mehta",
                senderInitials = "AM",
                senderColor = "avatar-me",
                text = "Reached node C over multi-hop BLE!",
                sentAtEpochMs = 1_700_000_200_000L
            )
            val msgId = nodeA.router.sendMessage(peerC, MeshAppPayloadCodec.encode(chat))
            network.runUntilIdle()

            val chatOnC = nodeC.recordedMeshEvents
                .filterIsInstance<MeshEvent.MessageDelivered>()
                .mapNotNull { MeshAppPayloadCodec.decode(it.packet.payload) }
            assertThat(chatOnC).contains(chat)

            val ackOnA = nodeA.recordedMeshEvents
                .filterIsInstance<MeshEvent.EndToEndAckReceived>()
                .any { it.messageId == msgId && it.acknowledgedBy == peerC }
            assertThat(ackOnA).isTrue()
        } finally {
            network.stopAll()
        }
    }
}
