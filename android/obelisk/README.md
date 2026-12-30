# Obelisk — Android Companion

*The vessel that answers the obelisk's call.*

Obelisk is the Android half of a private, zero-cloud companion connecting your phone to your PC over your local network (home Wi-Fi, 5 GHz phone/laptop hotspot, or USB tethering — no internet required).

---

## Navigation & Features

Floating 4-tab bottom pill navigation (**Link · Share · Whispers · Rites**) with live status badge dots:

| Tab | What you get |
|---|---|
| **Link** | Interactive **Arcane Seal** (tap to bind/rebind, hold to sever, pulses on transfers), CameraX + ML Kit QR scanner, link telemetry, and 1-tap rebind via authenticated UDP discovery (`:53213`). |
| **Share** | Two-way multi-file sender/receiver over direct raw TCP (`:53212`) with live speed (`MB/s`), progress card, collapsible recent transfer history, inline text composer, and **From PC** clipboard copy. |
| **Whispers** | Per-app allowlist controlling which phone notifications forward to the PC. |
| **Rites** | Live permission checklist (Camera, Phone/Contacts, Notifications, Notification Access, All-Files Access). |

In addition, **ObeliskService** handles:
- **Hardware H.264 Screen Mirroring (`H264ScreenEncoder` + `ScreenCaptureManager`):** On-demand `MediaProjection` consent (no cast icon while idle), **⇄ Switch Source** without reconnecting, clean `onStop()` recovery when closing a shared app, zero-copy `MediaCodec` (`video/avc`) input `Surface` over raw TCP (`HD` 1600p/60fps/8 Mbps, `Auto` adaptive 6→1 Mbps, `Low` 960p/30fps/1.8 Mbps), live rotation reconfiguration, dynamic throttle (`600 kbps`) during active file transfers, and automatic JPEG fallback.
- **Clean Bidirectional Sever:** Stops the foreground service, removes persistent notifications, and clears the status-bar cast indicator whether severed from phone or PC.
- **Calling & Notifications:** Coalesced phone-state broadcasts with contact name lookup and `NotificationListenerService` forwarding.
- **File Manager Server:** Directory listing, thumbnails, and raw TCP `get_file` responses (legacy WebSocket chunking kept as fallback), with throttled async transfer notifications (`notifExecutor`) so Binder IPC never slows sockets down.

---

## Network & Ports

- **WebSocket control channel (`:53211`):** Auth, pairing, screen commands, notifications, calls, clipboard, directory listings, and TCP transfer negotiation.
- **Direct raw TCP (`:53212`):** File transfers (1 MB streaming buffers, native kernel TCP auto-tuning) and H.264 Annex-B screen stream (4-byte BE length-prefixed frames with SPS/PPS on first frame & keyframes), each authenticated with a one-time `transferId\n` handshake.
- **UDP discovery (`:53213`):** Broadcast probe containing `SHA-256(pairKey)` (never sends the raw key) so 1-tap rebind locates the PC automatically after switching networks or hotspots.

---

## Tech Stack

- Kotlin, `minSdk 26`, `targetSdk / compileSdk 35`, ViewBinding, Material Components
- OkHttp (WebSocket client)
- CameraX + ML Kit (QR scanning)
- Android `MediaCodec` (`video/avc` zero-copy `Surface` encoder) + `java.net.Socket` raw TCP
- Zero cloud relays, zero analytics, zero accounts

---

## Building

Open `android/obelisk/` in Android Studio and let Gradle sync, or build from the command line:

```bash
cd android/obelisk
./gradlew :app:assembleDebug
```
