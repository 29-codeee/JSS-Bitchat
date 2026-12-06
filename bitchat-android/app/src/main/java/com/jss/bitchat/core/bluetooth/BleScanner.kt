package com.jss.bitchat.core.bluetooth

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.ParcelUuid
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.LinkedHashMap

/**
 * State of the BLE discovery scanner.
 */
sealed interface BleScanState {
    data object Idle : BleScanState
    data object Scanning : BleScanState
    data class Failed(val errorCode: Int, val reason: String) : BleScanState
}

/**
 * Nearby BLE device advertising the BitChat service UUID.
 *
 * Note: [address] is the current BLE radio MAC address (which may rotate on Android)
 * and must not be used as a permanent peer identity.
 */
data class DiscoveredBlePeer(
    val address: String,
    val rssi: Int,
    val serviceData: ByteArray?,
    val discoveredAtMs: Long,
    val bluetoothDevice: BluetoothDevice? = null
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (javaClass != other?.javaClass) return false
        other as DiscoveredBlePeer
        if (address != other.address) return false
        if (rssi != other.rssi) return false
        if (serviceData != null) {
            if (other.serviceData == null) return false
            if (!serviceData.contentEquals(other.serviceData)) return false
        } else if (other.serviceData != null) return false
        if (discoveredAtMs != other.discoveredAtMs) return false
        if (bluetoothDevice != other.bluetoothDevice) return false
        return true
    }

    override fun hashCode(): Int {
        var result = address.hashCode()
        result = 31 * result + rssi
        result = 31 * result + (serviceData?.contentHashCode() ?: 0)
        result = 31 * result + discoveredAtMs.hashCode()
        result = 31 * result + (bluetoothDevice?.hashCode() ?: 0)
        return result
    }
}

/**
 * Bounded LRU debouncer that throttles repeated scan callbacks from the same BLE address.
 */
class ScanResultDebouncer(
    private val throttleMs: Long = 2_000L,
    private val maxTrackedAddresses: Int = 128,
    private val timeProvider: () -> Long = { System.currentTimeMillis() }
) {
    private val lock = Any()
    private val lastSeenByAddress = object : LinkedHashMap<String, Long>(
        maxTrackedAddresses,
        0.75f,
        true
    ) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>?): Boolean {
            return size > maxTrackedAddresses
        }
    }

    /** Returns true if [address] should be emitted now, or false if throttled. */
    fun shouldEmit(address: String): Boolean {
        if (address.isBlank()) return false
        synchronized(lock) {
            val now = timeProvider()
            val previous = lastSeenByAddress[address]
            if (previous != null && now - previous < throttleMs) {
                return false
            }
            lastSeenByAddress[address] = now
            return true
        }
    }

    fun clear() {
        synchronized(lock) {
            lastSeenByAddress.clear()
        }
    }

    fun trackedCount(): Int = synchronized(lock) { lastSeenByAddress.size }
}

/**
 * Scans for nearby JSS BitChat BLE peers filtered by [BleUuids.SERVICE_UUID].
 */
class BleScanner(
    private val context: Context,
    throttleMs: Long = 2_000L,
    private val timeProvider: () -> Long = { System.currentTimeMillis() }
) {
    private val _state = MutableStateFlow<BleScanState>(BleScanState.Idle)
    val state: StateFlow<BleScanState> = _state.asStateFlow()

    private val _discoveredPeers = MutableSharedFlow<DiscoveredBlePeer>(extraBufferCapacity = 64)
    val discoveredPeers: SharedFlow<DiscoveredBlePeer> = _discoveredPeers.asSharedFlow()

    private val debouncer = ScanResultDebouncer(
        throttleMs = throttleMs,
        timeProvider = timeProvider
    )

    private var activeScanner: BluetoothLeScanner? = null
    private var activeCallback: ScanCallback? = null

    @SuppressLint("MissingPermission")
    fun startScanning(
        scanMode: Int = ScanSettings.SCAN_MODE_BALANCED,
        sdkInt: Int = Build.VERSION.SDK_INT
    ): Boolean {
        if (_state.value is BleScanState.Scanning) return true

        val required = BlePermissions.scanPermissions(sdkInt)
        val missing = required.filter { perm ->
            ContextCompat.checkSelfPermission(context, perm) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) {
            _state.value = BleScanState.Failed(
                errorCode = ERROR_MISSING_PERMISSION,
                reason = "Missing scan permission(s): ${missing.joinToString()}"
            )
            return false
        }

        val bluetoothManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val adapter = bluetoothManager?.adapter
        if (adapter == null || !adapter.isEnabled) {
            _state.value = BleScanState.Failed(
                errorCode = ERROR_BLUETOOTH_DISABLED,
                reason = "Bluetooth adapter is unavailable or disabled"
            )
            return false
        }

        val scanner = adapter.bluetoothLeScanner
        if (scanner == null) {
            _state.value = BleScanState.Failed(
                errorCode = ERROR_SCANNER_UNAVAILABLE,
                reason = "BLE scanner is unavailable on this device"
            )
            return false
        }

        val serviceUuid = ParcelUuid(BleUuids.SERVICE_UUID)
        val filter = ScanFilter.Builder()
            .setServiceUuid(serviceUuid)
            .build()

        val settings = ScanSettings.Builder()
            .setScanMode(scanMode)
            .setCallbackType(ScanSettings.CALLBACK_TYPE_ALL_MATCHES)
            .build()

        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                handleScanResult(result, serviceUuid)
            }

            override fun onBatchScanResults(results: MutableList<ScanResult>) {
                for (result in results) {
                    handleScanResult(result, serviceUuid)
                }
            }

            override fun onScanFailed(errorCode: Int) {
                activeCallback = null
                activeScanner = null
                _state.value = BleScanState.Failed(
                    errorCode = errorCode,
                    reason = describeScanFailure(errorCode)
                )
            }
        }

        return try {
            scanner.startScan(listOf(filter), settings, callback)
            activeScanner = scanner
            activeCallback = callback
            _state.value = BleScanState.Scanning
            true
        } catch (se: SecurityException) {
            _state.value = BleScanState.Failed(
                errorCode = ERROR_MISSING_PERMISSION,
                reason = "Scan permission denied: ${se.message}"
            )
            false
        }
    }

    @SuppressLint("MissingPermission")
    fun stopScanning() {
        val scanner = activeScanner
        val callback = activeCallback
        activeScanner = null
        activeCallback = null

        if (scanner != null && callback != null) {
            try {
                scanner.stopScan(callback)
            } catch (_: SecurityException) {
                // Permission revoked while stopping scan
            } catch (_: IllegalStateException) {
                // Bluetooth adapter already turned off
            }
        }
        debouncer.clear()
        _state.value = BleScanState.Idle
    }

    private fun handleScanResult(result: ScanResult, serviceUuid: ParcelUuid) {
        val device = result.device ?: return
        val address = device.address ?: return
        if (!debouncer.shouldEmit(address)) return

        val peer = DiscoveredBlePeer(
            address = address,
            rssi = result.rssi,
            serviceData = result.scanRecord?.getServiceData(serviceUuid),
            discoveredAtMs = timeProvider(),
            bluetoothDevice = device
        )
        _discoveredPeers.tryEmit(peer)
    }

    companion object {
        const val ERROR_MISSING_PERMISSION = -1001
        const val ERROR_BLUETOOTH_DISABLED = -1002
        const val ERROR_SCANNER_UNAVAILABLE = -1003

        fun describeScanFailure(errorCode: Int): String {
            return when (errorCode) {
                ScanCallback.SCAN_FAILED_ALREADY_STARTED -> "Scan already started"
                ScanCallback.SCAN_FAILED_APPLICATION_REGISTRATION_FAILED -> "App registration failed"
                ScanCallback.SCAN_FAILED_INTERNAL_ERROR -> "Internal Bluetooth stack error"
                ScanCallback.SCAN_FAILED_FEATURE_UNSUPPORTED -> "BLE scanning feature unsupported"
                ScanCallback.SCAN_FAILED_OUT_OF_HARDWARE_RESOURCES -> "Out of hardware scan resources"
                ScanCallback.SCAN_FAILED_SCANNING_TOO_FREQUENTLY -> "Scanning started too frequently"
                else -> "Unknown BLE scan failure ($errorCode)"
            }
        }
    }
}
