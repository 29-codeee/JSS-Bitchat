package com.jss.bitchat.core.bluetooth

import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.ScanCallback
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BleDiscoveryTest {

    @Test
    fun `ScanResultDebouncer suppresses rapid duplicate MAC reports within throttle window`() {
        var nowMs = 1_000L
        val debouncer = ScanResultDebouncer(
            throttleMs = 2_000L,
            timeProvider = { nowMs }
        )

        assertTrue(debouncer.shouldEmit("AA:BB:CC:DD:EE:01"))
        assertFalse(debouncer.shouldEmit("AA:BB:CC:DD:EE:01"))

        nowMs += 1_999L
        assertFalse(debouncer.shouldEmit("AA:BB:CC:DD:EE:01"))

        // Different address emits immediately
        assertTrue(debouncer.shouldEmit("AA:BB:CC:DD:EE:02"))

        // Past throttle window emits again
        nowMs += 1L
        assertTrue(debouncer.shouldEmit("AA:BB:CC:DD:EE:01"))
    }

    @Test
    fun `ScanResultDebouncer rejects blank addresses and bounds tracked addresses`() {
        val debouncer = ScanResultDebouncer(
            throttleMs = 5_000L,
            maxTrackedAddresses = 3,
            timeProvider = { 1_000L }
        )

        assertFalse(debouncer.shouldEmit(""))
        assertFalse(debouncer.shouldEmit("   "))

        assertTrue(debouncer.shouldEmit("00:00:00:00:00:01"))
        assertTrue(debouncer.shouldEmit("00:00:00:00:00:02"))
        assertTrue(debouncer.shouldEmit("00:00:00:00:00:03"))
        assertTrue(debouncer.shouldEmit("00:00:00:00:00:04"))

        assertEquals(3, debouncer.trackedCount())
    }

    @Test
    fun `BleAdvertisementBudget confirms service-UUID-only packet fits legacy 31-byte limit`() {
        assertEquals(21, BleAdvertisementBudget.estimatePrimaryPacketBytes())
        assertTrue(BleAdvertisementBudget.fitsLegacyAdvertisePacket())
        // Adding a 16-byte serviceData block to a 128-bit UUID packet exceeds 31 bytes
        assertFalse(BleAdvertisementBudget.fitsLegacyAdvertisePacket(serviceDataLength = 16))
    }

    @Test
    fun `failure description helpers map Android scan and advertise codes`() {
        assertTrue(
            BleScanner.describeScanFailure(ScanCallback.SCAN_FAILED_ALREADY_STARTED)
                .contains("already", ignoreCase = true)
        )
        assertTrue(
            BleAdvertiser.describeAdvertiseFailure(AdvertiseCallback.ADVERTISE_FAILED_DATA_TOO_LARGE)
                .contains("31", ignoreCase = true)
        )
    }
}
