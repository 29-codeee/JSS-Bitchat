package com.jss.bitchat.core.bluetooth

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.BluetoothLeAdvertiser
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.ParcelUuid
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * State of the BLE peripheral advertiser.
 */
sealed interface BleAdvertiseState {
    data object Idle : BleAdvertiseState
    data object Starting : BleAdvertiseState
    data object Advertising : BleAdvertiseState
    data class Failed(val errorCode: Int, val reason: String) : BleAdvertiseState
}

/**
 * Pure validation helper for legacy BLE advertisement packet budgets (31 bytes max).
 *
 * Legacy advertising with Flags (3 bytes) + one 128-bit Service UUID (18 bytes) consumes
 * 21 bytes, leaving at most 10 bytes for any optional service data.
 */
object BleAdvertisementBudget {
    const val LEGACY_MAX_ADVERTISE_BYTES: Int = 31
    private const val FLAGS_AD_BYTES: Int = 3
    private const val SERVICE_UUID_128_AD_BYTES: Int = 18

    const val BASE_SERVICE_ADVERTISE_BYTES: Int = FLAGS_AD_BYTES + SERVICE_UUID_128_AD_BYTES // 21 bytes

    /**
     * Computes encoded advertisement byte count for a primary packet containing only the
     * 128-bit [BleUuids.SERVICE_UUID] and optional [serviceDataLength] bytes.
     */
    fun estimatePrimaryPacketBytes(serviceDataLength: Int = 0): Int {
        require(serviceDataLength >= 0) { "serviceDataLength must be non-negative" }
        val serviceDataOverhead = if (serviceDataLength > 0) 2 + 16 + serviceDataLength else 0
        return BASE_SERVICE_ADVERTISE_BYTES + serviceDataOverhead
    }

    fun fitsLegacyAdvertisePacket(serviceDataLength: Int = 0): Boolean {
        return estimatePrimaryPacketBytes(serviceDataLength) <= LEGACY_MAX_ADVERTISE_BYTES
    }
}

/**
 * Advertises the JSS BitChat GATT service UUID so nearby central nodes can discover this phone.
 */
class BleAdvertiser(
    private val context: Context
) {
    private val _state = MutableStateFlow<BleAdvertiseState>(BleAdvertiseState.Idle)
    val state: StateFlow<BleAdvertiseState> = _state.asStateFlow()

    private var activeAdvertiser: BluetoothLeAdvertiser? = null
    private var activeCallback: AdvertiseCallback? = null

    @SuppressLint("MissingPermission")
    fun startAdvertising(
        advertiseMode: Int = AdvertiseSettings.ADVERTISE_MODE_BALANCED,
        txPowerLevel: Int = AdvertiseSettings.ADVERTISE_TX_POWER_MEDIUM,
        sdkInt: Int = Build.VERSION.SDK_INT
    ): Boolean {
        if (_state.value is BleAdvertiseState.Advertising || _state.value is BleAdvertiseState.Starting) {
            return true
        }

        val required = BlePermissions.advertisePermissions(sdkInt)
        val missing = required.filter { perm ->
            ContextCompat.checkSelfPermission(context, perm) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) {
            _state.value = BleAdvertiseState.Failed(
                errorCode = ERROR_MISSING_PERMISSION,
                reason = "Missing advertise permission(s): ${missing.joinToString()}"
            )
            return false
        }

        val bluetoothManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val adapter = bluetoothManager?.adapter
        if (adapter == null || !adapter.isEnabled) {
            _state.value = BleAdvertiseState.Failed(
                errorCode = ERROR_BLUETOOTH_DISABLED,
                reason = "Bluetooth adapter is unavailable or disabled"
            )
            return false
        }

        if (!adapter.isMultipleAdvertisementSupported) {
            _state.value = BleAdvertiseState.Failed(
                errorCode = ERROR_ADVERTISING_UNSUPPORTED,
                reason = "BLE peripheral advertising is not supported on this device"
            )
            return false
        }

        val advertiser = adapter.bluetoothLeAdvertiser
        if (advertiser == null) {
            _state.value = BleAdvertiseState.Failed(
                errorCode = ERROR_ADVERTISING_UNSUPPORTED,
                reason = "BLE advertiser is unavailable"
            )
            return false
        }

        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(advertiseMode)
            .setTxPowerLevel(txPowerLevel)
            .setConnectable(true)
            .build()

        // Keep advertisement compact (Service UUID only) so it stays within 31 bytes
        val data = AdvertiseData.Builder()
            .setIncludeDeviceName(false)
            .setIncludeTxPowerLevel(false)
            .addServiceUuid(ParcelUuid(BleUuids.SERVICE_UUID))
            .build()

        val callback = object : AdvertiseCallback() {
            override fun onStartSuccess(settingsInEffect: AdvertiseSettings?) {
                _state.value = BleAdvertiseState.Advertising
            }

            override fun onStartFailure(errorCode: Int) {
                activeAdvertiser = null
                activeCallback = null
                _state.value = BleAdvertiseState.Failed(
                    errorCode = errorCode,
                    reason = describeAdvertiseFailure(errorCode)
                )
            }
        }

        return try {
            _state.value = BleAdvertiseState.Starting
            activeAdvertiser = advertiser
            activeCallback = callback
            advertiser.startAdvertising(settings, data, callback)
            true
        } catch (se: SecurityException) {
            activeAdvertiser = null
            activeCallback = null
            _state.value = BleAdvertiseState.Failed(
                errorCode = ERROR_MISSING_PERMISSION,
                reason = "Advertise permission denied: ${se.message}"
            )
            false
        }
    }

    @SuppressLint("MissingPermission")
    fun stopAdvertising() {
        val advertiser = activeAdvertiser
        val callback = activeCallback
        activeAdvertiser = null
        activeCallback = null

        if (advertiser != null && callback != null) {
            try {
                advertiser.stopAdvertising(callback)
            } catch (_: SecurityException) {
                // Permission revoked while stopping advertising
            } catch (_: IllegalStateException) {
                // Bluetooth adapter already turned off
            }
        }
        _state.value = BleAdvertiseState.Idle
    }

    companion object {
        const val ERROR_MISSING_PERMISSION = -1001
        const val ERROR_BLUETOOTH_DISABLED = -1002
        const val ERROR_ADVERTISING_UNSUPPORTED = -1004

        fun describeAdvertiseFailure(errorCode: Int): String {
            return when (errorCode) {
                AdvertiseCallback.ADVERTISE_FAILED_DATA_TOO_LARGE -> "Advertisement data exceeds 31 bytes"
                AdvertiseCallback.ADVERTISE_FAILED_TOO_MANY_ADVERTISERS -> "Too many active BLE advertisers"
                AdvertiseCallback.ADVERTISE_FAILED_ALREADY_STARTED -> "Advertising already started"
                AdvertiseCallback.ADVERTISE_FAILED_INTERNAL_ERROR -> "Internal Bluetooth stack error"
                AdvertiseCallback.ADVERTISE_FAILED_FEATURE_UNSUPPORTED -> "BLE advertising feature unsupported"
                else -> "Unknown BLE advertise failure ($errorCode)"
            }
        }
    }
}
