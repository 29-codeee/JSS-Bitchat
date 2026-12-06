package com.jss.bitchat.core.bluetooth

import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build

/**
 * Snapshot of the device's BLE hardware, adapter, and permission readiness.
 */
data class BleCapabilityStatus(
    val hasBleHardware: Boolean,
    val hasBluetoothAdapter: Boolean,
    val isBluetoothEnabled: Boolean,
    val canScan: Boolean,
    val canAdvertise: Boolean,
    val missingPermissions: List<String>
) {
    /** True when the device can operate at least as a BLE Central (scan & connect). */
    val isReadyForCentral: Boolean
        get() = hasBleHardware &&
            hasBluetoothAdapter &&
            isBluetoothEnabled &&
            canScan &&
            missingPermissions.isEmpty()

    /** True when the device supports both Central and Peripheral/Advertising roles. */
    val isReadyForFullMesh: Boolean
        get() = isReadyForCentral && canAdvertise
}

/**
 * Safely evaluates BLE hardware capabilities, adapter state, and runtime permissions.
 */
class BleCapabilities(
    private val context: Context
) {
    fun checkStatus(sdkInt: Int = Build.VERSION.SDK_INT): BleCapabilityStatus {
        val hasBleHardware = context.packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE)
        val bluetoothManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val adapter = bluetoothManager?.adapter
        val hasAdapter = adapter != null
        val isEnabled = adapter?.isEnabled == true
        val missingPermissions = BlePermissions.missingPermissions(context, sdkInt)

        val canScan = hasBleHardware && isEnabled && try {
            adapter?.bluetoothLeScanner != null
        } catch (_: SecurityException) {
            false
        }

        val canAdvertise = hasBleHardware && isEnabled && try {
            adapter?.isMultipleAdvertisementSupported == true && adapter.bluetoothLeAdvertiser != null
        } catch (_: SecurityException) {
            false
        }

        return BleCapabilityStatus(
            hasBleHardware = hasBleHardware,
            hasBluetoothAdapter = hasAdapter,
            isBluetoothEnabled = isEnabled,
            canScan = canScan,
            canAdvertise = canAdvertise,
            missingPermissions = missingPermissions
        )
    }
}
