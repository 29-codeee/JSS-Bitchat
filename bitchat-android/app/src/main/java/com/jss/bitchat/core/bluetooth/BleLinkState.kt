package com.jss.bitchat.core.bluetooth

/**
 * Lifecycle state of one BLE GATT link.
 *
 * A raw GATT connection is not a usable mesh link until the app-level
 * handshake has completed successfully.
 */
enum class BleLinkState {
    DISCOVERED,
    CONNECTING,
    CONNECTED,
    HANDSHAKING,
    READY,
    DISCONNECTING,
    DISCONNECTED,
    FAILED
}

/**
 * Local role on a BLE GATT link.
 *
 * CENTRAL means this phone initiated the connection and writes to the peer's RX
 * characteristic. PERIPHERAL means this phone hosts the GATT server and sends
 * data to the peer through TX notifications.
 */
enum class BleLinkRole {
    CENTRAL,
    PERIPHERAL
}
