package com.jss.bitchat.core.bluetooth

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat

/**
 * Resolves and verifies runtime BLE permissions across Android API levels (API 26+).
 *
 * Matches the manifest declarations in AndroidManifest.xml:
 * - API 31+ (Android 12+): BLUETOOTH_SCAN, BLUETOOTH_ADVERTISE, BLUETOOTH_CONNECT.
 * - API 26..30 (Android 8..11): ACCESS_FINE_LOCATION (BLUETOOTH / BLUETOOTH_ADMIN are install-time).
 */
object BlePermissions {

    /**
     * All runtime permissions required to operate full BLE mesh functionality
     * (scanning, advertising, and GATT connections) on [sdkInt].
     */
    fun requiredPermissions(sdkInt: Int = Build.VERSION.SDK_INT): List<String> {
        return if (sdkInt >= Build.VERSION_CODES.S) {
            listOf(
                Manifest.permission.BLUETOOTH_SCAN,
                Manifest.permission.BLUETOOTH_ADVERTISE,
                Manifest.permission.BLUETOOTH_CONNECT
            )
        } else {
            listOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }
    }

    /** Runtime permissions required specifically for BLE scanning on [sdkInt]. */
    fun scanPermissions(sdkInt: Int = Build.VERSION.SDK_INT): List<String> {
        return if (sdkInt >= Build.VERSION_CODES.S) {
            listOf(Manifest.permission.BLUETOOTH_SCAN)
        } else {
            listOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }
    }

    /** Runtime permissions required specifically for BLE advertising on [sdkInt]. */
    fun advertisePermissions(sdkInt: Int = Build.VERSION.SDK_INT): List<String> {
        return if (sdkInt >= Build.VERSION_CODES.S) {
            listOf(Manifest.permission.BLUETOOTH_ADVERTISE)
        } else {
            emptyList()
        }
    }

    /** Runtime permissions required specifically for GATT connections on [sdkInt]. */
    fun connectPermissions(sdkInt: Int = Build.VERSION.SDK_INT): List<String> {
        return if (sdkInt >= Build.VERSION_CODES.S) {
            listOf(Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            emptyList()
        }
    }

    /**
     * Filters [requiredPermissions] using [isGranted] to return only missing permissions.
     */
    fun missingPermissions(
        isGranted: (String) -> Boolean,
        sdkInt: Int = Build.VERSION.SDK_INT
    ): List<String> {
        return requiredPermissions(sdkInt).filterNot(isGranted)
    }

    /**
     * Returns the list of required runtime BLE permissions not yet granted in [context].
     */
    fun missingPermissions(
        context: Context,
        sdkInt: Int = Build.VERSION.SDK_INT
    ): List<String> {
        return missingPermissions(
            isGranted = { permission ->
                ContextCompat.checkSelfPermission(context, permission) ==
                    PackageManager.PERMISSION_GRANTED
            },
            sdkInt = sdkInt
        )
    }

    /** Returns true if all required BLE runtime permissions are granted for [context]. */
    fun hasAllPermissions(
        context: Context,
        sdkInt: Int = Build.VERSION.SDK_INT
    ): Boolean = missingPermissions(context, sdkInt).isEmpty()
}
