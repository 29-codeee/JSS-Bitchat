package com.jss.bitchat.core.bluetooth

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.content.Context
import android.os.Build
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Android GATT peripheral/server for the JSS BitChat service.
 *
 * The server owns all BluetoothDevice objects. Higher layers receive only the
 * remote address and decoded characteristic data.
 */
class BleGattServer(
    private val context: Context,
    private val listener: Listener
) {
    interface Listener {
        fun onPeerConnected(address: String)
        fun onPeerDisconnected(address: String)
        fun onMtuChanged(address: String, mtu: Int)

        /** A complete or partial frame written to RX. */
        fun onRxFrame(address: String, value: ByteArray)

        /** A write to CONTROL, normally the remote handshake. */
        fun onControlFrame(address: String, value: ByteArray)

        /** Returns the local handshake when a peer reads CONTROL. */
        fun onControlRead(address: String): ByteArray?

        /** Returns true if the peripheral link for [address] is READY to receive RX frames. */
        fun isPeerReady(address: String): Boolean = true

        fun onNotificationSent(address: String, status: Int)
    }

    private class ClientState(val device: BluetoothDevice) {
        @Volatile
        var mtu: Int = BleLinkSession.DEFAULT_ATT_MTU

        @Volatile
        var txSubscribed: Boolean = false

        @Volatile
        var txIndicate: Boolean = false

        @Volatile
        var controlSubscribed: Boolean = false

        @Volatile
        var pendingNotification: CompletableDeferred<Int>? = null
    }

    private val clients = ConcurrentHashMap<String, ClientState>()
    private var gattServer: BluetoothGattServer? = null

    val isOpen: Boolean
        get() = gattServer != null

    @SuppressLint("MissingPermission")
    fun open(): Boolean {
        if (gattServer != null) return true

        val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val adapter = manager?.adapter ?: return false
        val enabled = try {
            adapter.isEnabled
        } catch (_: SecurityException) {
            return false
        }
        if (!enabled) return false

        val server = try {
            manager.openGattServer(context, callback)
        } catch (_: SecurityException) {
            null
        } ?: return false

        val service = buildService()
        if (!server.addService(service)) {
            server.close()
            return false
        }

        gattServer = server
        return true
    }

    @SuppressLint("MissingPermission")
    fun close() {
        clients.values.forEach { it.pendingNotification?.complete(BluetoothGatt.GATT_FAILURE) }
        clients.clear()
        val server = gattServer
        gattServer = null
        try {
            server?.clearServices()
        } catch (_: SecurityException) {
            // Permission revoked while shutting down
        }
        try {
            server?.close()
        } catch (_: SecurityException) {
            // Permission revoked while shutting down
        }
    }

    @SuppressLint("MissingPermission")
    fun disconnect(address: String) {
        val client = clients[address] ?: return
        try {
            gattServer?.cancelConnection(client.device)
        } catch (_: SecurityException) {
            // Permission revoked
        }
    }

    fun mtuFor(address: String): Int = clients[address]?.mtu ?: BleLinkSession.DEFAULT_ATT_MTU

    fun isTxSubscribed(address: String): Boolean = clients[address]?.txSubscribed == true

    /**
     * Sends one already-fragmented frame on TX and suspends until Android's
     * [BluetoothGattServerCallback.onNotificationSent] confirms the stack is
     * ready for the next fragment. Uses ATT Indications (`confirm = true`) when
     * the remote Central subscribed with ENABLE_INDICATION_VALUE so every
     * fragment is link-layer acknowledged.
     */
    @SuppressLint("MissingPermission")
    suspend fun sendTxSuspend(
        address: String,
        value: ByteArray,
        timeoutMs: Long = 3_000L
    ): Boolean {
        val server = gattServer ?: return false
        val client = clients[address] ?: return false
        if (value.isEmpty()) return false

        // Wait briefly in case CCCD subscription write is still finishing right after handshake
        if (!client.txSubscribed) {
            for (waitStep in 0 until 12) {
                delay(50L)
                if (client.txSubscribed) break
            }
            if (!client.txSubscribed) return false
        }

        val characteristic = server.getService(BleUuids.SERVICE_UUID)
            ?.getCharacteristic(BleUuids.TX_CHARACTERISTIC_UUID)
            ?: return false

        val confirm = client.txIndicate

        for (attempt in 0 until 3) {
            val deferred = CompletableDeferred<Int>()
            client.pendingNotification = deferred

            val initiated = try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    server.notifyCharacteristicChanged(
                        client.device,
                        characteristic,
                        confirm,
                        value
                    ) == BluetoothStatusCodes.SUCCESS
                } else {
                    @Suppress("DEPRECATION")
                    characteristic.value = value
                    @Suppress("DEPRECATION")
                    server.notifyCharacteristicChanged(client.device, characteristic, confirm)
                }
            } catch (_: SecurityException) {
                false
            }

            if (!initiated) {
                if (client.pendingNotification === deferred) {
                    client.pendingNotification = null
                }
                if (attempt < 2) {
                    delay(60L * (attempt + 1))
                    continue
                }
                return false
            }

            val status = withTimeoutOrNull(timeoutMs) { deferred.await() }
            if (client.pendingNotification === deferred) {
                client.pendingNotification = null
            }
            if (status == BluetoothGatt.GATT_SUCCESS) {
                if (!confirm) {
                    // Pace unconfirmed notifications slightly so receiver buffers don't drop fragments
                    delay(20L)
                }
                return true
            }
            if (attempt < 2) {
                delay(60L * (attempt + 1))
            }
        }
        return false
    }

    /**
     * Sends one already-fragmented frame on TX. Returns false when the peer is
     * not subscribed, the value exceeds the negotiated MTU, or the stack
     * rejects the notification.
     */
    @SuppressLint("MissingPermission")
    fun sendTx(address: String, value: ByteArray): Boolean {
        return sendNotification(address, BleUuids.TX_CHARACTERISTIC_UUID, value, requireSubscription = false)
    }

    /** Sends one already-fragmented CONTROL value, normally a handshake. */
    @SuppressLint("MissingPermission")
    fun sendControl(address: String, value: ByteArray): Boolean {
        return sendNotification(address, BleUuids.CONTROL_CHARACTERISTIC_UUID, value, requireSubscription = false)
    }

    @SuppressLint("MissingPermission")
    private fun sendNotification(
        address: String,
        characteristicUuid: UUID,
        value: ByteArray,
        requireSubscription: Boolean
    ): Boolean {
        val server = gattServer ?: return false
        val client = clients[address] ?: return false
        if (requireSubscription) {
            val subscribed = when (characteristicUuid) {
                BleUuids.TX_CHARACTERISTIC_UUID -> client.txSubscribed
                BleUuids.CONTROL_CHARACTERISTIC_UUID -> client.controlSubscribed
                else -> false
            }
            if (!subscribed) return false
        }
        if (value.isEmpty() || value.size > client.mtu - BleLinkSession.ATT_OVERHEAD_BYTES) {
            return false
        }

        val characteristic = server.getService(BleUuids.SERVICE_UUID)
            ?.getCharacteristic(characteristicUuid)
            ?: return false

        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                server.notifyCharacteristicChanged(
                    client.device,
                    characteristic,
                    false,
                    value
                ) == BluetoothStatusCodes.SUCCESS
            } else {
                @Suppress("DEPRECATION")
                characteristic.value = value
                @Suppress("DEPRECATION")
                server.notifyCharacteristicChanged(client.device, characteristic, false)
            }
        } catch (_: SecurityException) {
            false
        }
    }

    private fun buildService(): BluetoothGattService {
        val service = BluetoothGattService(
            BleUuids.SERVICE_UUID,
            BluetoothGattService.SERVICE_TYPE_PRIMARY
        )

        val rx = BluetoothGattCharacteristic(
            BleUuids.RX_CHARACTERISTIC_UUID,
            BluetoothGattCharacteristic.PROPERTY_WRITE or
                BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE,
            BluetoothGattCharacteristic.PERMISSION_WRITE
        )

        val tx = BluetoothGattCharacteristic(
            BleUuids.TX_CHARACTERISTIC_UUID,
            BluetoothGattCharacteristic.PROPERTY_NOTIFY or
                BluetoothGattCharacteristic.PROPERTY_INDICATE,
            BluetoothGattCharacteristic.PERMISSION_READ
        )
        tx.addDescriptor(cccd())

        val control = BluetoothGattCharacteristic(
            BleUuids.CONTROL_CHARACTERISTIC_UUID,
            BluetoothGattCharacteristic.PROPERTY_READ or
                BluetoothGattCharacteristic.PROPERTY_WRITE or
                BluetoothGattCharacteristic.PROPERTY_NOTIFY,
            BluetoothGattCharacteristic.PERMISSION_READ or
                BluetoothGattCharacteristic.PERMISSION_WRITE
        )
        control.addDescriptor(cccd())

        service.addCharacteristic(rx)
        service.addCharacteristic(tx)
        service.addCharacteristic(control)
        return service
    }

    private fun cccd(): BluetoothGattDescriptor {
        return BluetoothGattDescriptor(
            BleUuids.CCCD_DESCRIPTOR_UUID,
            BluetoothGattDescriptor.PERMISSION_READ or
                BluetoothGattDescriptor.PERMISSION_WRITE
        )
    }

    private val callback = object : BluetoothGattServerCallback() {
        override fun onConnectionStateChange(
            device: BluetoothDevice,
            status: Int,
            newState: Int
        ) {
            val address = device.address ?: return
            when (newState) {
                BluetoothProfile.STATE_CONNECTED -> {
                    clients.computeIfAbsent(address) { ClientState(device) }
                    listener.onPeerConnected(address)
                }

                BluetoothProfile.STATE_DISCONNECTED -> {
                    clients.remove(address)?.pendingNotification?.complete(BluetoothGatt.GATT_FAILURE)
                    listener.onPeerDisconnected(address)
                }
            }
        }

        override fun onMtuChanged(device: BluetoothDevice, mtu: Int) {
            val address = device.address ?: return
            val client = clients.computeIfAbsent(address) { ClientState(device) }
            client.mtu = mtu
            listener.onMtuChanged(address, mtu)
        }

        override fun onCharacteristicReadRequest(
            device: BluetoothDevice,
            requestId: Int,
            offset: Int,
            characteristic: BluetoothGattCharacteristic
        ) {
            val address = device.address ?: return
            clients.computeIfAbsent(address) { ClientState(device) }
            if (characteristic.uuid != BleUuids.CONTROL_CHARACTERISTIC_UUID) {
                sendResponse(device, requestId, BluetoothGatt.GATT_READ_NOT_PERMITTED, offset, null)
                return
            }

            val value = listener.onControlRead(address)
            if (value == null || value.isEmpty()) {
                sendResponse(device, requestId, BluetoothGatt.GATT_FAILURE, offset, null)
                return
            }
            if (offset < 0 || offset > value.size) {
                sendResponse(device, requestId, BluetoothGatt.GATT_INVALID_OFFSET, offset, null)
                return
            }
            val slice = if (offset == 0) value else value.copyOfRange(offset, value.size)
            sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, slice)
        }

        override fun onCharacteristicWriteRequest(
            device: BluetoothDevice,
            requestId: Int,
            characteristic: BluetoothGattCharacteristic,
            preparedWrite: Boolean,
            responseNeeded: Boolean,
            offset: Int,
            value: ByteArray?
        ) {
            val status = when {
                preparedWrite -> BluetoothGatt.GATT_REQUEST_NOT_SUPPORTED
                offset != 0 -> BluetoothGatt.GATT_INVALID_OFFSET
                value == null || value.isEmpty() -> BluetoothGatt.GATT_INVALID_ATTRIBUTE_LENGTH
                characteristic.uuid != BleUuids.RX_CHARACTERISTIC_UUID &&
                    characteristic.uuid != BleUuids.CONTROL_CHARACTERISTIC_UUID ->
                    BluetoothGatt.GATT_WRITE_NOT_PERMITTED

                else -> {
                    val address = device.address
                    if (address != null) {
                        // Ensure client entry exists even if write precedes onConnectionStateChange.
                        val client = clients.computeIfAbsent(address) { ClientState(device) }
                        val impliedMtu = value.size + BleLinkSession.ATT_OVERHEAD_BYTES
                        if (impliedMtu > client.mtu) {
                            client.mtu = impliedMtu
                            listener.onMtuChanged(address, impliedMtu)
                        }
                        when (characteristic.uuid) {
                            BleUuids.RX_CHARACTERISTIC_UUID -> {
                                if (!listener.isPeerReady(address)) {
                                    // Peripheral restarted and hasn't handshaked with this Central yet:
                                    // return GATT_FAILURE so Central detects the desync and re-handshakes.
                                    if (responseNeeded) {
                                        sendResponse(device, requestId, BluetoothGatt.GATT_FAILURE, offset, null)
                                    }
                                    return
                                }
                                listener.onRxFrame(address, value)
                            }
                            BleUuids.CONTROL_CHARACTERISTIC_UUID -> listener.onControlFrame(address, value)
                        }
                    }
                    BluetoothGatt.GATT_SUCCESS
                }
            }

            if (responseNeeded) {
                sendResponse(device, requestId, status, offset, null)
            }
        }

        override fun onDescriptorReadRequest(
            device: BluetoothDevice,
            requestId: Int,
            offset: Int,
            descriptor: BluetoothGattDescriptor
        ) {
            if (offset != 0 || descriptor.uuid != BleUuids.CCCD_DESCRIPTOR_UUID) {
                sendResponse(
                    device,
                    requestId,
                    BluetoothGatt.GATT_READ_NOT_PERMITTED,
                    offset,
                    null
                )
                return
            }
            val address = device.address
            val client = address?.let { clients[it] }
            val enabled = when (descriptor.characteristic.uuid) {
                BleUuids.TX_CHARACTERISTIC_UUID -> client?.txSubscribed == true
                BleUuids.CONTROL_CHARACTERISTIC_UUID -> client?.controlSubscribed == true
                else -> false
            }
            val value = if (enabled) {
                BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            } else {
                BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE
            }
            sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, value)
        }

        override fun onDescriptorWriteRequest(
            device: BluetoothDevice,
            requestId: Int,
            descriptor: BluetoothGattDescriptor,
            preparedWrite: Boolean,
            responseNeeded: Boolean,
            offset: Int,
            value: ByteArray?
        ) {
            var status = BluetoothGatt.GATT_SUCCESS
            if (preparedWrite) {
                status = BluetoothGatt.GATT_REQUEST_NOT_SUPPORTED
            } else if (offset != 0 || descriptor.uuid != BleUuids.CCCD_DESCRIPTOR_UUID) {
                status = BluetoothGatt.GATT_INVALID_OFFSET
            } else {
                val address = device.address
                val client = address?.let { clients.computeIfAbsent(it) { ClientState(device) } }
                val enabled = value != null && (
                    value.contentEquals(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) ||
                        value.contentEquals(BluetoothGattDescriptor.ENABLE_INDICATION_VALUE)
                    )
                val disabled = value != null &&
                    value.contentEquals(BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE)

                if (client != null && (enabled || disabled)) {
                    when (descriptor.characteristic.uuid) {
                        BleUuids.TX_CHARACTERISTIC_UUID -> {
                            client.txSubscribed = enabled
                            client.txIndicate = enabled &&
                                value.contentEquals(BluetoothGattDescriptor.ENABLE_INDICATION_VALUE)
                        }
                        BleUuids.CONTROL_CHARACTERISTIC_UUID -> client.controlSubscribed = enabled
                        else -> status = BluetoothGatt.GATT_REQUEST_NOT_SUPPORTED
                    }
                } else {
                    status = BluetoothGatt.GATT_INVALID_ATTRIBUTE_LENGTH
                }
            }

            if (responseNeeded) {
                sendResponse(device, requestId, status, offset, null)
            }
        }

        override fun onExecuteWrite(
            device: BluetoothDevice,
            requestId: Int,
            execute: Boolean
        ) {
            sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, 0, null)
        }

        override fun onNotificationSent(device: BluetoothDevice, status: Int) {
            val address = device.address ?: return
            clients[address]?.pendingNotification?.complete(status)
            listener.onNotificationSent(address, status)
        }
    }

    @SuppressLint("MissingPermission")
    private fun sendResponse(
        device: BluetoothDevice,
        requestId: Int,
        status: Int,
        offset: Int,
        value: ByteArray?
    ) {
        try {
            gattServer?.sendResponse(device, requestId, status, offset, value)
        } catch (_: SecurityException) {
            // Permission revoked while responding
        }
    }
}
