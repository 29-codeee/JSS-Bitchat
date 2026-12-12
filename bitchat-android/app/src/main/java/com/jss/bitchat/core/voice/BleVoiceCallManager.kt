package com.jss.bitchat.core.voice

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.Ringtone
import android.media.RingtoneManager
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import com.jss.bitchat.core.mesh.PeerId
import com.jss.bitchat.core.protocol.MeshAppPayload
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton

/**
 * UI-observable state for offline Bluetooth LE voice calls.
 */
sealed interface VoiceCallState {
    data object Idle : VoiceCallState

    data class OutgoingRinging(
        val callId: String,
        val peerHexId: String,
        val peerName: String,
        val peerInitials: String,
        val peerColor: String,
        val statusText: String = "Calling over Bluetooth…"
    ) : VoiceCallState

    data class IncomingRinging(
        val callId: String,
        val peerHexId: String,
        val peerName: String,
        val peerInitials: String,
        val peerColor: String,
        val hopsUsed: Int = 0
    ) : VoiceCallState

    data class Active(
        val callId: String,
        val peerHexId: String,
        val peerName: String,
        val peerInitials: String,
        val peerColor: String,
        val hopsUsed: Int = 0,
        val startedAtEpochMs: Long,
        val isMuted: Boolean = false,
        val isSpeakerOn: Boolean = true,
        val isPttMode: Boolean = false,
        val isPttPressed: Boolean = false,
        val txLevel: Float = 0f,
        val rxLevel: Float = 0f,
        val packetsSent: Int = 0,
        val packetsReceived: Int = 0
    ) : VoiceCallState
}

data class ActiveAudioCredentials(
    val localPeerHex: String,
    val remotePeerId: PeerId,
    val myPrivateKeyBase64: String,
    val remotePublicKeyBase64: String
)

/**
 * Manages offline Bluetooth LE voice calling:
 * - Call state machine (Idle / OutgoingRinging / IncomingRinging / Active)
 * - Incoming ringtone + 30-second unanswered call timeout
 * - 8 kHz mono AudioRecord capture -> IMA ADPCM (4:1) -> binary E2EE voice frame
 * - Incoming binary E2EE voice frame -> IMA ADPCM decode -> AudioTrack playback
 * - Hardware AcousticEchoCanceler + NoiseSuppressor + Voice Activity Detection
 *   (plus optional Hold-to-Talk mode for noisy or multi-hop links)
 */
@Singleton
class BleVoiceCallManager @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val _callState = MutableStateFlow<VoiceCallState>(VoiceCallState.Idle)
    val callState: StateFlow<VoiceCallState> = _callState.asStateFlow()

    private val playbackQueue = Channel<ShortArray>(
        capacity = 12,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )

    private val txSequence = AtomicInteger(0)

    @Volatile
    private var activeCredentials: ActiveAudioCredentials? = null

    @Volatile
    private var onSendVoiceFrame: (suspend (PeerId, ByteArray) -> Unit)? = null

    @Volatile
    private var onCallTimedOut: (suspend (callId: String, peerHexId: String, wasIncoming: Boolean) -> Unit)? = null

    private var captureJob: Job? = null
    private var playbackJob: Job? = null
    private var ringTimeoutJob: Job? = null

    private var ringtone: Ringtone? = null
    private var previousAudioMode: Int = AudioManager.MODE_NORMAL
    private var audioConfigured: Boolean = false

    fun bindTransport(
        sendVoiceFrame: suspend (PeerId, ByteArray) -> Unit,
        onTimeout: suspend (callId: String, peerHexId: String, wasIncoming: Boolean) -> Unit
    ) {
        onSendVoiceFrame = sendVoiceFrame
        onCallTimedOut = onTimeout
    }

    fun isBusy(): Boolean = _callState.value !is VoiceCallState.Idle

    fun startOutgoingCall(
        callId: String,
        peerHexId: String,
        peerName: String,
        peerInitials: String,
        peerColor: String
    ) {
        stopAudioAndRingtone()
        _callState.value = VoiceCallState.OutgoingRinging(
            callId = callId,
            peerHexId = peerHexId,
            peerName = peerName,
            peerInitials = peerInitials,
            peerColor = peerColor,
            statusText = "Calling over Bluetooth…"
        )
        scheduleRingTimeout(callId, peerHexId, wasIncoming = false)
    }

    fun markOutgoingRinging(callId: String) {
        _callState.update { current ->
            if (current is VoiceCallState.OutgoingRinging && current.callId == callId) {
                current.copy(statusText = "Ringing…")
            } else {
                current
            }
        }
    }

    fun onIncomingOffer(
        signal: MeshAppPayload.CallSignal,
        peerHexId: String,
        hopsUsed: Int
    ) {
        stopAudioAndRingtone()
        _callState.value = VoiceCallState.IncomingRinging(
            callId = signal.callId,
            peerHexId = peerHexId,
            peerName = signal.callerName,
            peerInitials = signal.callerInitials,
            peerColor = signal.callerColor,
            hopsUsed = hopsUsed
        )
        startRingtone()
        scheduleRingTimeout(signal.callId, peerHexId, wasIncoming = true)
    }

    fun startActiveCall(
        callId: String,
        peerHexId: String,
        peerName: String,
        peerInitials: String,
        peerColor: String,
        hopsUsed: Int,
        credentials: ActiveAudioCredentials
    ) {
        ringTimeoutJob?.cancel()
        ringTimeoutJob = null
        stopRingtone()
        stopAudioLoops()

        activeCredentials = credentials
        txSequence.set(0)
        // Drain any leftover audio from a previous call
        while (playbackQueue.tryReceive().isSuccess) {
            // empty
        }

        _callState.value = VoiceCallState.Active(
            callId = callId,
            peerHexId = peerHexId,
            peerName = peerName,
            peerInitials = peerInitials,
            peerColor = peerColor,
            hopsUsed = hopsUsed,
            startedAtEpochMs = System.currentTimeMillis(),
            isMuted = false,
            isSpeakerOn = true,
            isPttMode = false,
            isPttPressed = false
        )

        configureAudioRouting(speakerOn = true)
        startPlaybackLoop()
        startCaptureLoop(callId, credentials)
    }

    fun endCall(): VoiceCallState {
        val previous = _callState.value
        stopAudioAndRingtone()
        activeCredentials = null
        _callState.value = VoiceCallState.Idle
        return previous
    }

    fun toggleMute() {
        _callState.update { current ->
            if (current is VoiceCallState.Active) {
                current.copy(isMuted = !current.isMuted, txLevel = 0f)
            } else {
                current
            }
        }
    }

    fun toggleSpeaker() {
        val updated = _callState.updateAndGet { current ->
            if (current is VoiceCallState.Active) {
                current.copy(isSpeakerOn = !current.isSpeakerOn)
            } else {
                current
            }
        }
        if (updated is VoiceCallState.Active) {
            configureAudioRouting(speakerOn = updated.isSpeakerOn)
        }
    }

    fun togglePttMode() {
        _callState.update { current ->
            if (current is VoiceCallState.Active) {
                current.copy(isPttMode = !current.isPttMode, isPttPressed = false, txLevel = 0f)
            } else {
                current
            }
        }
    }

    fun setPttPressed(pressed: Boolean) {
        _callState.update { current ->
            if (current is VoiceCallState.Active && current.isPttMode) {
                current.copy(isPttPressed = pressed, txLevel = if (pressed) current.txLevel else 0f)
            } else {
                current
            }
        }
    }

    /**
     * Decrypts an incoming E2EE binary voice frame and queues PCM for playback.
     */
    fun onIncomingVoiceFrame(sourceHex: String, wireBytes: ByteArray) {
        val active = _callState.value as? VoiceCallState.Active ?: return
        val creds = activeCredentials ?: return
        if (!sourceHex.equals(active.peerHexId, ignoreCase = true)) return

        val decoded = try {
            VoiceFrameCodec.decodeAndDecrypt(
                wireBytes = wireBytes,
                myPrivateKeyBase64 = creds.myPrivateKeyBase64,
                senderPublicKeyBase64 = creds.remotePublicKeyBase64,
                senderPeerHex = sourceHex,
                recipientPeerHex = creds.localPeerHex
            )
        } catch (_: Exception) {
            null
        } ?: return

        if (decoded.callIdHash != VoiceFrameCodec.callIdHash(active.callId)) return

        val pcm = ImaAdpcmCodec.decode(decoded.adpcmPayload, expectedSamples = decoded.sampleCount)
        if (pcm.isEmpty()) return

        val rxLevel = (ImaAdpcmCodec.computeMeanAbsLevel(pcm) / 4500f).coerceIn(0f, 1f)
        playbackQueue.trySend(pcm)
        _callState.update { current ->
            if (current is VoiceCallState.Active && current.callId == active.callId) {
                current.copy(
                    rxLevel = rxLevel,
                    packetsReceived = current.packetsReceived + 1
                )
            } else {
                current
            }
        }
    }

    private fun scheduleRingTimeout(callId: String, peerHexId: String, wasIncoming: Boolean) {
        ringTimeoutJob?.cancel()
        ringTimeoutJob = scope.launch {
            delay(RING_TIMEOUT_MS)
            val current = _callState.value
            val stillRinging = when (current) {
                is VoiceCallState.OutgoingRinging -> current.callId == callId
                is VoiceCallState.IncomingRinging -> current.callId == callId
                else -> false
            }
            if (stillRinging) {
                endCall()
                onCallTimedOut?.invoke(callId, peerHexId, wasIncoming)
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun startCaptureLoop(callId: String, creds: ActiveAudioCredentials) {
        val callHash = VoiceFrameCodec.callIdHash(callId)
        captureJob = scope.launch(Dispatchers.IO) {
            val minBufBytes = AudioRecord.getMinBufferSize(
                SAMPLE_RATE_HZ,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(FRAME_SAMPLES * 2)

            val record = try {
                AudioRecord(
                    MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                    SAMPLE_RATE_HZ,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    minBufBytes * 2
                )
            } catch (_: Exception) {
                null
            } ?: return@launch

            if (record.state != AudioRecord.STATE_INITIALIZED) {
                record.release()
                return@launch
            }

            val aec = runCatching {
                if (AcousticEchoCanceler.isAvailable()) {
                    AcousticEchoCanceler.create(record.audioSessionId)?.apply { enabled = true }
                } else null
            }.getOrNull()

            val ns = runCatching {
                if (NoiseSuppressor.isAvailable()) {
                    NoiseSuppressor.create(record.audioSessionId)?.apply { enabled = true }
                } else null
            }.getOrNull()

            val frameBuffer = ShortArray(FRAME_SAMPLES)
            var hangoverFrames = 0

            try {
                record.startRecording()
                while (isActive && _callState.value is VoiceCallState.Active) {
                    var filled = 0
                    while (filled < FRAME_SAMPLES && isActive) {
                        val read = record.read(frameBuffer, filled, FRAME_SAMPLES - filled)
                        if (read <= 0) break
                        filled += read
                    }
                    if (filled < FRAME_SAMPLES) continue

                    val state = _callState.value as? VoiceCallState.Active ?: break
                    if (state.isMuted) {
                        hangoverFrames = 0
                        continue
                    }

                    val meanLevel = ImaAdpcmCodec.computeMeanAbsLevel(frameBuffer, filled)
                    val normalizedLevel = (meanLevel / 4500f).coerceIn(0f, 1f)

                    val shouldTransmit = if (state.isPttMode) {
                        state.isPttPressed
                    } else {
                        if (meanLevel >= VAD_THRESHOLD) {
                            hangoverFrames = VAD_HANGOVER_FRAMES
                            true
                        } else if (hangoverFrames > 0) {
                            hangoverFrames--
                            true
                        } else {
                            false
                        }
                    }

                    if (!shouldTransmit) {
                        _callState.update { cur ->
                            if (cur is VoiceCallState.Active && cur.callId == callId) {
                                cur.copy(txLevel = 0f)
                            } else cur
                        }
                        continue
                    }

                    val adpcm = ImaAdpcmCodec.encode(frameBuffer, filled)
                    val seq = txSequence.getAndIncrement()
                    val wireBytes = runCatching {
                        VoiceFrameCodec.encodeEncrypted(
                            callIdHash = callHash,
                            sequence = seq,
                            sampleCount = filled,
                            adpcmPayload = adpcm,
                            myPrivateKeyBase64 = creds.myPrivateKeyBase64,
                            recipientPublicKeyBase64 = creds.remotePublicKeyBase64,
                            senderPeerHex = creds.localPeerHex,
                            recipientPeerHex = creds.remotePeerId.value
                        )
                    }.getOrNull() ?: continue

                    onSendVoiceFrame?.invoke(creds.remotePeerId, wireBytes)
                    _callState.update { cur ->
                        if (cur is VoiceCallState.Active && cur.callId == callId) {
                            cur.copy(
                                txLevel = normalizedLevel,
                                packetsSent = cur.packetsSent + 1
                            )
                        } else cur
                    }
                }
            } finally {
                runCatching { record.stop() }
                runCatching { aec?.release() }
                runCatching { ns?.release() }
                runCatching { record.release() }
            }
        }
    }

    private fun startPlaybackLoop() {
        playbackJob = scope.launch(Dispatchers.IO) {
            val minBufBytes = AudioTrack.getMinBufferSize(
                SAMPLE_RATE_HZ,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(FRAME_SAMPLES * 2)

            val track = try {
                AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(SAMPLE_RATE_HZ)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build()
                    )
                    .setBufferSizeInBytes(minBufBytes * 3)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build()
            } catch (_: Exception) {
                null
            } ?: return@launch

            try {
                track.play()
                for (pcm in playbackQueue) {
                    if (!isActive) break
                    track.write(pcm, 0, pcm.size, AudioTrack.WRITE_BLOCKING)
                }
            } finally {
                runCatching { track.stop() }
                runCatching { track.release() }
            }
        }
    }

    private fun configureAudioRouting(speakerOn: Boolean) {
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        runCatching {
            if (!audioConfigured) {
                previousAudioMode = audioManager.mode
                audioConfigured = true
            }
            audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val targetType = if (speakerOn) {
                    AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
                } else {
                    AudioDeviceInfo.TYPE_BUILTIN_EARPIECE
                }
                val device = audioManager.availableCommunicationDevices
                    .firstOrNull { it.type == targetType }
                if (device != null) {
                    audioManager.setCommunicationDevice(device)
                }
            } else {
                @Suppress("DEPRECATION")
                audioManager.isSpeakerphoneOn = speakerOn
            }
        }
    }

    private fun restoreAudioRouting() {
        if (!audioConfigured) return
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                audioManager.clearCommunicationDevice()
            } else {
                @Suppress("DEPRECATION")
                audioManager.isSpeakerphoneOn = false
            }
            audioManager.mode = previousAudioMode
        }
        audioConfigured = false
    }

    private fun startRingtone() {
        stopRingtone()
        runCatching {
            val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
            val r = RingtoneManager.getRingtone(context, uri)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                r?.isLooping = true
            }
            r?.play()
            ringtone = r
        }
    }

    private fun stopRingtone() {
        runCatching { ringtone?.stop() }
        ringtone = null
    }

    private fun stopAudioLoops() {
        captureJob?.cancel()
        captureJob = null
        playbackJob?.cancel()
        playbackJob = null
    }

    private fun stopAudioAndRingtone() {
        ringTimeoutJob?.cancel()
        ringTimeoutJob = null
        stopRingtone()
        stopAudioLoops()
        restoreAudioRouting()
    }

    companion object {
        const val SAMPLE_RATE_HZ: Int = 8000
        const val FRAME_SAMPLES: Int = 1600 // 200 ms @ 8 kHz -> 804 bytes ADPCM -> 842 bytes E2EE
        private const val VAD_THRESHOLD: Int = 180
        private const val VAD_HANGOVER_FRAMES: Int = 3
        private const val RING_TIMEOUT_MS: Long = 30_000L
    }
}
