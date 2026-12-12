package com.jss.bitchat.core.bluetooth

import android.bluetooth.BluetoothDevice
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.SystemClock
import com.jss.bitchat.core.mesh.LinkEvent
import com.jss.bitchat.core.mesh.PeerId
import com.jss.bitchat.core.mesh.ReceivedFrame
import com.jss.bitchat.core.mesh.SendResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.coroutines.coroutineContext

/**
 * Owns BLE links, the GATT client/server roles, handshakes, and ready-peer
 * bookkeeping. Higher layers only see PeerIds and complete frames.
 */
class BleConnectionManager(
    private val context: Context,
    val localHandshake: BleHandshake,
    externalScope: CoroutineScope? = null,
    private val scanner: BleScanner = BleScanner(context),
    private val advertiser: BleAdvertiser = BleAdvertiser(context),
    private val maxConnections: Int = 4,
    private val targetMtu: Int = 247,
    private val handshakeReadAttempts: Int = 4,
    private val handshakeRetryDelayMs: Long = 250L,
    private val reconnectBackoff: ReconnectBackoff = ReconnectBackoff(),
    private val timeProvider: () -> Long = { System.currentTimeMillis() },
    private val elapsedTimeProvider: () -> Long = { SystemClock.elapsedRealtime() }
) {
    private val scope = externalScope ?: CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val ownsScope = externalScope == null

    private val _receivedFrames = MutableSharedFlow<ReceivedFrame>(extraBufferCapacity = 128)
    val receivedFrames: SharedFlow<ReceivedFrame> = _receivedFrames.asSharedFlow()

    private val _linkEvents = MutableSharedFlow<LinkEvent>(extraBufferCapacity = 64)
    val linkEvents: SharedFlow<LinkEvent> = _linkEvents.asSharedFlow()

    private val lock = Any()
    private val centralLinksByAddress = HashMap<String, Link>()
    private val peripheralLinksByAddress = HashMap<String, Link>()
    private val linksByPeer = HashMap<PeerId, Link>()
    private val fragmenter = FrameFragmenter()

    private val reconnectAttempts = LinkedHashMap<String, Int>()
    private val nextReconnectAtMs = LinkedHashMap<String, Long>()
    private val recentDevices = LinkedHashMap<String, BluetoothDevice>()
    private val reconnectJobs = HashMap<String, Job>()

    private var scanJob: Job? = null
    private var scanCycleJob: Job? = null
    private var advStateJob: Job? = null
    private var scanStateJob: Job? = null
    @Volatile
    private var appInForeground: Boolean = true
    @Volatile
    private var highThroughputMode: Boolean = false
    private var started = false

    private class Link(
        val address: String,
        val role: BleLinkRole,
        val session: BleLinkSession,
        val reassembler: FrameReassembler,
        @Volatile var client: BleGattClient?
    ) {
        val sendMutex = Mutex()
    }

    private val serverListener = object : BleGattServer.Listener {
        override fun onPeerConnected(address: String) {
            // Keep peripheral links strictly separate from central links so
            // Android's dual-role callbacks on the same MAC address never
            // corrupt an in-progress BleGattClient bring-up.
            ensurePeripheralLink(address)
        }

        override fun onPeerDisconnected(address: String) {
            val link = synchronized(lock) { peripheralLinksByAddress[address] } ?: return
            handleLinkDown(link, "Peripheral disconnected")
        }

        override fun onMtuChanged(address: String, mtu: Int) {
            ensurePeripheralLink(address).session.onMtuChanged(mtu)
        }

        override fun onRxFrame(address: String, value: ByteArray) {
            val link = synchronized(lock) { peripheralLinksByAddress[address] } ?: return
            handleDataFragment(link, value)
        }

        override fun onControlFrame(address: String, value: ByteArray) {
            val link = ensurePeripheralLink(address)
            handleIncomingControl(link, value)
        }

        override fun onControlRead(address: String): ByteArray? {
            return if (started) localHandshake.toByteArray() else null
        }

        override fun isPeerReady(address: String): Boolean {
            return synchronized(lock) {
                peripheralLinksByAddress[address]?.session?.isReady == true
            }
        }

        override fun onNotificationSent(address: String, status: Int) {
            // Notification delivery is awaited via BleGattServer.sendTxSuspend.
        }
    }

    private fun ensurePeripheralLink(address: String): Link {
        synchronized(lock) {
            peripheralLinksByAddress[address]?.let { return it }
            val link = Link(
                address = address,
                role = BleLinkRole.PERIPHERAL,
                session = BleLinkSession(
                    localHandshake = localHandshake,
                    role = BleLinkRole.PERIPHERAL,
                    remoteAddress = address
                ),
                reassembler = FrameReassembler(),
                client = null
            )
            link.session.onConnected()
            peripheralLinksByAddress[address] = link
            return link
        }
    }

    private val server: BleGattServer = BleGattServer(context, serverListener)

    // ---------------------------------------------------------------------
    // Lifecycle
    // ---------------------------------------------------------------------

    fun start(): Boolean {
        if (started) return true
        if (!BlePermissions.hasAllPermissions(context)) {
            _linkEvents.tryEmit(LinkEvent.Failed(null, "Missing BLE runtime permissions"))
            return false
        }
        started = true

        synchronized(lock) {
            reconnectAttempts.clear()
            nextReconnectAtMs.clear()
            recentDevices.clear()
        }

        val serverReady = server.open()
        if (!serverReady) {
            _linkEvents.tryEmit(LinkEvent.Failed(null, "GATT server unavailable"))
        }

        advStateJob = scope.launch {
            advertiser.state.collect { st ->
                when (st) {
                    is BleAdvertiseState.Failed ->
                        _linkEvents.tryEmit(LinkEvent.Failed(null, "BLE Advertise: ${st.reason}"))
                    BleAdvertiseState.Advertising ->
                        _linkEvents.tryEmit(LinkEvent.Failed(null, "BLE Advertising active"))
                    else -> Unit
                }
            }
        }
        scanStateJob = scope.launch {
            scanner.state.collect { st ->
                when (st) {
                    is BleScanState.Failed ->
                        _linkEvents.tryEmit(LinkEvent.Failed(null, "BLE Scan: ${st.reason}"))
                    BleScanState.Scanning ->
                        _linkEvents.tryEmit(LinkEvent.Failed(null, "BLE Scanning active"))
                    else -> Unit
                }
            }
        }

        applyAdvertisingPowerProfile()

        scanJob = scope.launch {
            scanner.discoveredPeers.collect { peer ->
                maybeConnect(peer)
            }
        }
        val initialScanMode = if (appInForeground) {
            ScanSettings.SCAN_MODE_BALANCED
        } else {
            ScanSettings.SCAN_MODE_LOW_POWER
        }
        val scanOk = scanner.startScanning(scanMode = initialScanMode)
        restartScanDutyCycle(alreadyScanningInitialWindow = scanOk)

        return serverReady || scanOk
    }

    /**
     * Switches BLE advertising and scanning between foreground (responsive discovery)
     * and background (low-power duty-cycled discovery) to avoid excessive battery drain.
     * Existing GATT links stay active and receive messages/calls immediately in both modes.
     */
    fun setAppInForeground(inForeground: Boolean) {
        if (appInForeground == inForeground) return
        appInForeground = inForeground
        if (!started) return
        applyAdvertisingPowerProfile()
        restartScanDutyCycle(alreadyScanningInitialWindow = false)
    }

    /**
     * Requests high BLE connection priority (11-15 ms interval) during active voice
     * calls or file transfers, and returns to balanced priority (~30-50 ms) during
     * normal chat standby to preserve battery.
     */
    fun setHighThroughputMode(enabled: Boolean) {
        if (highThroughputMode == enabled) return
        highThroughputMode = enabled
        if (!started) return
        val clients = synchronized(lock) {
            centralLinksByAddress.values.mapNotNull { it.client }
        }
        for (client in clients) {
            if (enabled) client.requestHighPriority() else client.requestBalancedPriority()
        }
        restartScanDutyCycle(alreadyScanningInitialWindow = false)
    }

    private fun applyAdvertisingPowerProfile() {
        advertiser.stopAdvertising()
        if (appInForeground) {
            advertiser.startAdvertising(
                advertiseMode = AdvertiseSettings.ADVERTISE_MODE_BALANCED,
                txPowerLevel = AdvertiseSettings.ADVERTISE_TX_POWER_MEDIUM
            )
        } else {
            advertiser.startAdvertising(
                advertiseMode = AdvertiseSettings.ADVERTISE_MODE_LOW_POWER,
                txPowerLevel = AdvertiseSettings.ADVERTISE_TX_POWER_LOW
            )
        }
    }

    private fun restartScanDutyCycle(alreadyScanningInitialWindow: Boolean) {
        scanCycleJob?.cancel()
        scanCycleJob = scope.launch {
            var skipFirstStart = alreadyScanningInitialWindow
            while (started) {
                val hasPeers = readyPeers().isNotEmpty()
                // During active voice calls or file transfers with a peer connected,
                // pause scanning so the radio isn't burning extra power or contending.
                if (highThroughputMode && hasPeers) {
                    scanner.stopScanning()
                    skipFirstStart = false
                    delay(10_000L)
                    continue
                }

                val scanMode: Int
                val scanOnMs: Long
                val scanOffMs: Long
                when {
                    appInForeground && !hasPeers -> {
                        scanMode = ScanSettings.SCAN_MODE_BALANCED
                        scanOnMs = 10_000L
                        scanOffMs = 8_000L
                    }
                    appInForeground && hasPeers -> {
                        scanMode = ScanSettings.SCAN_MODE_LOW_POWER
                        scanOnMs = 6_000L
                        scanOffMs = 24_000L
                    }
                    else -> {
                        // Background: low-power hardware-offloaded scan for 5s, sleep 35s
                        scanMode = ScanSettings.SCAN_MODE_LOW_POWER
                        scanOnMs = 5_000L
                        scanOffMs = 35_000L
                    }
                }

                if (!skipFirstStart) {
                    scanner.startScanning(scanMode = scanMode)
                }
                skipFirstStart = false

                delay(scanOnMs)
                if (!started) break
                scanner.stopScanning()
                delay(scanOffMs)
            }
        }
    }

    fun stop() {
        if (!started) return
        started = false

        scanCycleJob?.cancel()
        scanCycleJob = null
        scanJob?.cancel()
        scanJob = null
        advStateJob?.cancel()
        advStateJob = null
        scanStateJob?.cancel()
        scanStateJob = null
        scanner.stopScanning()
        advertiser.stopAdvertising()

        val jobs = synchronized(lock) {
            val active = reconnectJobs.values.toList()
            reconnectJobs.clear()
            active
        }
        jobs.forEach { it.cancel() }

        val links = synchronized(lock) {
            centralLinksByAddress.values.toList() + peripheralLinksByAddress.values.toList()
        }
        for (link in links) {
            closeLinkResources(link)
        }
        synchronized(lock) {
            centralLinksByAddress.clear()
            peripheralLinksByAddress.clear()
            linksByPeer.clear()
            reconnectAttempts.clear()
            nextReconnectAtMs.clear()
            recentDevices.clear()
        }
        server.close()

        if (ownsScope) {
            scope.cancel()
        }
    }

    fun readyPeers(): Set<PeerId> {
        return synchronized(lock) {
            linksByPeer.filterValues { it.session.isReady }.keys.toSet()
        }
    }

    // ---------------------------------------------------------------------
    // Central/client bring-up
    // ---------------------------------------------------------------------

    private fun maybeConnect(peer: DiscoveredBlePeer) {
        val device = peer.bluetoothDevice ?: return
        val address = peer.address
        synchronized(lock) {
            recentDevices[address] = device
            trimBackoffState()
        }
        if (!canAttemptConnection(address)) return
        _linkEvents.tryEmit(LinkEvent.Failed(null, "Found BitChat peer $address (RSSI ${peer.rssi}), connecting…"))
        startCentralConnection(address, device)
    }

    private fun canAttemptConnection(address: String): Boolean = synchronized(lock) {
        if (!started) return@synchronized false
        if (centralLinksByAddress.containsKey(address)) return@synchronized false
        if (peripheralLinksByAddress[address]?.session?.isReady == true) return@synchronized false
        if (linksByPeer.size >= maxConnections) return@synchronized false
        val nextAt = nextReconnectAtMs[address] ?: return@synchronized true
        elapsedTimeProvider() >= nextAt
    }

    private fun startCentralConnection(address: String, device: BluetoothDevice) {
        val session = BleLinkSession(
            localHandshake = localHandshake,
            role = BleLinkRole.CENTRAL,
            remoteAddress = address
        )
        session.markConnecting()

        val link = Link(
            address = address,
            role = BleLinkRole.CENTRAL,
            session = session,
            reassembler = FrameReassembler(),
            client = null
        )
        synchronized(lock) {
            if (!started || centralLinksByAddress.containsKey(address)) return
            if (linksByPeer.size >= maxConnections) return
            centralLinksByAddress[address] = link
        }

        val client = BleGattClient(context, clientListener(link))
        link.client = client
        if (!client.connect(device)) {
            failLink(link, "connectGatt failed for $address")
        }
    }

    private fun clientListener(link: Link): BleGattClient.Listener {
        return object : BleGattClient.Listener {
            override fun onConnected() {
                link.session.onConnected()
                scope.launch {
                    bringUpCentral(link)
                }
            }

            override fun onDisconnected(status: Int) {
                handleLinkDown(link, "GATT disconnected (status=$status)")
            }

            override fun onMtuChanged(mtu: Int) {
                link.session.onMtuChanged(mtu)
            }

            override fun onRxFrame(value: ByteArray) {
                handleDataFragment(link, value)
            }

            override fun onControlFrame(value: ByteArray) {
                handleIncomingControl(link, value)
            }
        }
    }

    private suspend fun bringUpCentral(link: Link) {
        if (!isCurrentLink(link)) return
        val client = link.client ?: run {
            failLink(link, "GATT client missing")
            return
        }

        // Clear any stale cached GATT attribute handles (prevents status=1
        // GATT_INVALID_HANDLE when the remote phone restarted its GATT server)
        // and settle briefly before service discovery.
        client.refreshDeviceCache()
        delay(300L)
        if (!isCurrentLink(link)) return

        var discovery = client.discoverServices()
        if (discovery !is GattOpResult.Success && isCurrentLink(link)) {
            delay(500L)
            discovery = client.discoverServices()
        }
        if (discovery !is GattOpResult.Success) {
            failLink(link, "Service discovery failed: ${describe(discovery)}")
            return
        }
        if (!isCurrentLink(link)) return

        if (!client.verifyService()) {
            failLink(link, "Required service/characteristics missing")
            return
        }

        val mtuResult = client.requestMtu(targetMtu)
        val negotiatedMtu = when (mtuResult) {
            is GattOpResult.Success -> mtuResult.mtu ?: client.mtu
            else -> maxOf(client.mtu, BleLinkSession.MIN_HANDSHAKE_MTU)
        }
        link.session.onMtuChanged(negotiatedMtu)
        client.requestHighPriority()
        if (!isCurrentLink(link)) return

        val notifications = client.enableNotifications()
        if (notifications !is GattOpResult.Success) {
            failLink(link, "Notification setup failed: ${describe(notifications)}")
            return
        }
        if (!isCurrentLink(link)) return

        val localBytes = link.session.beginHandshake().getOrElse { error ->
            failLink(link, error.message ?: "Handshake start failed")
            return
        }

        val write = client.writeControl(localBytes)
        if (write !is GattOpResult.Success) {
            failLink(link, "Handshake write failed: ${describe(write)}")
            return
        }

        var remoteBytes: ByteArray? = null
        for (attempt in 0 until handshakeReadAttempts) {
            if (link.session.isReady) return
            val read = client.readControl()
            if (read is GattOpResult.Success) {
                val value = read.value
                if (value != null && value.size == BleHandshake.WIRE_SIZE_BYTES) {
                    remoteBytes = value
                    break
                }
            }
            if (attempt < handshakeReadAttempts - 1) {
                delay(handshakeRetryDelayMs)
            }
        }

        if (remoteBytes == null) {
            failLink(link, "Remote handshake was not available")
            return
        }
        completeHandshake(link, remoteBytes)
        if (!highThroughputMode) {
            client.requestBalancedPriority()
        }
    }

    // ---------------------------------------------------------------------
    // Handshake and data
    // ---------------------------------------------------------------------

    private fun handleIncomingControl(link: Link, bytes: ByteArray) {
        if (link.session.isReady) return
        // Receiving a full 27-byte handshake proves the link can carry at least
        // MTU 30, even if the server's onMtuChanged callback is delivered late.
        if (bytes.size == BleHandshake.WIRE_SIZE_BYTES &&
            link.session.mtu < BleLinkSession.MIN_HANDSHAKE_MTU
        ) {
            link.session.onMtuChanged(BleLinkSession.MIN_HANDSHAKE_MTU)
        }
        completeHandshake(link, bytes)
    }

    private fun completeHandshake(link: Link, bytes: ByteArray) {
        if (link.session.isReady) return
        when (val result = link.session.onRemoteHandshake(bytes)) {
            is HandshakeNegotiationResult.Compatible -> {
                registerReadyLink(link, result.remotePeerId)
            }

            is HandshakeNegotiationResult.Incompatible -> {
                failLink(link, result.reason)
            }
        }
    }

    private fun registerReadyLink(link: Link, peerId: PeerId) {
        var closeNewLink = false
        var replacedLink: Link? = null

        synchronized(lock) {
            val existing = linksByPeer[peerId]
            if (existing != null && existing !== link) {
                val existingUsable = isLinkTransmittable(existing)
                val newUsable = isLinkTransmittable(link)
                val preferredRole = if (localHandshake.peerId.value < peerId.value) {
                    BleLinkRole.CENTRAL
                } else {
                    BleLinkRole.PERIPHERAL
                }
                when {
                    newUsable && !existingUsable -> {
                        replacedLink = existing
                        linksByPeer[peerId] = link
                    }
                    existingUsable && !newUsable -> closeNewLink = true
                    existing.role == preferredRole -> closeNewLink = true
                    link.role == preferredRole -> {
                        replacedLink = existing
                        linksByPeer[peerId] = link
                    }
                    else -> closeNewLink = true
                }
            } else {
                linksByPeer[peerId] = link
            }
        }

        if (closeNewLink) {
            // Do not tear down the underlying shared ACL connection if the kept
            // link uses the same MAC address; simply leave this secondary link
            // unregistered in linksByPeer.
            return
        }
        if (replacedLink != null && replacedLink!!.address != link.address) {
            failLink(replacedLink!!, "Replaced by preferred link to $peerId", allowReconnect = false)
        }

        onLinkReady(link.address)
        _linkEvents.tryEmit(LinkEvent.Connected(peerId))
    }

    private fun handleDataFragment(link: Link, bytes: ByteArray) {
        if (!link.session.isReady) return
        val peerId = link.session.remotePeerId ?: return

        when (val result = link.reassembler.onFragmentReceived(peerId, bytes)) {
            is ReassemblyResult.Complete -> {
                _receivedFrames.tryEmit(
                    ReceivedFrame(
                        from = peerId,
                        bytes = result.frame,
                        receivedAtEpochMs = timeProvider()
                    )
                )
            }

            is ReassemblyResult.Rejected -> {
                // Malformed fragments are dropped. They must not tear down an
                // otherwise healthy link.
            }

            is ReassemblyResult.DuplicateFragment,
            is ReassemblyResult.Incomplete -> {
                // Nothing to deliver yet.
            }
        }
    }

    suspend fun send(peerId: PeerId, frame: ByteArray): SendResult {
        val primary = synchronized(lock) { linksByPeer[peerId] }
            ?: return SendResult.Rejected("Peer $peerId is not READY")
        if (!primary.session.isReady) {
            return SendResult.Rejected("Peer $peerId is not READY")
        }

        val primaryResult = sendOverLink(primary, peerId, frame)
        if (primaryResult is SendResult.Accepted) {
            return primaryResult
        }

        // Dual-role resilience: if the primary link failed (e.g. unsubscribed peripheral
        // or stale handle) and we have an alternate READY link in the opposite role to
        // this same peer, promote it and immediately retry before giving up.
        val alternate = synchronized(lock) {
            val candidate = (centralLinksByAddress.values + peripheralLinksByAddress.values)
                .firstOrNull {
                    it !== primary &&
                        it.session.isReady &&
                        it.session.remotePeerId == peerId &&
                        isLinkTransmittable(it)
                }
            if (candidate != null) {
                linksByPeer[peerId] = candidate
            }
            candidate
        } ?: return primaryResult

        return sendOverLink(alternate, peerId, frame)
    }

    private fun isLinkTransmittable(link: Link): Boolean {
        if (!link.session.isReady) return false
        return when (link.role) {
            BleLinkRole.CENTRAL -> link.client?.isConnected == true
            BleLinkRole.PERIPHERAL -> server.isTxSubscribed(link.address)
        }
    }

    private suspend fun sendOverLink(link: Link, peerId: PeerId, frame: ByteArray): SendResult {
        return link.sendMutex.withLock {
            val safeAttPayloadBytes = minOf(
                link.session.usableAttPayloadBytes(),
                MAX_SAFE_GATT_FRAGMENT_BYTES
            )
            val fragments = try {
                fragmenter.fragment(
                    logicalFrame = frame,
                    usableAttPayloadBytes = safeAttPayloadBytes
                )
            } catch (e: IllegalArgumentException) {
                return@withLock SendResult.Rejected(e.message ?: "Frame fragmentation failed")
            }

            for ((index, fragment) in fragments.withIndex()) {
                val result = when (link.role) {
                    BleLinkRole.CENTRAL -> {
                        link.client?.writeRx(fragment)
                            ?: GattOpResult.Failure(-1, "GATT client missing")
                    }

                    BleLinkRole.PERIPHERAL -> {
                        if (server.sendTxSuspend(link.address, fragment)) {
                            GattOpResult.Success()
                        } else {
                            GattOpResult.Failure(-1, "TX indication/notification rejected")
                        }
                    }
                }

                if (result !is GattOpResult.Success) {
                    val isFatalLinkError = result is GattOpResult.Timeout ||
                        (result is GattOpResult.Failure && result.status in FATAL_GATT_STATUSES)
                    if (isFatalLinkError) {
                        failLink(link, "BLE link out-of-sync (${describe(result)}); reconnecting")
                    }
                    return@withLock SendResult.Rejected(
                        "Write to $peerId failed: ${describe(result)}"
                    )
                }

                if (link.role == BleLinkRole.CENTRAL && index < fragments.lastIndex) {
                    delay(10L)
                }
            }

            SendResult.Accepted
        }
    }

    // ---------------------------------------------------------------------
    // Cleanup
    // ---------------------------------------------------------------------

    private fun handleLinkDown(link: Link, reason: String) {
        val wasReady = link.session.isReady
        link.session.onDisconnected(reason)
        val peerId = link.session.remotePeerId
        val wasTracked = detachLink(link)
        closeLinkResources(link)
        if (wasTracked && started) {
            if (wasReady && link.role == BleLinkRole.CENTRAL) {
                scheduleReconnect(link.address)
            } else {
                noteFailure(link.address)
            }
        }
        if (wasTracked && peerId != null) {
            _linkEvents.tryEmit(LinkEvent.Disconnected(peerId, reason))
        }
    }

    private fun failLink(
        link: Link,
        reason: String,
        trackFailure: Boolean = true,
        allowReconnect: Boolean = true
    ) {
        val wasReady = link.session.isReady
        link.session.fail(reason)
        val peerId = link.session.remotePeerId
        val wasTracked = detachLink(link)
        closeLinkResources(link)
        if (wasTracked && trackFailure && started) {
            if (allowReconnect && wasReady && link.role == BleLinkRole.CENTRAL) {
                scheduleReconnect(link.address)
            } else {
                noteFailure(link.address)
            }
        }
        if (wasTracked) {
            _linkEvents.tryEmit(LinkEvent.Failed(peerId, reason))
        }
    }

    /**
     * Records a failed attempt for [address] and returns the next allowed
     * attempt time on the elapsed-realtime clock.
     */
    private fun noteFailure(address: String): Long {
        return synchronized(lock) {
            val attempt = (reconnectAttempts[address] ?: 0) + 1
            reconnectAttempts[address] = attempt
            val nextAt = elapsedTimeProvider() + reconnectBackoff.delayForAttempt(attempt)
            nextReconnectAtMs[address] = nextAt
            trimBackoffState()
            nextAt
        }
    }

    /**
     * Schedules one delayed central reconnect attempt for a link that was
     * previously READY. Scan-driven attempts remain gated by the same backoff.
     */
    private fun scheduleReconnect(address: String) {
        if (!synchronized(lock) { started }) return
        val nextAt = noteFailure(address)
        val device = synchronized(lock) { recentDevices[address] } ?: return
        val delayMs = (nextAt - elapsedTimeProvider()).coerceAtLeast(1L)

        val job = scope.launch {
            delay(delayMs)
            if (!synchronized(lock) { started }) return@launch
            val currentJob = coroutineContext[Job]
            synchronized(lock) {
                if (reconnectJobs[address] === currentJob) {
                    reconnectJobs.remove(address)
                }
            }
            if (canAttemptConnection(address)) {
                startCentralConnection(address, device)
            }
        }

        synchronized(lock) {
            reconnectJobs.remove(address)?.cancel()
            reconnectJobs[address] = job
        }
        job.invokeOnCompletion {
            synchronized(lock) {
                if (reconnectJobs[address] === job) {
                    reconnectJobs.remove(address)
                }
            }
        }
    }

    private fun onLinkReady(address: String) {
        val job = synchronized(lock) {
            reconnectAttempts.remove(address)
            nextReconnectAtMs.remove(address)
            reconnectJobs.remove(address)
        }
        job?.cancel()
    }

    /**
     * Bounds backoff bookkeeping so rotating BLE addresses cannot grow memory
     * without bound. Caller must hold [lock].
     */
    private fun trimBackoffState() {
        while (reconnectAttempts.size > MAX_TRACKED_RECONNECTS) {
            val oldest = reconnectAttempts.keys.firstOrNull() ?: break
            reconnectAttempts.remove(oldest)
            nextReconnectAtMs.remove(oldest)
            recentDevices.remove(oldest)
            reconnectJobs.remove(oldest)?.cancel()
        }
        while (nextReconnectAtMs.size > MAX_TRACKED_RECONNECTS) {
            val oldest = nextReconnectAtMs.keys.firstOrNull() ?: break
            nextReconnectAtMs.remove(oldest)
        }
        while (recentDevices.size > MAX_TRACKED_RECONNECTS) {
            val oldest = recentDevices.keys.firstOrNull() ?: break
            recentDevices.remove(oldest)
        }
    }

    private fun detachLink(link: Link): Boolean {
        synchronized(lock) {
            val map = if (link.role == BleLinkRole.CENTRAL) {
                centralLinksByAddress
            } else {
                peripheralLinksByAddress
            }
            val wasTracked = map[link.address] === link
            if (wasTracked) {
                map.remove(link.address)
            }
            val peerId = link.session.remotePeerId
            if (peerId != null && linksByPeer[peerId] === link) {
                linksByPeer.remove(peerId)
                // If the other role still has a READY link for this same peer, promote it.
                val fallback = (centralLinksByAddress.values + peripheralLinksByAddress.values)
                    .firstOrNull { isLinkTransmittable(it) && it.session.remotePeerId == peerId }
                if (fallback != null) {
                    linksByPeer[peerId] = fallback
                }
            }
            return wasTracked
        }
    }

    private fun closeLinkResources(link: Link) {
        if (link.role == BleLinkRole.CENTRAL) {
            link.client?.close()
        } else {
            // Only cancel server connection if no Central link shares this MAC address
            val sharesAddressWithCentral = synchronized(lock) {
                centralLinksByAddress.containsKey(link.address)
            }
            if (!sharesAddressWithCentral) {
                server.disconnect(link.address)
            }
        }
    }

    private fun isCurrentLink(link: Link): Boolean {
        return synchronized(lock) {
            val map = if (link.role == BleLinkRole.CENTRAL) {
                centralLinksByAddress
            } else {
                peripheralLinksByAddress
            }
            map[link.address] === link
        }
    }

    private fun describe(result: GattOpResult): String {
        return when (result) {
            is GattOpResult.Success -> "success"
            is GattOpResult.Failure -> "failure(status=${result.status}, ${result.reason})"
            is GattOpResult.Timeout -> "timeout(${result.opType})"
            is GattOpResult.Cancelled -> "cancelled(${result.reason})"
        }
    }

    companion object {
        private const val MAX_TRACKED_RECONNECTS = 128

        /**
         * Cap per-write GATT fragments at 200 bytes so every write fits inside
         * a single BLE 4.2 DLE packet across all OEMs (Samsung/Xiaomi/Vivo/Pixel)
         * and never triggers Prepared/Long Writes or GATT_INVALID_HANDLE errors.
         */
        private const val MAX_SAFE_GATT_FRAGMENT_BYTES = 180
        private val FATAL_GATT_STATUSES = setOf(1, 8, 19, 22, 133, 257)

        /**
         * Convenience factory for the common case where the app supplies a
         * local identity rather than constructing a BleHandshake directly.
         */
        fun create(
            context: Context,
            identity: com.jss.bitchat.core.identity.LocalPeerIdentity,
            scope: CoroutineScope? = null
        ): BleConnectionManager {
            return BleConnectionManager(
                context = context,
                localHandshake = BleHandshake(peerId = identity.peerId),
                externalScope = scope
            )
        }
    }
}
