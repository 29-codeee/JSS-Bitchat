package com.jss.bitchat.core.bluetooth

import android.Manifest
import android.os.Build
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BleFoundationTest {

    @Test
    fun `service and characteristic UUIDs are distinct and valid`() {
        val uuids = setOf(
            BleUuids.SERVICE_UUID,
            BleUuids.RX_CHARACTERISTIC_UUID,
            BleUuids.TX_CHARACTERISTIC_UUID,
            BleUuids.CONTROL_CHARACTERISTIC_UUID,
            BleUuids.CCCD_DESCRIPTOR_UUID
        )
        assertEquals(5, uuids.size)
        assertNotEquals(BleUuids.SERVICE_UUID, BleUuids.CCCD_DESCRIPTOR_UUID)

        assertTrue(BleUuids.isKnownCharacteristic(BleUuids.RX_CHARACTERISTIC_UUID))
        assertTrue(BleUuids.isKnownCharacteristic(BleUuids.TX_CHARACTERISTIC_UUID))
        assertTrue(BleUuids.isKnownCharacteristic(BleUuids.CONTROL_CHARACTERISTIC_UUID))
        assertFalse(BleUuids.isKnownCharacteristic(BleUuids.SERVICE_UUID))
        assertFalse(BleUuids.isKnownCharacteristic(BleUuids.CCCD_DESCRIPTOR_UUID))
    }

    @Test
    fun `requiredPermissions returns location permission on Android 8 through 11`() {
        val api26 = BlePermissions.requiredPermissions(sdkInt = Build.VERSION_CODES.O)
        val api30 = BlePermissions.requiredPermissions(sdkInt = Build.VERSION_CODES.R)

        assertEquals(listOf(Manifest.permission.ACCESS_FINE_LOCATION), api26)
        assertEquals(listOf(Manifest.permission.ACCESS_FINE_LOCATION), api30)
        assertEquals(emptyList<String>(), BlePermissions.advertisePermissions(sdkInt = Build.VERSION_CODES.R))
        assertEquals(emptyList<String>(), BlePermissions.connectPermissions(sdkInt = Build.VERSION_CODES.R))
    }

    @Test
    fun `requiredPermissions returns granular Bluetooth permissions on Android 12 and above`() {
        val expected = listOf(
            Manifest.permission.BLUETOOTH_SCAN,
            Manifest.permission.BLUETOOTH_ADVERTISE,
            Manifest.permission.BLUETOOTH_CONNECT
        )

        assertEquals(expected, BlePermissions.requiredPermissions(sdkInt = Build.VERSION_CODES.S))
        assertEquals(expected, BlePermissions.requiredPermissions(sdkInt = 34))
        assertEquals(listOf(Manifest.permission.BLUETOOTH_SCAN), BlePermissions.scanPermissions(sdkInt = 34))
        assertEquals(listOf(Manifest.permission.BLUETOOTH_ADVERTISE), BlePermissions.advertisePermissions(sdkInt = 34))
        assertEquals(listOf(Manifest.permission.BLUETOOTH_CONNECT), BlePermissions.connectPermissions(sdkInt = 34))
    }

    @Test
    fun `missingPermissions filters out already granted permissions`() {
        val granted = setOf(
            Manifest.permission.BLUETOOTH_SCAN,
            Manifest.permission.BLUETOOTH_CONNECT
        )

        val missing = BlePermissions.missingPermissions(
            isGranted = { it in granted },
            sdkInt = Build.VERSION_CODES.S
        )

        assertEquals(listOf(Manifest.permission.BLUETOOTH_ADVERTISE), missing)
    }

    @Test
    fun `BleCapabilityStatus readiness flags evaluate hardware, bluetooth state, and permissions`() {
        val fullReady = BleCapabilityStatus(
            hasBleHardware = true,
            hasBluetoothAdapter = true,
            isBluetoothEnabled = true,
            canScan = true,
            canAdvertise = true,
            missingPermissions = emptyList()
        )
        assertTrue(fullReady.isReadyForCentral)
        assertTrue(fullReady.isReadyForFullMesh)

        val centralOnly = fullReady.copy(canAdvertise = false)
        assertTrue(centralOnly.isReadyForCentral)
        assertFalse(centralOnly.isReadyForFullMesh)

        val missingPerm = fullReady.copy(missingPermissions = listOf(Manifest.permission.BLUETOOTH_SCAN))
        assertFalse(missingPerm.isReadyForCentral)
        assertFalse(missingPerm.isReadyForFullMesh)

        val btDisabled = fullReady.copy(isBluetoothEnabled = false)
        assertFalse(btDisabled.isReadyForCentral)
        assertFalse(btDisabled.isReadyForFullMesh)
    }
}
