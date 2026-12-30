# Obelisk

A private, zero-cloud phone companion connecting your Android phone directly to your desktop PC over your local network — home Wi-Fi, a **5 GHz** phone/laptop hotspot, or **USB tethering**. No internet, no cloud relays, no tracking, and no accounts required.

---

## Features

### Pairing & Offline Travel
- **Rotating QR Sigil**: Desktop displays a dynamic pairing QR code that rotates every 20 seconds with a fresh auth token.
- **Bound Sanctuary & Arcane Seal**: Once connected, Desktop transitions to a Bound Sanctuary hub with quick chamber shortcuts; Android features an interactive **Arcane Seal** (tap to bind/rebind, hold to sever, pulses on transfers).
- **1-Tap Rebind & Offline Auto-Discovery**: Remembers your trusted PC and locates it automatically via `SHA-256(pairKey)` authenticated UDP discovery (`:53213`) — never sends the raw key over the network. Works offline across home Wi-Fi, 5 GHz phone/laptop hotspots, and USB tethering without re-scanning.
- **Smart IP Auto-Refresh**: Desktop re-scores active IPv4 interfaces every 3 seconds, preferring USB tether, Wi-Fi, and Ethernet over VPN/virtual adapters (`tailscale0`, `docker0`, `virbr0`, `tun*`).
- **Clean Bidirectional Teardown**: Severing the link from either phone or PC cleanly stops the Android foreground service, removes the persistent notification, and clears the status-bar cast indicator.

### Screen Mirroring (60 fps Hardware H.264)
- **Zero-Copy H.264 Pipeline**: Android's `MediaProjection` feeds a hardware `MediaCodec` (`video/avc`) input `Surface` directly over raw TCP (`:53212`). Desktop decodes with FFmpeg (`libavcodec` + `libswscale`, slice-threaded for 0-frame pipeline lag), falling back to adaptive JPEG automatically if FFmpeg is absent.
- **Adaptive Quality (`Auto / HD / Low`)**:
  - **HD**: `1600 px @ 60 fps` (8 Mbps)
  - **Auto**: `1600 px @ 60 fps`, stepping bitrate `6 → 3.5 → 1.8 → 1.0 Mbps` on backpressure (JPEG fallback steps resolution/quality/fps too)
  - **Low**: `960 px @ 30 fps` (1.8 Mbps) — tuned for single-band 2.4 GHz Wi-Fi
- **Transfer Auto-Throttle**: Automatically drops mirroring bitrate (`600 kbps` H.264 / ~1 fps JPEG) while a file transfer is active so transfers keep full bandwidth.
- **On-Demand Consent & Switch Source**: Screen-capture permission is requested only when mirroring starts (no cast icon while idle). **⇄ Switch Source** lets you swap between a single app and the entire screen without disconnecting.
- **Edge-to-Edge Fullscreen & Live FPS**: Toggle via **⛶ Fullscreen**, `F11`, or double-click; exit with `Esc`. Includes an auto-hiding top-center floating HUD (**LIVE · XX FPS**, Switch Source, Stop, Exit) and automatic orientation resizing.

### Two-Way High-Speed File Transfer & File Manager
- **Direct Raw TCP Streaming (`:53212`)**: Dedicated worker threads stream raw chunks with native kernel TCP auto-tuning (no Base64 overhead, no WebSocket XOR masking, no full-file RAM buffering). Incoming pushes write straight to `.obeliskpart` in Downloads and rename atomically on completion.
- **Multi-File Batches & Live Speed**: Send or receive multiple files in either direction with live throughput (`MB/s` / `KB/s`), progress bars, floating Desktop completion toasts (**Open Downloads**), and throttled async Android notifications.
- **Drag-and-Drop & Masonry Browser**: Browse Android storage on Desktop in a true variable-height masonry grid with thumbnails, in-place image/text previews, OS default app opening, non-blocking Save-As dialogs, and drag-and-drop multi-file uploads.
- **Dedicated Share Tab (Android)**: Clean hero actions (**Send Files**, **Clipboard**), inline text composer, flat **From PC** strip with 1-tap copy, and a collapsible recent transfer list.

### Two-Way Clipboard Sync
- Sync text instantly between PC and phone via Desktop's **Clipboard** chamber and Android's **Share** tab.

### Calling & Notifications
- **Calling Chamber**: Coalesces duplicate Android phone-state broadcasts, resolves saved contact names, displays a pulsing ringing banner, and keeps a deduplicated 50-entry call history.
- **Whispers (Per-App Filter)**: Choose exactly which Android apps forward notifications to your PC.
- **Native Desktop Popups**: Linux D-Bus desktop notifications (with an interactive missing-backend install popup) plus `QSystemTrayIcon` fallback on Windows and macOS.

### Navigation
- **Desktop Multi-Tab Chambers**: Open Screen, Calling, Notifications, File Manager, and Clipboard side by side in a shared tab bar (middle-click to close).
- **Android 4-Tab Pill Nav**: Floating **Link · Share · Whispers · Rites** bottom bar with live connection, transfer, and missing-permission badge dots.

---

## Ports & Local Firewall

| Port | Protocol | Purpose |
|---|---|---|
| `53211` | TCP (WebSocket) | Auth, pairing, screen control, calls, notifications, clipboard, directory listings, TCP handshakes |
| `53212` | TCP (Raw) | High-speed file transfers (`PC ↔ Phone`, `get_file`) and H.264 Annex-B screen stream (each authenticated by one-time `transferId\n`) |
| `53213` | UDP (Broadcast) | Authenticated offline LAN/hotspot discovery (`SHA-256(pairKey)`) for 1-tap rebind |

---

## Directory Structure

```text
obelisk/
├── android/
│   └── obelisk/               # Android companion app (Kotlin, Gradle)
│       ├── app/               # Sources (call, capture, files, net, notif, qr, ui) & resources
│       ├── gradle/            # Gradle wrapper
│       └── build.gradle.kts   # Android build script
├── desktop/
│   └── obelisk/               # Desktop client (Qt 6, C++, QML, CMake)
│       ├── assets/            # Optional bundled fonts
│       ├── qml/               # QML chambers & Theme singleton
│       ├── src/               # C++ backend, H.264 decoder, TCP/WS server, notifier
│       └── CMakeLists.txt     # CMake build configuration
├── .gitignore                 # Root Git ignore rules
└── README.md                  # Project documentation
```

---

## Getting Started

### Prerequisites

- **Desktop**:
  - Qt 6.4+ (`Core`, `Gui`, `Widgets`, `Qml`, `Quick`, `QuickControls2`, `WebSockets`, `Network`, optional `DBus` on Linux)
  - CMake 3.21+ and a C++17 compiler
  - `libqrencode` (`sudo apt install libqrencode-dev` / `brew install qrencode` / `vcpkg install libqrencode`)
  - **Optional — FFmpeg (enables H.264 60 fps mirroring; automatically falls back to JPEG if omitted):**
    - Debian/Ubuntu: `sudo apt install libavcodec-dev libswscale-dev libavutil-dev pkg-config`
    - macOS: `brew install ffmpeg`
    - Windows: `vcpkg install ffmpeg`
- **Android**:
  - Android Studio or Gradle with Android SDK (API 35, `minSdk 26`)
  - Java 17+ (JDK 21 supported)

### Building the Desktop Client

```bash
cd desktop/obelisk
cmake -B build -DCMAKE_BUILD_TYPE=Release
cmake --build build -j$(nproc)
./build/obelisk
```

On Debian/Ubuntu, if the window opens blank due to missing runtime QML plugins:
```bash
sudo apt install qml6-module-qtqml qml6-module-qtqml-models \
  qml6-module-qtqml-workerscript qml6-module-qtquick \
  qml6-module-qtquick-controls qml6-module-qtquick-templates \
  qml6-module-qtquick-window qml6-module-qtquick-layouts qml6-module-qtcore
```

> End users running packaged builds do **not** need `-dev` headers — FFmpeg runtime libraries are bundled (Windows/macOS/AppImage) or declared as package dependencies (`.deb`/`.rpm`).

### Building the Android Companion

1. Open `android/obelisk/` in Android Studio, allow Gradle to sync, and install on your device.
2. Or build from the command line:
   ```bash
   cd android/obelisk
   ./gradlew :app:assembleDebug
   ```

---

## Pairing & Usage

1. Launch **Obelisk** on your PC — a rotating QR sigil appears.
2. Launch **Obelisk** on your phone, tap **Scan the Sigil**, and scan the QR code.
3. Subsequent connections are **1-tap Rebind** — even offline when travelling on a **5 GHz phone/laptop hotspot** or **USB Tethering** (2.4 GHz hotspots work too using **Low** or **Auto** mirroring mode).
4. Press **Start Mirroring** on Desktop to request screen-capture permission on demand; use **⇄ Switch Source** to change between a single app and the entire screen, and **⛶ Fullscreen** / `F11` / double-click for edge-to-edge viewing.

---

## License

This project is licensed under the **GNU General Public License v3.0** (GPLv3). See the [LICENSE](LICENSE) file for the full license text.
