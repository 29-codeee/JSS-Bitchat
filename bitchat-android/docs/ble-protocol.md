# BLE Transport Protocol (v1)

This document freezes the BLE GATT contract implemented by
`core/bluetooth`. It is intentionally transport-focused: mesh packet layout,
ACK semantics, and controlled flooding are defined in
`docs/networking/engine-guide/03-packet-protocol.md` and
`docs/networking/engine-guide/06-mesh-routing.md`.

## 1. Roles

A phone may act as both roles:

- **Central / GATT client**: scans, connects, discovers services, requests MTU,
  enables notifications, writes frames to RX and CONTROL.
- **Peripheral / GATT server**: advertises, hosts the service, accepts writes,
  serves CONTROL reads, and sends TX notifications.

A raw GATT connection is not a mesh link. A link becomes usable only after the
app-level handshake succeeds and reaches `READY`.

## 2. Service and characteristics

Service UUID: `f47b5e2d-4a9e-4c5a-9b3f-8e1d2c3a4b00`

| Characteristic | UUID suffix | Properties | Direction |
|---|---|---|---|
| RX | `...4b01` | WRITE, WRITE_NO_RESPONSE | Client → Server |
| TX | `...4b02` | NOTIFY | Server → Client |
| CONTROL | `...4b03` | READ, WRITE, NOTIFY | Both directions |
| CCCD | `00002902-0000-1000-8000-00805f9b34fb` | READ, WRITE | Client subscription |

The full UUIDs are defined once in `BleUuids.kt`.

## 3. Peer identity

The app-level identity is an opaque random 128-bit value generated on first
launch and persisted in DataStore. It is never derived from a Bluetooth MAC
address, Android ID, phone number, or user name.

- `PeerId` is a 32-character hexadecimal string.
- Construction canonicalizes hex input to lowercase, so handshake bytes,
  diagnostics, and stored values compare as one identity.
- The all-zero PeerId (`00000000000000000000000000000000`) is reserved for
  broadcast and is never accepted as a locally generated identity.
- The local identity is loaded before the mesh engine starts; BLE is not started
  when runtime permissions are missing.
- The handshake carries the identity but is **not authentication**. Security
  identity verification remains a separate milestone.

## 4. Connection setup

Client sequence:

1. Scan for the service UUID.
2. Connect with `connectGatt(..., autoConnect = false, TRANSPORT_LE)`.
3. Wait for `STATE_CONNECTED`.
4. Discover services and verify the service and all three characteristics.
5. Request MTU 247 and observe the negotiated value.
6. Require **MTU ≥ 30** before handshake.
7. Enable TX and CONTROL notifications locally and write both CCCDs.
8. Write the local 27-byte handshake to CONTROL.
9. Read CONTROL to obtain the server's handshake.
10. Run `BleHandshakeNegotiator`; mark the link READY only on success.

Server sequence:

1. Open the GATT server and add the service.
2. Advertise the service UUID.
3. Track connected clients and per-client MTU.
4. Reassemble and validate RX/CONTROL writes.
5. On CONTROL write, parse and negotiate the client handshake.
6. On CONTROL read, return the local handshake.
7. Notify TX only to clients that enabled the TX CCCD.

## 5. Handshake wire format

Binary, big-endian, 27 bytes:

| Offset | Size | Field |
|---|---|---|
| 0 | 2 | Magic `0x4A 0x48` (`"JH"`) |
| 2 | 1 | Protocol version (1) |
| 3 | 1 | Framing version (1) |
| 4 | 1 | Supported packet types bitmask (DATA=0x01, ACK=0x02, CONTROL=0x04) |
| 5 | 2 | Capability flags (unsigned 16-bit) |
| 7 | 4 | Maximum accepted logical packet size (unsigned 32-bit) |
| 11 | 16 | Originating PeerId (raw bytes) |

Negotiation rejects:

- unsupported protocol version
- unsupported framing version
- self-connection (remote PeerId equals local PeerId)
- maximum packet size smaller than the 76-byte mesh header
- missing DATA or ACK support

The negotiated logical packet size is `min(local, remote)`.

The handshake is **not authentication**. It establishes compatibility and
identity; security identity verification is a separate milestone.

## 6. MTU and framing

- Default ATT MTU is 23, giving 20 usable bytes.
- The 27-byte handshake therefore requires **MTU ≥ 30** and is sent
  unfragmented for v1 bring-up.
- DATA/ACK logical frames are split with the 17-byte fragment header defined in
  `FrameFragmenter.kt` and reassembled by `FrameReassembler.kt`.
- Usable characteristic value size is `MTU - 3`; the minimum supported payload
  is 20 bytes.
- Fragmentation is valid at the minimum 20-byte ATT payload.

Fragment header:

| Offset | Size | Field |
|---|---|---|
| 0 | 1 | Framing version (1) |
| 1 | 8 | Transfer ID |
| 9 | 2 | Fragment index |
| 11 | 2 | Fragment count |
| 13 | 4 | Total logical length |
| 17 | N | Payload |

Reassembly is bounded per peer, rejects inconsistent metadata and oversized
lengths, suppresses duplicate fragments, and expires incomplete transfers after
30 seconds.

## 7. Link lifecycle

```text
DISCOVERED -> CONNECTING -> CONNECTED -> HANDSHAKING -> READY
                                              |
                                              +-> FAILED
Any state -> DISCONNECTED
```

On disconnect or failure:

- mark the peer not ready
- cancel pending GATT operations
- clear reassembly state
- close GATT resources
- emit the corresponding link event
- record a per-address reconnect backoff deadline

## 8. Reconnect policy

- Reconnect delays grow exponentially with jitter, starting at 500 ms and
  capped at 30 seconds.
- Scan-driven attempts to a failing address are gated by the same deadline, so
  a rotating scan result cannot create a connect storm.
- A previously READY central link schedules one delayed reconnect attempt; a
  link that fails during bring-up waits for the next discovery window.
- A successful handshake clears the address's backoff.
- Backoff bookkeeping is bounded to 128 addresses.
- Duplicate links rejected by role preference do not trigger reconnect loops.

## 9. Delivery meaning

`BlePacketTransport.send(...) == Accepted` means the local BLE stack accepted
the complete fragment sequence. It does **not** mean the remote application
delivered the message. End-to-end delivery is confirmed only by the mesh-layer
ACK from the destination PeerId.

The mesh layer retries an unacknowledged message with fresh packet IDs and a
bounded exponential backoff (default 3 total transmissions). It emits
`MeshEvent.MessageDeliveryFailed` when the bound is exhausted and cancels
pending retries as soon as a valid end-to-end ACK arrives.

## 10. Broadcast

The all-zero destination `00000000000000000000000000000000` is the reserved
broadcast address. Broadcast is explicit: an all-zero destination is never
inferred from an otherwise invalid unicast address.

- Every receiver that sees a broadcast packet for the first time delivers it
  locally once.
- Relays decrement TTL and forward to every ready peer except the ingress peer.
- Broadcast DATA/CONTROL packets are **not ACKed**; a broadcast ACK is rejected
  as malformed.
- The origin does not deliver its own broadcast and does not track it for
  end-to-end retry.
- Duplicate suppression remains keyed by packet ID, so a diamond topology
  delivers a broadcast once per node.
- TTL exhaustion is reported with `MeshEvent.TtlExpired` exactly like unicast.

`MeshRouter.sendBroadcast(...)` and `BleMeshEngine.sendBroadcast(...)` are the
supported entry points. Calling `sendMessage` with the broadcast address is
rejected.

## 11. Forwarding queue and link retries

Each ready peer has a bounded outbound queue (64 frames). The router stages
frames and a per-peer worker drains them, so packet reception never blocks on a
slow or failing GATT write.

- A link-level `SendResult.Rejected` requeues the frame at the head of that
  peer's queue.
- Requeue backoff starts at 200 ms, doubles, and caps at 2 seconds.
- A frame gets at most 3 local link-send attempts.
- After the final rejection the frame is dropped for that peer and
  `MeshEvent.LinkSendFailed` is emitted. Other peers are unaffected.
- If the peer is no longer READY, its queue is cleared instead of retrying.
- Queue overflow emits `MeshEvent.ForwardingQueueFull` and drops only the new
  frame.
- `MeshEvent.PacketRelayed` reports frames accepted into the local forwarding
  queues, not remote delivery.

Link-level retries are independent of end-to-end ACK retries in section 9.

## 12. Foreground service

The visible app screen starts `MeshForegroundService` after all runtime BLE
permissions are granted. The service declares
`foregroundServiceType="connectedDevice"` and owns the single application-wide
`MeshSessionController`.

- The notification shows `Starting`, `Running` (with ready-peer count), or a
  failure, and exposes a Stop action.
- Stopping the service tears down the engine, links, queues, and retry jobs.
- Leaving the activity does not stop the mesh; the user stops it from the
  notification or the in-app Stop button.
- The service returns `START_NOT_STICKY` and never restarts BLE silently after a
  system kill; the user must start it again.
- `POST_NOTIFICATIONS` is declared for Android 13+ but is not required for the
  foreground service itself.
