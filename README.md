<div align="center">

# JSS BitChat
### *When the bars disappear, the campus becomes the network.*

**An offline-first Android app for end-to-end encrypted multi-hop direct & private group chat, live Bluetooth voice calling, campus announcements, resilient study notes, system notifications, and peer-to-peer file sharing — powered purely by Bluetooth Low Energy (BLE) with zero internet or cellular signal.**

[![Platform](https://img.shields.io/badge/Android_App-API_26%2B_(Android_8.0%2B)-3DDC84?style=for-the-badge&logo=android&logoColor=white)](bitchat-android/)
[![Kotlin](https://img.shields.io/badge/Kotlin-Jetpack_Compose-7F52FF?style=for-the-badge&logo=kotlin&logoColor=white)](bitchat-android/)
[![Transport](https://img.shields.io/badge/Transport-BLE_Multi--Hop_Mesh-0082FC?style=for-the-badge&logo=bluetooth&logoColor=white)](#how-a-message-travels-without-internet)
[![Crypto](https://img.shields.io/badge/Security-ECDH_P--256_%2B_AES--256--GCM-1B5E20?style=for-the-badge&logo=letsencrypt&logoColor=white)](#blind-relay-end-to-end-encryption)
[![Voice](https://img.shields.io/badge/Calling-Offline_BLE_Voice_(ADPCM)-E65100?style=for-the-badge)](#offline-bluetooth-voice-calling)

</div>

---

## Why JSS BitChat Exists

Basement labs, thick concrete lecture halls, rural corridors, crowded fests, and power outages all have one thing in common: **zero cellular bars and dead Wi-Fi.**

**JSS BitChat is a real, installable Android application** (not a mock prototype or Wi-Fi wrapper) that turns nearby smartphones into a self-healing, peer-to-peer **Bluetooth Low Energy mesh**. Every phone running the app acts simultaneously as a **BLE Central** (scanner/client) and a **BLE Peripheral** (advertiser/GATT server). If the classmate you want to message, send notes to, or **call** is too far away for direct Bluetooth, your packet hops across another student's phone in between — **completely blind and end-to-end encrypted**, so the middle phone can never read a word, inspect a file, or eavesdrop on a millisecond of audio.

---

## It's a Real Android App (Zero Dummy Data)

Install `JSS BitChat` on Android 8.0+ phones (API 26+) and it runs completely offline from launch:

| Tab in the Android App | What It Actually Does Over Bluetooth LE |
| :--- | :--- |
| **Messages** | 1-to-1 **E2E-encrypted direct chat** + **Private E2EE Groups** (create groups with selected classmates, add people, rename, view live member status, leave, filter by `All` / `Groups` / `Unread`) + **Campus Broadcast** channel. Includes encrypted file attachments, delivery ACKs, automatic offline store-and-forward, chat/message deletion (long-press a bubble to delete), and one-tap **offline Bluetooth voice calling**. |
| **Bulletin (Announcements)** | Broadcast tagged updates (`Campus update`, `Academic`, `Community`) across the entire reachable BLE mesh with deduplication (`remoteId`), automatic offline sync when new peers walk into range, heads-up notifications, and delete controls. |
| **Notes** | Share categorized study materials (`Computer Science`, `Biology`, `Mathematics`) with **actual file bytes transferred over BLE chunks** using outbound queue backpressure, live chunk progress (`Receiving BLE X/Y`), **automatic + tap-to-retry missing-chunk recovery (`FileChunkRequest`)**, offline opening via Android `FileProvider`, notifications, and delete controls (with local file cleanup). |
| **Files** | Peer-to-peer **multi-file sharing** with encrypted Offer → Accept/Decline → Backpressure-paced Chunked Transfer progress tracking (up to 512 KB per file), reassembled and saved directly on the recipient's phone, with per-transfer delete and clear-history controls. |
| **Mesh** | Live BLE Mesh Dashboard: 128-bit Peer ID, one-tap Bluetooth enable prompt (`ACTION_REQUEST_ENABLE`), live connected & multi-hop peers, direct Call/Chat triggers, profile editor, and a real-time mesh telemetry log (handshakes, relays, ACKs, TTL drops). |

> **Bonus Companion Server:** The repo root also includes an optional **Node.js + Express + PostgreSQL / embedded PGlite** web app (`server.js`, `app.js`, `index.html`) for local campus Wi-Fi or cloud mirroring via Server-Sent Events (SSE), complete with member-scoped private groups and full delete support. The Android app works 100% independently without it.

---

## How a Message Travels Without Internet

```text
  [ Phone A: Sender ]  ~~~~ BLE ~~~~>  [ Phone B: Middle Relay ]  ~~~~ BLE ~~~~>  [ Phone C: Recipient ]
   ECDH(A_priv, C_pub)                   Sees ONLY:                                 ECDH(C_priv, A_pub)
   AES-256-GCM encrypts                  • 76-byte routing header                   Decrypts plaintext /
   chat, file, or voice                  • TTL: 5 -> 4                              file / voice audio
                                         • Opaque ciphertext                        Sends E2E ACK back
                                         ✗ NEVER delivered to B's UI
                                         ✗ Cryptographically impossible for B to decrypt
```

### Under the Hood: Custom Mesh & BLE Stack (`bitchat-android/`)

1. **Dual-Role BLE GATT Transport (`core/bluetooth/`)**
   - Every phone opens a custom GATT server (`RX`, `TX`, `CONTROL` characteristics) while scanning and connecting as a GATT client simultaneously.
   - **Link-layer reliability in both directions:** Central → Peripheral uses `WRITE_TYPE_DEFAULT`; Peripheral → Central uses **ATT Indications (`confirm = true`)** with explicit `txSubscribed` gating, GATT cache refresh on connect, MTU negotiation + inference, and automatic dual-role fallback if one role drops.
   - **Packet Fragmentation & Reassembly:** 4 KiB logical packets are fragmented into safe 180-byte ATT frames (`FrameFragmenter` / `FrameReassembler`) to avoid OEM long-write bugs across Samsung, Xiaomi, OnePlus, and Pixel devices.

2. **Controlled Flooding Multi-Hop Router (`core/mesh/MeshRouter.kt`)**
   - Binary 76-byte packet header (`"JB"` magic, version, `DATA`/`ACK`/`CONTROL`, TTL `0..8`, 128-bit `packetId`, `messageId`, `sourceId`, `destinationId`, sequence, payload length).
   - **Loop-free up to 5 hops (`INITIAL_TTL = 5`):** `DuplicateCache` records `packetId` *before* relaying and never bounces packets back to the ingress peer.
   - **Two-Way Multi-Hop Peer Discovery:** When Phone C joins via Middle Phone B, C broadcasts its profile + P-256 public key; Phone A receives it over 1 hop and automatically replies directly with `isReply = true` (rate-limited, loop-free), so both distant phones discover each other and exchange public keys before the first message is typed.
   - **Store-and-Forward + Auto-Recovery:** Messages sent while offline or during a brief BLE drop queue in Room SQLite and automatically flush (E2E-encrypted) the moment the peer reconnects.
   - **Queue Backpressure & Selective Chunk Recovery:** Large study notes and file transfers pace chunks against `ForwardingQueue` depth so the 64-frame router queue never overflows. If a packet drops or a device reconnects mid-transfer, an automatic stall watchdog (plus tap-to-retry) sends `FileChunkRequest(missingIndices)` and recovers only the missing chunks reliably.

3. **Real-Time Notifications & Deep Linking (`service/BitChatNotificationHelper.kt`)**
   - Dedicated high-importance Android notification channels for **Messages** (direct chats, private groups, group invites, broadcasts), **Campus Announcements**, and **Shared Study Notes** (both on arrival and once an attached file finishes saving offline).
   - Smart suppression skips redundant banners when you are already viewing that exact conversation in the foreground; tapping any notification deep-links straight into the corresponding chat or tab.

---

## Blind-Relay End-to-End Encryption

Private 1-to-1 chats, **private groups (`GroupSync`, group messages, and group attachments)**, file offers, file responses, file chunks, call signaling, and voice audio **never fall back to plaintext**:

- **Key Exchange:** Persistent per-device **ECDH P-256 (`secp256r1`)** keypair stored locally in DataStore (`DataStoreKeyPairStore`), paired with a canonical 128-bit `PeerId`.
- **Key Derivation:** Domain-separated SHA-256 KDF bound to both sorted Peer IDs (`jss-bitchat-e2ee-v1:<peerA>:<peerB> || sharedSecret`).
- **Authenticated Encryption:** **AES-256-GCM** (96-bit random IV, 128-bit auth tag) with Additional Authenticated Data (`senderPeerHex->recipientPeerHex`) to prevent tampering or spoofing.
- **Private Groups Over Multi-Hop:** Group invites, member updates, renames, and messages are encrypted pairwise per group member — non-member relay phones forward the packets blindly without seeing the group name, membership, or messages.
- **Chunk Sizing Engineered for E2EE:** Raw file chunks are capped at `1536` bytes so Base64 + JSON + AES-GCM + `EncryptedEnvelope` sits at ~3135 bytes — comfortably inside the 4020-byte BLE packet limit.
- **Zero-Key Safety:** If a recipient's public key hasn't synced yet, private messages wait securely in the outbox while requesting the peer's profile instead of leaking plaintext.

---

## Offline Bluetooth Voice Calling

Most offline mesh apps stop at text. **JSS BitChat lets you call nearby or multi-hop classmates over Bluetooth with zero network:**

- **4:1 Speech Compression (`ImaAdpcmCodec.kt`):** Captures 8 kHz mono 16-bit PCM via `AudioRecord` (`VOICE_COMMUNICATION`) in 200 ms frames (3200 bytes raw → **804 bytes ADPCM** with self-contained per-frame state headers).
- **Compact Binary E2EE Voice Frames (`VoiceFrameCodec.kt`):** Bypasses JSON and Base64 entirely — a 22-byte binary header (`0x56` `'V'` magic, call hash, sequence, sample count, 12-byte IV) + raw AES-256-GCM ciphertext = **~842 bytes per frame**, routed over unacknowledged multi-hop `PacketType.CONTROL` so stale audio never triggers retry stalls.
- **Real Phone-Call Experience (`VoiceCallScreen.kt` & `BleVoiceCallManager.kt`):**
  - Native ringtone + 30-second timeout + Accept / Decline full-screen call overlay.
  - Hardware `AcousticEchoCanceler` + `NoiseSuppressor` + Speaker/Earpiece toggle + Mute.
  - **Smart Voice Activity Detection (VAD)** suppresses silence frames automatically to cut BLE radio contention in half during two-way speech.
  - **Live Mode & Walkie-Talkie (Hold-to-Talk) Mode** toggleable mid-call for crowded or multi-hop environments.

---

## Battery-Aware Adaptive BLE Engine

Continuous low-latency Bluetooth scanning drains phones fast and triggers OEM battery killers (like Samsung Device Care). JSS BitChat dynamically adapts its radio profile:

| App State | BLE Advertising | BLE Scanning Duty Cycle | Connection Priority |
| :--- | :--- | :--- | :--- |
| **Foreground (searching)** | `BALANCED` / `TX_MEDIUM` | `SCAN_MODE_BALANCED` (10 s on / 8 s off) | `HIGH` during handshake → `BALANCED` |
| **Foreground (connected)** | `BALANCED` / `TX_MEDIUM` | `SCAN_MODE_LOW_POWER` (6 s on / 24 s off) | `BALANCED` (~30–50 ms interval) |
| **Background (standby)** | `LOW_POWER` / `TX_LOW` | `SCAN_MODE_LOW_POWER` (5 s on / 35 s off) | `BALANCED` (instant inbound delivery) |
| **Active Voice Call / File Transfer** | Active | Paused while streaming to connected peer | `HIGH` (11–15 ms low-latency boost) |

If Bluetooth is switched off, the app automatically triggers Android's native **"Turn on Bluetooth?"** dialog (`BluetoothAdapter.ACTION_REQUEST_ENABLE`), monitors `ACTION_STATE_CHANGED` live, and auto-resumes the mesh the instant Bluetooth comes back on.

---

## Project Architecture

```text
JSS-Bitchat/
├── bitchat-android/                      # Native Android Offline BLE Mesh App (Kotlin + Compose)
│   └── app/src/main/java/com/jss/bitchat/
│       ├── core/bluetooth/               # Dual-role GATT client/server, framing, duty-cycled BLE engine
│       ├── core/mesh/                    # Controlled flooding router, TTL, duplicate cache, ACK/retry
│       ├── core/protocol/                # 76-byte binary MeshPacket codec & typed MeshAppPayloads
│       ├── core/security/                # ECDH P-256 + SHA-256 KDF + AES-256-GCM (JSON & raw binary)
│       ├── core/voice/                   # IMA ADPCM codec, binary E2EE voice frames, AudioRecord/Track
│       ├── data/local/db/                # Room SQLite offline database (v4 with group members, zero dummy data)
│       ├── data/repository/              # BitChatRepository (messaging, E2EE groups, chunk recovery, sync, calling)
│       ├── service/                      # MeshForegroundService, MeshSessionController & BitChatNotificationHelper
│       └── ui/                           # Jetpack Compose UI (Messages, Groups, Bulletin, Notes, Files, Mesh, Call)
│   └── app/src/test/                     # 113 JVM unit + multi-hop simulated network + E2EE + voice tests
├── server.js / app.js / index.html       # Optional Web + PostgreSQL/PGlite companion campus server
└── database/ & db/                       # Relational schema, repository, and embedded Postgres support
```

---

## Build & Install the Android App

### Prerequisites
- **Android Studio** (or JDK 17 + Android SDK 34)
- **2 or 3 Android phones** running **Android 8.0+ (API 26+)** with Bluetooth LE support (3 phones to test multi-hop blind relaying!)

### Build Debug APK & Run All Unit Tests
```powershell
cd bitchat-android
.\gradlew.bat testDebugUnitTest assembleDebug
```

Install the generated APK on your Android phones:
```text
bitchat-android/app/build/outputs/apk/debug/app-debug.apk
```

### Quick 3-Phone Multi-Hop & Calling Test
1. Install the APK on **Phone A**, **Phone B**, and **Phone C**, turn on Airplane Mode (keeping only **Bluetooth ON**).
2. Complete the one-time profile setup on each phone and allow **Nearby Devices** (and **Microphone** when calling).
3. Place **Phone B** in the middle, with **Phone A** and **Phone C** out of direct range of each other (both connected to B).
4. Both A and C automatically discover each other over 1 hop and exchange P-256 public keys.
5. Send a direct chat, transfer a file, or tap the **Phone icon** to call C from A — watch B's **Mesh** telemetry log relay the packets while B's chat screen stays completely blind to the conversation.

---

## Optional: Run the Web + PostgreSQL Companion Server

```powershell
npm install
npm test

$env:USE_EMBEDDED_PG = "true"
npm start
```
Open `http://localhost:3000` (or bind `$env:HOST = "0.0.0.0"` on campus Wi-Fi).

---

## License

See [LICENSE](LICENSE).
