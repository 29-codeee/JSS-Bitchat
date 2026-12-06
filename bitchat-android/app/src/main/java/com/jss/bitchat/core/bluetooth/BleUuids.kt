package com.jss.bitchat.core.bluetooth

import java.util.UUID

/**
 * Stable 128-bit BLE GATT Service, Characteristic, and Descriptor UUIDs for JSS BitChat.
 *
 * All participating phones must share these exact UUID constants so peers can
 * discover the BitChat GATT service and bind RX/TX/CONTROL channels reliably.
 */
object BleUuids {
    /** Primary JSS BitChat GATT service UUID advertised by peripheral nodes. */
    val SERVICE_UUID: UUID = UUID.fromString("f47b5e2d-4a9e-4c5a-9b3f-8e1d2c3a4b00")

    /** Client -> Server frame write characteristic. */
    val RX_CHARACTERISTIC_UUID: UUID = UUID.fromString("f47b5e2d-4a9e-4c5a-9b3f-8e1d2c3a4b01")

    /** Server -> Client notification/indication characteristic. */
    val TX_CHARACTERISTIC_UUID: UUID = UUID.fromString("f47b5e2d-4a9e-4c5a-9b3f-8e1d2c3a4b02")

    /** Bidirectional handshake/control characteristic (read/write/notify). */
    val CONTROL_CHARACTERISTIC_UUID: UUID = UUID.fromString("f47b5e2d-4a9e-4c5a-9b3f-8e1d2c3a4b03")

    /** Standard Bluetooth SIG Client Characteristic Configuration Descriptor (0x2902). */
    val CCCD_DESCRIPTOR_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

    /** Returns true if [uuid] belongs to one of the JSS BitChat GATT characteristics. */
    fun isKnownCharacteristic(uuid: UUID): Boolean {
        return uuid == RX_CHARACTERISTIC_UUID ||
            uuid == TX_CHARACTERISTIC_UUID ||
            uuid == CONTROL_CHARACTERISTIC_UUID
    }
}
