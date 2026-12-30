# Obelisk

A private, zero-cloud phone companion system operating exclusively over your local network (home Wi-Fi, 5 GHz phone/laptop hotspot, or USB tethering — no internet required).

Obelisk connects your Android phone directly to your desktop PC via WebSocket (`:53211`), raw TCP (`:53212`), and authenticated UDP discovery (`:53213`). No cloud relays, no external servers, no tracking, and no user accounts are required.

---

## Architecture & Features

The project is split into two complementary halves:

### 1. [Desktop Client](desktop/obelisk/) (`desktop/obelisk/`)
Built with **Qt 6 / C++ / QML** and CMake (multi-tab chambers that can stay open side by side):
- **Pairing Sigil**: Hosts the local WebSocket server (`:53211`), raw TCP stream server (`:53212`), and authenticated UDP discovery responder (`:53213`). Rotates a QR pairing token every 20 seconds, remembers a trusted device for 1-tap rebind, and auto-refreshes the local IP every 3 seconds (preferring USB tether / Wi-Fi / Ethernet over VPN/virtual interfaces).
- **Screen Chamber**: Hardware-accelerated **H.264 60 fps** screen mirroring decoded via FFmpeg (`libavcodec` + `libswscale`, with automatic JPEG fallback if FFmpeg isn't built in). Includes **Auto / HD / Low** quality selector, file-transfer auto-throttle, **Switch Source** without reconnecting, live FPS readout, and edge-to-edge **Fullscreen** (`F11`, `Esc`, double-click) with an auto-hiding floating HUD.
- **Calling Chamber**: Live caller status (ringing, off-hook, idle) with contact name resolution and deduplicated call history.
- **Notifications Chamber**: Real-time notification feed with badge counters and native desktop popups (Linux D-Bus with missing-backend prompt + system tray fallback on Windows/macOS).
- **File Manager Chamber**: Browse device storage with a true masonry layout, thumbnails, image/text previews, and **zero-RAM direct raw TCP** file transfers both ways with live throughput (`MB/s`), multi-file batch progress, and floating transfer toast cards.
- **Clipboard Chamber**: Two-way clipboard sync with the phone.

### 2. [Android Companion](android/obelisk/) (`android/obelisk/`)
Built with **Kotlin**, Android SDK 35 (`minSdk 26`), and Gradle, organized into a 4-tab bottom pill nav (**Link · Share · Whispers · Rites**):
- **Link (Arcane Seal)**: Interactive hold-to-sever Arcane Seal, CameraX + ML Kit QR scanner, and 1-tap rebind powered by `SHA-256(pairKey)` UDP discovery (`LanDiscovery`).
- **Share**: Two-way file sender/receiver over direct raw TCP (`256 KB–1 MB` streaming with kernel TCP auto-tuning and throttled async notifications), multi-file batch progress with live speed, recent transfer history, and clipboard beaming.
- **Whispers**: Per-app allowlist controlling which phone notifications forward to the PC.
- **Rites**: Live permission dashboard for Camera, Phone/Contacts, Notifications, Notification Access, and All-Files Access.
- **Screen Streamer**: On-demand `MediaProjection` consent (only when mirroring starts) feeding a zero-copy `MediaCodec` H.264 input `Surface` (with automatic JPEG fallback), live rotation/resolution reconfiguration, adaptive bitrate (`Auto / HD / Low`), and dynamic throttle during active file transfers.

---

## Directory Structure

```text
obelisk/
├── android/
│   └── obelisk/               # Android companion app (Kotlin, Gradle)
│       ├── app/               # Application sources, manifest, and resources
│       ├── gradle/            # Gradle wrapper
│       └── build.gradle.kts   # Android build script
├── desktop/
│   └── obelisk/               # Desktop client (Qt 6, C++, QML, CMake)
│       ├── assets/            # Optional bundled fonts
│       ├── qml/               # QML UI views and chambers
│       ├── src/               # C++ backend, H.264 decoder, TCP/WS server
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
  - **Optional — FFmpeg (for H.264 60 fps mirroring; falls back to JPEG if omitted):**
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

### Building the Android Companion

1. Open `android/obelisk` in Android Studio, allow Gradle to sync, and run on your device.
2. Or build from CLI:
   ```bash
   cd android/obelisk
   ./gradlew :app:assembleDebug
   ```

---

## Pairing & Offline Travel

1. Launch **Obelisk** on your desktop — a rotating QR sigil appears.
2. Launch **Obelisk** on your phone, tap **Scan the Sigil**, and scan the QR code.
3. Once paired, subsequent connections use **1-tap Rebind** (UDP auto-discovery locates the PC automatically on home Wi-Fi, a **5 GHz** phone/laptop hotspot, or **USB Tethering** — no internet needed).
4. Screen-capture permission is requested **on demand** only when you press **Start Mirroring** (and **⇄ Switch Source** lets you swap between a single app and the entire screen without disconnecting).

---

## License

This project is licensed under the **GNU General Public License v3.0** (GPLv3). See the [LICENSE](LICENSE) file for the full license text.
