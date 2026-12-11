# JSS BitChat (Campus, Connected)

An offline-first Bluetooth Low Energy (BLE) mesh campus communication app for low-network regions, paired with a live Web + PostgreSQL campus server. Zero dummy data — users create real campus profiles, exchange real messages, broadcast real announcements, upload & open real study notes, and transfer real files peer-to-peer.

## Project Structure

1. **Android Offline BLE Mesh App (`bitchat-android/`)**
   - **BLE Mesh Engine (`core/bluetooth/`, `core/mesh/`, `core/protocol/`, `service/`)**: Dual-role BLE GATT client/server, framing & reassembly, multi-hop controlled flooding with TTL & duplicate cache, end-to-end ACKs with retries, store-and-forward outbox, and `MeshForegroundService`.
   - **On-Device Offline Database (`data/local/db/`, `data/repository/BitChatRepository.kt`)**: Room SQLite database (`version = 2`) with zero dummy data, first-launch profile onboarding, real BLE peer discovery, and Android `FileProvider` for opening received files/notes natively.
   - **Jetpack Compose UI (`ui/`)**: 5 tabs — **Messages**, **Bulletin (Announcements)**, **Notes**, **Files**, and **Mesh**.

2. **Web + PostgreSQL Campus App (repo root)**
   - **Frontend**: `index.html`, `styles.css`, `app.js` (real user registration, live Server-Sent Events sync across browsers/devices, real file upload/download, direct & group chat creation).
   - **Backend & Database**: `server.js`, `db/repository.js`, `database/schema.sql`, `database/seed.sql` (supports PostgreSQL 14+ and embedded PGlite via `USE_EMBEDDED_PG=true`).
   - **Deployment Configs**: `Dockerfile`, `render.yaml`.

---

## Running Locally

### Web + PostgreSQL App
```powershell
npm install
npm test

$env:USE_EMBEDDED_PG = "true"
npm start
```
Open `http://localhost:3000`. Open a second browser tab/incognito window to sign in as a second user and test live real-time chat, announcements, study note downloads, and file transfers.

### Android App
Open `bitchat-android/` in Android Studio (JDK 17, Android SDK 34) and run on Android 8.0+ (API 26+) phones, or install the built APK directly:
```powershell
cd bitchat-android
.\gradlew.bat testDebugUnitTest assembleDebug
```
APK output: `bitchat-android/app/build/outputs/apk/debug/app-debug.apk`

---

## Deployment Guide

### 1. Deploy the Android App (for students' phones)
- **Direct Campus Distribution (APK / GitHub Releases):**
  1. Generate a signing keystore once:
     ```powershell
     keytool -genkey -v -keystore bitchat-release.jks -keyalg RSA -keysize 2048 -validity 10000 -alias bitchat
     ```
  2. In Android Studio: **Build → Generate Signed App Bundle / APK → APK** (or **Android App Bundle `.aab`** for Google Play Store).
  3. Share the signed `.apk` on GitHub Releases or your campus portal so students can install it on Android 8.0+ phones (works completely offline over Bluetooth LE once installed).
- **Google Play Store:** Upload the signed `.aab` in Google Play Console → Internal / Closed Testing → Production.

### 2. Deploy the Web + PostgreSQL Companion Server
- **Option A — Render (Free, 1-click via `render.yaml`):**
  1. Push your branch to GitHub when ready.
  2. Go to https://render.com → **New → Blueprint** → connect your GitHub repo (`render.yaml` automatically provisions both the Node.js web service and a managed PostgreSQL database).
- **Option B — Docker / Campus Local Wi-Fi Server (works even with no internet!):**
  Run on any laptop/PC connected to campus Wi-Fi:
  ```powershell
  $env:USE_EMBEDDED_PG = "true"
  $env:HOST = "0.0.0.0"
  npm start
  ```
  Students on the same Wi-Fi/hotspot open `http://<YOUR-PC-LOCAL-IP>:3000` (find your IP with `ipconfig`).
