# JSS BitChat (Common — Campus, Connected)

An offline-first Bluetooth Low Energy (BLE) mesh campus communication platform for low-network regions. Students and faculty can exchange direct & group messages, broadcast campus announcements, share study notes, and transfer files peer-to-peer without internet connectivity.

## Unified Architecture

This repository integrates all three layers developed across the team branches (`shreya_frontend`, `DataBase-L`, `sanjay_changes`, and `develop`):

1. **Android Offline BLE Mesh App (`bitchat-android/`)**
   - **BLE Mesh Engine (`core/bluetooth/`, `core/mesh/`, `core/protocol/`, `service/`)**: Dual-role BLE GATT client/server, framing & reassembly, controlled multi-hop flooding with TTL & duplicate suppression, end-to-end ACKs with exponential backoff retries, broadcast delivery, and a foreground service (`MeshForegroundService`).
   - **Application Mesh Protocol (`core/protocol/MeshAppPayload.kt`)**: Compact JSON payloads over `MeshPacket` for peer profile sync, 1-to-1 & group chat messages, campus announcements, shared study notes, and chunked P2P file transfers (`FileOffer` / `FileResponse` / `FileChunk`).
   - **On-Device Offline Database (`data/local/db/`, `data/repository/BitChatRepository.kt`)**: Android Room SQLite database mirroring the relational schema from `database/schema.sql` (`users`, `conversations`, `messages`, `announcements`, `shared_notes`, `file_transfers`), persisted locally for 100% offline use.
   - **Jetpack Compose UI (`ui/`)**: Dark-green "Common — Campus, connected" Material 3 interface featuring 5 tabs — **Messages**, **Bulletin (Announcements)**, **Notes**, **Files**, and **Mesh** (BLE controls, permission flow, profile editor, live peer list, and mesh telemetry log).

2. **Web & PostgreSQL Campus Companion (repo root)**
   - **Web UI**: `index.html`, `styles.css`, `app.js`
   - **Node.js + Express REST API**: `server.js`, `db/repository.js`, `db/index.js`
   - **PostgreSQL Schema & Seed**: `database/schema.sql`, `database/seed.sql`, `database/docker-compose.yml`
   - Supports both standalone PostgreSQL and zero-install embedded PostgreSQL via PGlite (`USE_EMBEDDED_PG=true`).

## Running the Android App

1. Open the `bitchat-android/` folder in **Android Studio** (JDK 17, Android SDK 34).
2. Run unit & mesh simulation tests:
   ```powershell
   cd bitchat-android
   .\gradlew.bat testDebugUnitTest
   ```
3. Build and install the debug APK onto two Android phones (API 26+) to test live Bluetooth LE mesh discovery, chat, announcements, shared notes, and file transfer:
   ```powershell
   .\gradlew.bat assembleDebug
   ```

## Running the Web + PostgreSQL Companion Server

```powershell
npm install
npm test

# Run immediately with embedded PostgreSQL (no Docker required)
$env:USE_EMBEDDED_PG = "true"
npm start
```
Then open `http://localhost:3000`.
