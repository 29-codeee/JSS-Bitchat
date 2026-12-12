package com.jss.bitchat.core.voice

import com.google.common.truth.Truth.assertThat
import com.jss.bitchat.core.mesh.MeshEvent
import com.jss.bitchat.core.mesh.PeerId
import com.jss.bitchat.core.protocol.MeshAppPayload
import com.jss.bitchat.core.protocol.MeshAppPayloadCodec
import com.jss.bitchat.core.protocol.ProtocolLimits
import com.jss.bitchat.core.security.MeshE2eeCrypto
import com.jss.bitchat.simulation.SimulatedNetwork
import kotlinx.coroutines.runBlocking
import org.junit.Assert.fail
import org.junit.Test
import java.security.GeneralSecurityException
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class VoiceCallCodecTest {

    @Test
    fun adpcmCompresses4to1AndPreservesWaveform() {
        val sampleCount = BleVoiceCallManager.FRAME_SAMPLES // 1600 samples = 200 ms @ 8 kHz
        val pcm = ShortArray(sampleCount) { i ->
            (sin(2.0 * PI * 440.0 * i / 8000.0) * 14000.0).toInt().toShort()
        }

        val encoded = ImaAdpcmCodec.encode(pcm)
        // 4-byte header + 800 bytes of 4-bit nibbles = 804 bytes (vs 3200 bytes raw PCM)
        assertThat(encoded.size).isEqualTo(804)

        val decoded = ImaAdpcmCodec.decode(encoded, expectedSamples = sampleCount)
        assertThat(decoded.size).isEqualTo(sampleCount)

        // Verify waveform tracks original closely (low mean absolute error relative to amplitude)
        var totalError = 0L
        for (i in 0 until sampleCount) {
            totalError += abs(pcm[i].toInt() - decoded[i].toInt())
        }
        val meanError = totalError.toDouble() / sampleCount
        assertThat(meanError).isLessThan(700.0)
    }

    @Test
    fun encryptedVoiceFrameMultiHopHiddenFromRelay() = runBlocking {
        val network = SimulatedNetwork()
        val peerA = PeerId("11111111111111111111111111111111")
        val peerB = PeerId("22222222222222222222222222222222")
        val peerC = PeerId("33333333333333333333333333333333")

        val keysA = MeshE2eeCrypto.generateKeyPair()
        val keysB = MeshE2eeCrypto.generateKeyPair()
        val keysC = MeshE2eeCrypto.generateKeyPair()

        val nodeA = network.createNode(peerA)
        val nodeB = network.createNode(peerB)
        val nodeC = network.createNode(peerC)
        network.startAll()

        try {
            network.createLink(peerA, peerB)
            network.createLink(peerB, peerC)

            val pcm = ShortArray(BleVoiceCallManager.FRAME_SAMPLES) { i ->
                (sin(2.0 * PI * 600.0 * i / 8000.0) * 12000.0).toInt().toShort()
            }
            val adpcm = ImaAdpcmCodec.encode(pcm)
            val callHash = VoiceFrameCodec.callIdHash("call-12345678")

            val wireBytes = VoiceFrameCodec.encodeEncrypted(
                callIdHash = callHash,
                sequence = 7,
                sampleCount = pcm.size,
                adpcmPayload = adpcm,
                myPrivateKeyBase64 = keysA.privateKeyBase64,
                recipientPublicKeyBase64 = keysC.publicKeyBase64,
                senderPeerHex = peerA.value,
                recipientPeerHex = peerC.value
            )

            assertThat(VoiceFrameCodec.isVoiceFrame(wireBytes)).isTrue()
            assertThat(wireBytes.size).isLessThan(900)
            assertThat(wireBytes.size).isAtMost(ProtocolLimits.DEFAULT_MAX_PAYLOAD_SIZE_BYTES)
            // Must never collide with JSON app payloads
            assertThat(MeshAppPayloadCodec.decode(wireBytes)).isNull()

            // Send via fast unacked multi-hop CONTROL transport
            nodeA.router.sendControl(peerC, wireBytes)
            network.runUntilIdle()

            // Middle relay B relayed packet but did not deliver to its own app layer
            assertThat(nodeB.recordedMeshEvents.filterIsInstance<MeshEvent.PacketRelayed>()).isNotEmpty()
            assertThat(nodeB.recordedMeshEvents.filterIsInstance<MeshEvent.MessageDelivered>()).isEmpty()

            // Middle relay B cannot decrypt the audio frame
            try {
                VoiceFrameCodec.decodeAndDecrypt(
                    wireBytes = wireBytes,
                    myPrivateKeyBase64 = keysB.privateKeyBase64,
                    senderPublicKeyBase64 = keysA.publicKeyBase64,
                    senderPeerHex = peerA.value,
                    recipientPeerHex = peerC.value
                )
                fail("Middle relay B must never decrypt E2EE voice frames")
            } catch (_: GeneralSecurityException) {
                // Expected AEADBadTagException
            }

            // Destination C receives and decrypts exact ADPCM frame, with no ACK overhead
            val deliveredToC = nodeC.recordedMeshEvents
                .filterIsInstance<MeshEvent.MessageDelivered>()
                .single()
            val rx = VoiceFrameCodec.decodeAndDecrypt(
                wireBytes = deliveredToC.packet.payload,
                myPrivateKeyBase64 = keysC.privateKeyBase64,
                senderPublicKeyBase64 = keysA.publicKeyBase64,
                senderPeerHex = peerA.value,
                recipientPeerHex = peerC.value
            )
            assertThat(rx).isNotNull()
            assertThat(rx!!.callIdHash).isEqualTo(callHash)
            assertThat(rx.sequence).isEqualTo(7)
            assertThat(rx.sampleCount).isEqualTo(pcm.size)
            assertThat(rx.adpcmPayload).isEqualTo(adpcm)
            assertThat(nodeA.recordedMeshEvents.filterIsInstance<MeshEvent.EndToEndAckReceived>()).isEmpty()
        } finally {
            network.stopAll()
        }
    }

    @Test
    fun callSignalRoundTripsWithinBleLimit() {
        val signal = MeshAppPayload.CallSignal(
            callId = "call-abcdef12",
            action = "offer",
            callerName = "Shreya",
            callerInitials = "SH",
            callerColor = "avatar-me",
            sentAtEpochMs = 1_700_000_999_000L
        )
        val encoded = MeshAppPayloadCodec.encode(signal)
        assertThat(encoded.size).isAtMost(ProtocolLimits.DEFAULT_MAX_PAYLOAD_SIZE_BYTES)
        assertThat(MeshAppPayloadCodec.decode(encoded)).isEqualTo(signal)
    }
}
