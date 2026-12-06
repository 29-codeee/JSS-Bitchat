package com.jss.bitchat.core.identity

import com.jss.bitchat.core.mesh.PeerId
import com.jss.bitchat.core.protocol.PacketIdGenerator

/**
 * Supplies this installation's stable app-level peer identity.
 *
 * The identity must never be derived from a Bluetooth MAC address, phone
 * number, Android ID, or user name. Persistence is owned by the data/security
 * layer; this interface lets transport code depend on the contract rather than
 * DataStore or Room.
 */
interface LocalPeerIdentity {
    val peerId: PeerId
}

/**
 * Loads or creates the installation's stable peer identity.
 *
 * Implementations must be idempotent: concurrent or repeated calls return the
 * same persisted PeerId.
 */
interface LocalIdentityStore {
    suspend fun getOrCreate(): PeerId
}

/**
 * In-memory identity for early BLE bring-up and JVM tests.
 *
 * Replace this with a DataStore/Keystore-backed implementation during the
 * identity and persistence milestone. The generated value is still a
 * cryptographically random 128-bit identifier, so it is safe for a single
 * app session.
 */
class InMemoryLocalPeerIdentity(
    idGenerator: PacketIdGenerator = PacketIdGenerator()
) : LocalPeerIdentity {
    override val peerId: PeerId = PeerId.fromByteArray(idGenerator.generateId())
}

/** Fixed identity for tests and deterministic diagnostics. */
class FixedLocalPeerIdentity(override val peerId: PeerId) : LocalPeerIdentity
