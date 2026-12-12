package com.jss.bitchat.core.mesh

import com.jss.bitchat.core.protocol.MeshPacket
import com.jss.bitchat.core.protocol.PacketCodec
import com.jss.bitchat.core.protocol.PacketIdGenerator
import com.jss.bitchat.core.protocol.PacketType
import com.jss.bitchat.core.protocol.PacketValidationException
import com.jss.bitchat.core.protocol.PacketValidator
import com.jss.bitchat.core.protocol.ProtocolLimits
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicLong

/**
 * Production Mesh Router implementing controlled flooding mesh routing.
 *
 * Routing Rules:
 * 1. Checks duplicate cache; drops already-seen packet IDs.
 * 2. Caches packet ID BEFORE forwarding to prevent loops across concurrent paths.
 * 3. Delivers locally if packet.destinationId matches localNodeId.
 * 4. If destination, generates end-to-end ACK packet back to sender (if DATA packet).
 * 5. If not destination, checks TTL. If TTL <= 1, drops with TtlExpired.
 * 6. If TTL > 1, decrements TTL by 1, preserves packetId/messageId, and floods to all connected peers EXCEPT ingress peer.
 * 7. Enforces bounded per-peer forwarding queues (max 64 frames). Frames are drained
 *    by a per-peer worker so packet reception never blocks on a slow link. A link
 *    rejection requeues the frame with bounded backoff and emits LinkSendFailed
 *    when that peer's attempts are exhausted.
 * 8. Retries an unacknowledged originated message with fresh packet IDs and bounded
 *    exponential backoff; emits MessageDeliveryFailed when attempts are exhausted.
 * 9. Reserves the all-zero PeerId as BROADCAST. Broadcast DATA/CONTROL is delivered
 *    by every receiver once, is never ACKed, and is never retried end-to-end.
 */
class MeshRouter(
    val localPeerId: PeerId,
    private val transport: PacketTransport,
    private val codec: PacketCodec = PacketCodec(),
    private val validator: PacketValidator = PacketValidator(),
    private val idGenerator: PacketIdGenerator = PacketIdGenerator(),
    val duplicateCache: DuplicateCache = DuplicateCache(),
    val forwardingQueue: ForwardingQueue = ForwardingQueue(maxQueueSize = 64),
    val ackManager: AckManager = AckManager(localPeerId, idGenerator),
    private val retryPolicy: RetryPolicy = RetryPolicy(),
    private val linkSendMaxAttempts: Int = 3,
    private val linkSendBackoff: RetryPolicy = RetryPolicy(initialDelayMs = 200L, maxDelayMs = 2_000L),
    private val scope: CoroutineScope = CoroutineScope(Dispatchers.Default)
) {
    init {
        require(linkSendMaxAttempts >= 1) { "linkSendMaxAttempts must be at least 1" }
    }

    private val _events = MutableSharedFlow<MeshEvent>(extraBufferCapacity = 128)
    val events: SharedFlow<MeshEvent> = _events.asSharedFlow()

    private val sequenceCounter = AtomicLong(0L)

    private val retryLock = Any()
    private val retryJobs = HashMap<ByteArrayKey, Job>()
    private var retryGeneration = 0L
    private var retriesStopped = false

    private val outboundLock = Any()
    private val outboundWorkers = HashMap<PeerId, OutboundWorker>()
    private var outboundStopped = false

    private var receiveJob: Job? = null

    private class OutboundWorker(
        val signal: Channel<Unit>,
        val job: Job
    )

    /**
     * Starts listening to inbound frames from the transport.
     */
    fun start() {
        if (receiveJob != null) return
        synchronized(retryLock) {
            retriesStopped = false
        }
        synchronized(outboundLock) {
            outboundStopped = false
        }
        receiveJob = scope.launch {
            transport.receivedFrames.collect { frame ->
                processReceivedFrame(frame)
            }
        }
    }

    fun stop() {
        receiveJob?.cancel()
        receiveJob = null

        val retries = synchronized(retryLock) {
            retriesStopped = true
            retryGeneration++
            val active = retryJobs.values.toList()
            retryJobs.clear()
            active
        }
        retries.forEach { it.cancel() }

        val workers = synchronized(outboundLock) {
            outboundStopped = true
            val active = outboundWorkers.values.toList()
            outboundWorkers.clear()
            active
        }
        workers.forEach { it.job.cancel() }

        forwardingQueue.clearAll()
        ackManager.clear()
    }

    /**
     * Originates a logical DATA message from this local node to [destination].
     *
     * @return The unique 16-byte messageId representing this logical message.
     */
    suspend fun sendMessage(
        destination: PeerId,
        payload: ByteArray,
        ttl: Int = ProtocolLimits.INITIAL_TTL
    ): ByteArrayKey {
        require(destination != PeerId.BROADCAST) {
            "Use sendBroadcast for the reserved broadcast destination"
        }

        val messageId = idGenerator.generateId()
        val packetId = idGenerator.generateId()
        val msgKey = messageId.asKey()
        val pktKey = packetId.asKey()

        val packet = MeshPacket(
            protocolVersion = ProtocolLimits.PROTOCOL_VERSION,
            packetId = packetId,
            messageId = messageId,
            sourceId = localPeerId.toByteArray(),
            destinationId = destination.toByteArray(),
            packetType = PacketType.DATA,
            ttl = ttl,
            sequenceNumber = sequenceCounter.getAndIncrement(),
            payload = payload
        )

        // Track for end-to-end delivery and retransmissions
        ackManager.trackOutboundMessage(msgKey, destination, payload, ttl, pktKey)

        // Mark our own packet as seen to suppress loops back to self
        duplicateCache.insert(pktKey)

        // Schedule the first end-to-end retry before flooding. The ACK path
        // cancels this job if the destination confirms delivery in time.
        scheduleRetry(msgKey, retryNumber = 1)

        // Flood to all currently connected peers
        floodPacket(packet, ingressPeer = null)

        return msgKey
    }

    /**
     * Originates a broadcast DATA message.
     *
     * Broadcast semantics (see docs/ble-protocol.md):
     * - Every receiver that sees the packet for the first time delivers it.
     * - No receiver generates an ACK.
     * - The origin does not deliver its own broadcast and does not retry it.
     * - Relays decrement TTL and never forward back to the ingress peer.
     */
    suspend fun sendBroadcast(
        payload: ByteArray,
        ttl: Int = ProtocolLimits.INITIAL_TTL
    ): ByteArrayKey {
        val messageId = idGenerator.generateId()
        val packetId = idGenerator.generateId()

        val packet = MeshPacket(
            protocolVersion = ProtocolLimits.PROTOCOL_VERSION,
            packetId = packetId,
            messageId = messageId,
            sourceId = localPeerId.toByteArray(),
            destinationId = PeerId.BROADCAST.toByteArray(),
            packetType = PacketType.DATA,
            ttl = ttl,
            sequenceNumber = sequenceCounter.getAndIncrement(),
            payload = payload
        )

        // Suppress reflections of our own broadcast.
        duplicateCache.insert(packetId.asKey())
        floodPacket(packet, ingressPeer = null)

        return messageId.asKey()
    }

    /**
     * Sends a low-latency, unacknowledged unicast CONTROL packet (e.g. real-time
     * E2EE voice audio frames). Routed multi-hop with TTL and duplicate cache,
     * with no end-to-end ACK or retry delay.
     */
    suspend fun sendControl(
        destination: PeerId,
        payload: ByteArray,
        ttl: Int = ProtocolLimits.INITIAL_TTL
    ): ByteArrayKey {
        require(destination != PeerId.BROADCAST) {
            "Use sendBroadcast for the reserved broadcast destination"
        }

        val messageId = idGenerator.generateId()
        val packetId = idGenerator.generateId()

        val packet = MeshPacket(
            protocolVersion = ProtocolLimits.PROTOCOL_VERSION,
            packetId = packetId,
            messageId = messageId,
            sourceId = localPeerId.toByteArray(),
            destinationId = destination.toByteArray(),
            packetType = PacketType.CONTROL,
            ttl = ttl,
            sequenceNumber = sequenceCounter.getAndIncrement(),
            payload = payload
        )

        duplicateCache.insert(packetId.asKey())
        floodPacket(packet, ingressPeer = null)
        return messageId.asKey()
    }

    /**
     * Retries sending a previously originated message using a fresh packet ID.
     *
     * Manual retries reschedule the automatic retry chain so a caller cannot
     * accidentally create two concurrent retry loops for the same message.
     */
    suspend fun retryMessage(messageId: ByteArrayKey): Boolean {
        val pending = ackManager.getPending(messageId) ?: return false
        cancelRetry(messageId)

        val retryPacket = ackManager.prepareRetry(messageId)
        if (retryPacket == null) {
            _events.emit(
                MeshEvent.MessageDeliveryFailed(
                    messageId = messageId,
                    destination = pending.destination,
                    reason = "No end-to-end ACK after ${ackManager.maxRetries} transmission attempts"
                )
            )
            return false
        }

        // Cache the new packetId so our own node won't process reflections
        duplicateCache.insert(retryPacket.packetId.asKey())
        floodPacket(retryPacket, ingressPeer = null)

        val updated = ackManager.getPending(messageId)
        if (updated != null) {
            scheduleRetry(messageId, retryNumber = updated.attempts)
        }
        return true
    }

    private fun scheduleRetry(messageId: ByteArrayKey, retryNumber: Int) {
        cancelRetry(messageId)
        launchRetry(messageId, retryNumber)
    }

    private fun launchRetry(messageId: ByteArrayKey, retryNumber: Int) {
        synchronized(retryLock) {
            if (retriesStopped) return
            val generation = retryGeneration
            val delayMs = retryPolicy.delayBeforeRetry(retryNumber)

            val job = scope.launch {
                delay(delayMs)
                if (!isRetryActive(generation)) return@launch

                val pending = ackManager.getPending(messageId) ?: return@launch
                val retryPacket = ackManager.prepareRetry(messageId)
                if (retryPacket == null) {
                    _events.emit(
                        MeshEvent.MessageDeliveryFailed(
                            messageId = messageId,
                            destination = pending.destination,
                            reason = "No end-to-end ACK after ${ackManager.maxRetries} transmission attempts"
                        )
                    )
                    return@launch
                }

                duplicateCache.insert(retryPacket.packetId.asKey())
                floodPacket(retryPacket, ingressPeer = null)

                if (ackManager.isPending(messageId) && isRetryActive(generation)) {
                    launchRetry(messageId, retryNumber + 1)
                }
            }
            retryJobs[messageId] = job
            job.invokeOnCompletion {
                synchronized(retryLock) {
                    if (retryJobs[messageId] === job) {
                        retryJobs.remove(messageId)
                    }
                }
            }
        }
    }

    private fun isRetryActive(generation: Long): Boolean = synchronized(retryLock) {
        !retriesStopped && generation == retryGeneration
    }

    private fun cancelRetry(messageId: ByteArrayKey) {
        synchronized(retryLock) {
            retryJobs.remove(messageId)?.cancel()
        }
    }

    /**
     * Handles an incoming frame from [transport].
     */
    suspend fun processReceivedFrame(frame: ReceivedFrame) {
        val packet = try {
            codec.decode(frame.bytes)
        } catch (e: PacketValidationException) {
            _events.emit(MeshEvent.PacketRejected("Validation failed: ${e.message}", e))
            return
        } catch (e: Exception) {
            _events.emit(MeshEvent.PacketRejected("Decode exception: ${e.message}"))
            return
        }

        handlePacket(packet, ingressPeer = frame.from)
    }

    /**
     * Core controlled flooding decision logic.
     */
    suspend fun handlePacket(packet: MeshPacket, ingressPeer: PeerId?) {
        val packetKey = packet.packetId.asKey()
        val messageKey = packet.messageId.asKey()

        // 1. Duplicate check: drop immediately if already seen
        if (duplicateCache.contains(packetKey)) {
            _events.emit(MeshEvent.DuplicateDropped(packetKey))
            return
        }

        // 2. Insert into duplicate cache BEFORE forwarding to prevent loops across multi-paths
        duplicateCache.insert(packetKey)

        val sourcePeer = PeerId.fromByteArray(packet.sourceId)
        val destinationPeer = PeerId.fromByteArray(packet.destinationId)

        // 3. Reserved broadcast destination: deliver once, relay, never ACK.
        if (destinationPeer == PeerId.BROADCAST) {
            if (packet.packetType == PacketType.ACK) {
                _events.emit(MeshEvent.PacketRejected("Broadcast ACKs are not permitted"))
                return
            }

            _events.emit(
                MeshEvent.MessageDelivered(
                    messageId = messageKey,
                    source = sourcePeer,
                    packet = packet
                )
            )

            if (packet.ttl <= 1) {
                _events.emit(MeshEvent.TtlExpired(packetKey, messageKey))
                return
            }

            floodPacket(packet.copy(ttl = packet.ttl - 1), ingressPeer = ingressPeer)
            return
        }

        // 4. Check if destination is local node
        if (destinationPeer == localPeerId) {
            when (packet.packetType) {
                PacketType.DATA -> {
                    // Deliver locally
                    _events.emit(
                        MeshEvent.MessageDelivered(
                            messageId = messageKey,
                            source = sourcePeer,
                            packet = packet
                        )
                    )

                    // Generate ACK back to sender
                    val ackPacket = ackManager.createAckFor(packet)
                    val ackPktKey = ackPacket.packetId.asKey()
                    duplicateCache.insert(ackPktKey)
                    floodPacket(ackPacket, ingressPeer = null)
                }

                PacketType.ACK -> {
                    val pending = ackManager.onAckReceived(packet)
                    if (pending != null) {
                        cancelRetry(messageKey)
                        _events.emit(
                            MeshEvent.EndToEndAckReceived(
                                messageId = messageKey,
                                acknowledgedBy = sourcePeer
                            )
                        )
                    }
                }

                PacketType.CONTROL -> {
                    _events.emit(
                        MeshEvent.MessageDelivered(
                            messageId = messageKey,
                            source = sourcePeer,
                            packet = packet
                        )
                    )
                }
            }
            return
        }

        // 5. Packet is not for local node: check TTL budget for relaying
        if (packet.ttl <= 1) {
            _events.emit(MeshEvent.TtlExpired(packetKey, messageKey))
            return
        }

        // 6. Forward with decremented TTL
        val forwardedPacket = packet.copy(ttl = packet.ttl - 1)
        floodPacket(forwardedPacket, ingressPeer = ingressPeer)
    }

    /**
     * Stages [packet] for every connected peer except [ingressPeer].
     *
     * Frames are queued per peer and drained by a dedicated worker. This method
     * therefore never blocks packet reception on a slow link, and a failed send
     * to one peer cannot prevent forwarding to the others.
     */
    private suspend fun floodPacket(packet: MeshPacket, ingressPeer: PeerId?) {
        val targets = transport.connectedPeers().filter { it != ingressPeer }
        if (targets.isEmpty()) return

        val encoded = codec.encode(packet)
        val packetKey = packet.packetId.asKey()
        val messageKey = packet.messageId.asKey()
        val destination = PeerId.fromByteArray(packet.destinationId)
        val queuedPeers = mutableSetOf<PeerId>()

        for (peer in targets) {
            // Real-time CONTROL frames (e.g. live voice) should not stall the queue
            // with link-layer retries; drop stale voice frames if the link is busy.
            val initialAttempts = if (packet.packetType == PacketType.CONTROL) {
                linkSendMaxAttempts
            } else {
                1
            }
            val entry = QueuedFrame(
                frame = encoded,
                packetId = packetKey,
                messageId = messageKey,
                attempts = initialAttempts
            )
            if (forwardingQueue.enqueue(peer, entry)) {
                queuedPeers.add(peer)
                scheduleDrain(peer)
            } else {
                _events.emit(MeshEvent.ForwardingQueueFull(peer, packetKey))
            }
        }

        if (queuedPeers.isNotEmpty()) {
            _events.emit(
                MeshEvent.PacketRelayed(
                    packetId = packetKey,
                    messageId = messageKey,
                    packetType = packet.packetType,
                    destination = destination,
                    forwardedTo = queuedPeers
                )
            )
        }
    }

    /**
     * Ensures a drain worker exists for [peerId] and wakes it.
     */
    private fun scheduleDrain(peerId: PeerId) {
        val worker = synchronized(outboundLock) {
            if (outboundStopped) return
            outboundWorkers[peerId] ?: createWorkerLocked(peerId)
        }
        worker.signal.trySend(Unit)
    }

    /**
     * Creates a lazily-started worker so the worker is registered before it can
     * ever complete and unregister itself. Caller must hold [outboundLock].
     */
    private fun createWorkerLocked(peerId: PeerId): OutboundWorker {
        val signal = Channel<Unit>(Channel.CONFLATED)
        lateinit var worker: OutboundWorker

        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                for (ignored in signal) {
                    drainPeer(peerId)
                }
            } finally {
                synchronized(outboundLock) {
                    if (outboundWorkers[peerId] === worker) {
                        outboundWorkers.remove(peerId)
                    }
                }
            }
        }

        worker = OutboundWorker(signal, job)
        outboundWorkers[peerId] = worker
        job.invokeOnCompletion {
            synchronized(outboundLock) {
                if (outboundWorkers[peerId] === worker) {
                    outboundWorkers.remove(peerId)
                }
            }
        }
        job.start()
        return worker
    }

    /**
     * Drains queued frames for one peer. A rejected send is retried at the head
     * of the queue with bounded exponential backoff; after the attempt bound the
     * frame is dropped and a hop-level failure event is emitted.
     */
    private suspend fun drainPeer(peerId: PeerId) {
        while (true) {
            if (synchronized(outboundLock) { outboundStopped }) return

            val entry = forwardingQueue.pollEntry(peerId) ?: return

            if (peerId !in transport.connectedPeers()) {
                forwardingQueue.clearPeer(peerId)
                return
            }

            when (val result = transport.send(peerId, entry.frame)) {
                SendResult.Accepted -> Unit

                is SendResult.Rejected -> {
                    if (entry.attempts >= linkSendMaxAttempts) {
                        _events.emit(
                            MeshEvent.LinkSendFailed(
                                targetPeer = peerId,
                                packetId = entry.packetId,
                                messageId = entry.messageId,
                                attempts = entry.attempts,
                                reason = result.reason
                            )
                        )
                    } else {
                        val next = entry.copy(attempts = entry.attempts + 1)
                        if (forwardingQueue.requeueFront(peerId, next)) {
                            delay(linkSendBackoff.delayBeforeRetry(entry.attempts))
                            continue
                        }
                        _events.emit(MeshEvent.ForwardingQueueFull(peerId, entry.packetId))
                    }
                }
            }
        }
    }
}
