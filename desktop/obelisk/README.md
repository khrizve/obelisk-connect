# Obelisk — Desktop Client (Qt 6 / C++ / QML)

The desktop half of **Obelisk** — a zero-cloud companion connecting your Android phone to your PC over your local network (home Wi-Fi, 5 GHz hotspot, or USB tethering).

## Chambers

All chambers open as independent tabs that can stay open side by side:

- **Pairing Sigil** (`QrPanel.qml`) — Rotating 20 s QR pairing token, trusted device management, and live link status.
- **Screen** (`ScreenTab.qml`) — Hardware H.264 60 fps mirroring decoded via FFmpeg (`H264Decoder`, automatic JPEG fallback), **Auto / HD / Low** quality selector, **⇄ Switch Source**, live FPS readout, and edge-to-edge **Fullscreen** (`F11`, `Esc`, double-click) with an auto-hiding HUD.
- **Calling** (`CallingTab.qml`) — Pulsing incoming-call banner and deduplicated call history (50-entry cap).
- **Notifications** (`NotificationsTab.qml`) — Live notification feed with native Linux D-Bus popups (plus missing-backend install prompt) and `QSystemTrayIcon` fallback on Windows/macOS.
- **File Manager** (`FileManagerTab.qml`) — Masonry directory browser, thumbnails, image/text previews, drag-and-drop multi-file uploads, and zero-RAM direct raw TCP streaming both ways.
- **Clipboard** (`ClipboardTab.qml`) — Two-way clipboard sync with the phone.

## Key Source Files

| File | Responsibility |
|---|---|
| `src/towerserver.{h,cpp}` | WebSocket server (`:53211`), raw TCP worker threads (`:53212`), UDP discovery responder (`:53213`), smart IP scoring & 3 s auto-refresh |
| `src/h264decoder.{h,cpp}` | Low-latency FFmpeg H.264 Annex-B decoder (`OBELISK_HAS_FFMPEG`, slice-threaded, 0-frame pipeline lag) |
| `src/frameimageprovider.{h,cpp}` | Bridges decoded `QImage` / JPEG frames to `image://frames/current` |
| `src/filemanagercontroller.{h,cpp}` | Directory navigation, previews/downloads straight from disk, upload queue, transfer card & toast state |
| `src/clipboardcontroller.{h,cpp}` | Two-way clipboard state and sync |
| `src/desktopnotifier.{h,cpp}` | Native Linux D-Bus notifications + cross-platform tray fallback |
| `src/qrcodeitem.{h,cpp}` | `libqrencode`-backed QR rendering |

## Building

Dependencies:
- Qt 6.4+ (`Core`, `Gui`, `Widgets`, `Qml`, `Quick`, `QuickControls2`, `WebSockets`, `Network`, optional `DBus` on Linux)
- CMake 3.21+ and a C++17 compiler
- `libqrencode` — `sudo apt install libqrencode-dev` (Debian/Ubuntu), `brew install qrencode` (macOS), or `vcpkg install libqrencode` (Windows)
- **Optional — FFmpeg (H.264 60 fps mirroring; JPEG fallback if absent):**
  - Debian/Ubuntu: `sudo apt install libavcodec-dev libswscale-dev libavutil-dev pkg-config`
  - macOS: `brew install ffmpeg`
  - Windows: `vcpkg install ffmpeg`

```bash
cmake -B build -DCMAKE_BUILD_TYPE=Release
cmake --build build -j$(nproc)
./build/obelisk
```

On Debian/Ubuntu, if the window opens blank with missing QML module errors at runtime, install:
```bash
sudo apt install qml6-module-qtqml qml6-module-qtqml-models \
  qml6-module-qtqml-workerscript qml6-module-qtquick \
  qml6-module-qtquick-controls qml6-module-qtquick-templates \
  qml6-module-qtquick-window qml6-module-qtquick-layouts qml6-module-qtcore
```

Note: end users running packaged builds do **not** need `-dev` headers — runtime libraries (`libavcodec`, `libswscale`, `libavutil`) are bundled (Windows/macOS/AppImage) or declared as package dependencies (`.deb`/`.rpm`).

### Fonts (optional)

Drop Cinzel/Manrope `.ttf` files into `assets/fonts/` (see `assets/fonts/README.md`) to bundle them; otherwise the app falls back to system fonts.
