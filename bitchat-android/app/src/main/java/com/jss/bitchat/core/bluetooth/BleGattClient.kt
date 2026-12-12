package com.jss.bitchat.core.bluetooth

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.content.Context
import android.os.Build
import androidx.annotation.RequiresApi

/**
 * Android GATT central/client for one peer connection.
 *
 * Every asynchronous GATT operation is serialized through [GattOperationQueue].
 * The client never exposes BluetoothGatt or BluetoothDevice to mesh/domain code.
 */
class BleGattClient(
    private val context: Context,
    private val listener: Listener
) {
    interface Listener {
        fun onConnected()
        fun onDisconnected(status: Int)
        fun onMtuChanged(mtu: Int)
        fun onRxFrame(value: ByteArray)
        fun onControlFrame(value: ByteArray)
    }

    private val queue = GattOperationQueue()
    private var gatt: BluetoothGatt? = null

    private var rxCharacteristic: BluetoothGattCharacteristic? = null
    private var txCharacteristic: BluetoothGattCharacteristic? = null
    private var controlCharacteristic: BluetoothGattCharacteristic? = null

    @Volatile
    var mtu: Int = BleLinkSession.DEFAULT_ATT_MTU
        private set

    @Volatile
    var isConnected: Boolean = false
        private set

    @SuppressLint("MissingPermission")
    fun connect(device: BluetoothDevice): Boolean {
        if (gatt != null) return false
        val connection = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
            } else {
                device.connectGatt(context, false, callback)
            }
        } catch (_: SecurityException) {
            null
        }
        gatt = connection
        return connection != null
    }

    @SuppressLint("MissingPermission")
    fun close() {
        queue.cancelAll("GATT client closed")
        val current = gatt
        gatt = null
        isConnected = false
        try {
            current?.disconnect()
            current?.close()
        } catch (_: SecurityException) {
            // Permission revoked while closing
        }
    }

    fun verifyService(): Boolean {
        val current = gatt ?: return false
        val service = current.getService(BleUuids.SERVICE_UUID) ?: return false
        rxCharacteristic = service.getCharacteristic(BleUuids.RX_CHARACTERISTIC_UUID)
        txCharacteristic = service.getCharacteristic(BleUuids.TX_CHARACTERISTIC_UUID)
        controlCharacteristic = service.getCharacteristic(BleUuids.CONTROL_CHARACTERISTIC_UUID)
        return rxCharacteristic != null &&
            txCharacteristic != null &&
            controlCharacteristic != null
    }

    /**
     * Clears Android's internal GATT service/handle cache for this device so
     * reconnecting after the remote phone restarts its GATT server never hits
     * stale attribute handles (GATT_INVALID_HANDLE / status=1).
     */
    fun refreshDeviceCache(): Boolean {
        val current = gatt ?: return false
        return try {
            val refresh = current.javaClass.getMethod("refresh")
            (refresh.invoke(current) as? Boolean) == true
        } catch (_: Exception) {
            false
        }
    }

    @SuppressLint("MissingPermission")
    suspend fun discoverServices(): GattOpResult {
        return queue.enqueue(GattOpType.DISCOVER_SERVICES) {
            gatt?.discoverServices() == true
        }
    }

    @SuppressLint("MissingPermission")
    suspend fun requestMtu(targetMtu: Int): GattOpResult {
        return queue.enqueue(GattOpType.REQUEST_MTU) {
            gatt?.requestMtu(targetMtu) == true
        }
    }

    @SuppressLint("MissingPermission")
    fun requestHighPriority(): Boolean {
        return try {
            gatt?.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH) == true
        } catch (_: SecurityException) {
            false
        }
    }

    @SuppressLint("MissingPermission")
    fun requestBalancedPriority(): Boolean {
        return try {
            gatt?.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_BALANCED) == true
        } catch (_: SecurityException) {
            false
        }
    }

    /**
     * Enables TX and CONTROL notifications locally and writes both CCCDs.
     * TX carries server-to-client data; CONTROL can carry handshake/control.
     */
    suspend fun enableNotifications(): GattOpResult {
        val current = gatt ?: return GattOpResult.Failure(-1, "GATT not connected")
        val tx = txCharacteristic ?: return GattOpResult.Failure(-1, "TX characteristic missing")
        val control = controlCharacteristic
            ?: return GattOpResult.Failure(-1, "CONTROL characteristic missing")

        val localOk = try {
            current.setCharacteristicNotification(tx, true) &&
                current.setCharacteristicNotification(control, true)
        } catch (_: SecurityException) {
            false
        }
        if (!localOk) {
            return GattOpResult.Failure(-1, "Failed to enable local notifications")
        }

        val txCccdValue = if ((tx.properties and BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0) {
            BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
        } else {
            BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        }
        val txResult = writeCccd(tx, txCccdValue)
        if (txResult !is GattOpResult.Success) return txResult

        val controlResult = writeCccd(control, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
        if (controlResult !is GattOpResult.Success) return controlResult

        return GattOpResult.Success()
    }

    suspend fun writeControl(value: ByteArray): GattOpResult {
        val characteristic = controlCharacteristic
            ?: return GattOpResult.Failure(-1, "CONTROL characteristic missing")
        return writeCharacteristic(characteristic, value)
    }

    @SuppressLint("MissingPermission")
    suspend fun readControl(): GattOpResult {
        val characteristic = controlCharacteristic
            ?: return GattOpResult.Failure(-1, "CONTROL characteristic missing")
        return queue.enqueue(
            GattOpType.READ_CHARACTERISTIC,
            correlationKey = characteristic.uuid
        ) {
            gatt?.readCharacteristic(characteristic) == true
        }
    }

    suspend fun writeRx(value: ByteArray): GattOpResult {
        val characteristic = rxCharacteristic
            ?: return GattOpResult.Failure(-1, "RX characteristic missing")
        return writeCharacteristic(characteristic, value)
    }

    @SuppressLint("MissingPermission")
    private suspend fun writeCccd(
        characteristic: BluetoothGattCharacteristic,
        value: ByteArray
    ): GattOpResult {
        val current = gatt ?: return GattOpResult.Failure(-1, "GATT not connected")
        val descriptor = characteristic.getDescriptor(BleUuids.CCCD_DESCRIPTOR_UUID)
            ?: return GattOpResult.Failure(-1, "CCCD missing for ${characteristic.uuid}")

        return queue.enqueue(
            GattOpType.WRITE_DESCRIPTOR,
            correlationKey = characteristic.uuid
        ) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                current.writeDescriptor(descriptor, value) == BluetoothStatusCodes.SUCCESS
            } else {
                @Suppress("DEPRECATION")
                descriptor.value = value
                @Suppress("DEPRECATION")
                current.writeDescriptor(descriptor)
            }
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun writeCharacteristic(
        characteristic: BluetoothGattCharacteristic,
        value: ByteArray
    ): GattOpResult {
        val current = gatt ?: return GattOpResult.Failure(-1, "GATT not connected")
        return queue.enqueue(
            GattOpType.WRITE_CHARACTERISTIC,
            correlationKey = characteristic.uuid
        ) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                current.writeCharacteristic(
                    characteristic,
                    value,
                    BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                ) == BluetoothStatusCodes.SUCCESS
            } else {
                @Suppress("DEPRECATION")
                characteristic.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                @Suppress("DEPRECATION")
                characteristic.value = value
                @Suppress("DEPRECATION")
                current.writeCharacteristic(characteristic)
            }
        }
    }

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(
            gatt: BluetoothGatt,
            status: Int,
            newState: Int
        ) {
            when (newState) {
                BluetoothProfile.STATE_CONNECTED -> {
                    isConnected = true
                    listener.onConnected()
                }

                BluetoothProfile.STATE_DISCONNECTED -> {
                    isConnected = false
                    queue.cancelAll("GATT disconnected (status=$status)")
                    listener.onDisconnected(status)
                }
            }
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            val result = if (status == BluetoothGatt.GATT_SUCCESS) {
                GattOpResult.Success(status)
            } else {
                GattOpResult.Failure(status, "Service discovery failed (status=$status)")
            }
            queue.completeActive(GattOpType.DISCOVER_SERVICES, result = result)
        }

        override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) {
                this@BleGattClient.mtu = mtu
                listener.onMtuChanged(mtu)
                queue.completeActive(
                    GattOpType.REQUEST_MTU,
                    result = GattOpResult.Success(status, mtu = mtu)
                )
            } else {
                queue.completeActive(
                    GattOpType.REQUEST_MTU,
                    result = GattOpResult.Failure(status, "MTU request failed (status=$status)")
                )
            }
        }

        override fun onCharacteristicWrite(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int
        ) {
            val result = if (status == BluetoothGatt.GATT_SUCCESS) {
                GattOpResult.Success(status)
            } else {
                GattOpResult.Failure(
                    status,
                    "Write to ${characteristic.uuid} failed (status=$status)"
                )
            }
            queue.completeActive(
                GattOpType.WRITE_CHARACTERISTIC,
                correlationKey = characteristic.uuid,
                result = result
            )
        }

        override fun onDescriptorWrite(
            gatt: BluetoothGatt,
            descriptor: BluetoothGattDescriptor,
            status: Int
        ) {
            val result = if (status == BluetoothGatt.GATT_SUCCESS) {
                GattOpResult.Success(status)
            } else {
                GattOpResult.Failure(
                    status,
                    "Descriptor write failed for ${descriptor.characteristic.uuid} (status=$status)"
                )
            }
            queue.completeActive(
                GattOpType.WRITE_DESCRIPTOR,
                correlationKey = descriptor.characteristic.uuid,
                result = result
            )
        }

        @Suppress("DEPRECATION")
        override fun onCharacteristicRead(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int
        ) {
            completeRead(characteristic.uuid, status, characteristic.value)
        }

        @RequiresApi(Build.VERSION_CODES.TIRAMISU)
        override fun onCharacteristicRead(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
            status: Int
        ) {
            completeRead(characteristic.uuid, status, value)
        }

        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic
        ) {
            dispatchNotification(characteristic.uuid, characteristic.value)
        }

        @RequiresApi(Build.VERSION_CODES.TIRAMISU)
        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray
        ) {
            dispatchNotification(characteristic.uuid, value)
        }
    }

    private fun completeRead(uuid: java.util.UUID, status: Int, value: ByteArray?) {
        val result = if (status == BluetoothGatt.GATT_SUCCESS && value != null) {
            GattOpResult.Success(status, value = value)
        } else {
            GattOpResult.Failure(status, "Read from $uuid failed (status=$status)")
        }
        queue.completeActive(
            GattOpType.READ_CHARACTERISTIC,
            correlationKey = uuid,
            result = result
        )
    }

    private fun dispatchNotification(uuid: java.util.UUID, value: ByteArray?) {
        if (value == null || value.isEmpty()) return
        when (uuid) {
            BleUuids.TX_CHARACTERISTIC_UUID -> listener.onRxFrame(value)
            BleUuids.CONTROL_CHARACTERISTIC_UUID -> listener.onControlFrame(value)
        }
    }
}
