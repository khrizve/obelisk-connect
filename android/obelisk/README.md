# Obelisk — Android Companion

*The vessel that answers the obelisk's call.*

Obelisk is the Android half of a private, zero-cloud companion system connecting your phone to your PC over your local network (home Wi-Fi, 5 GHz phone/laptop hotspot, or USB tethering — no internet required).

---

## Navigation & Features

4-tab floating bottom pill navigation (**Link · Share · Whispers · Rites**):

| Tab | What you get |
|---|---|
| **Link** | Interactive **Arcane Seal** (tap to bind/rebind, hold to sever), CameraX + ML Kit QR scanner, link telemetry, and 1-tap rebind via authenticated UDP discovery (`:53213`). |
| **Share** | Two-way multi-file sender/receiver over direct raw TCP (`:53212`) with live speed (`MB/s`), progress card, recent transfer list, and one-tap clipboard sync. |
| **Whispers** | Per-app allowlist controlling which phone notifications forward to the PC. |
| **Rites** | Live permission checklist (Camera, Phone/Contacts, Notifications, Notification Access, All-Files Access). |

In addition, **ObeliskService** handles:
- **Screen Mirroring:** On-demand `MediaProjection` consent (requested only when mirroring starts, with **Switch Source** support without disconnecting) feeding a zero-copy `MediaCodec` H.264 encoder over raw TCP (`Auto / HD / Low`, live rotation reconfiguration, transfer auto-throttle, automatic JPEG fallback).
- **Calling & Notifications:** Coalesced phone-state broadcasts with contact name lookup and `NotificationListenerService` forwarding.
- **File Manager Server:** Directory listing, thumbnails, and raw TCP `get_file` responses (legacy WebSocket chunking kept as fallback).

---

## Network & Ports

- **WebSocket control channel (`:53211`):** Auth, pairing, notifications, calls, clipboard, directory listings, and TCP transfer negotiation.
- **Direct raw TCP (`:53212`):** File transfers (kernel TCP auto-tuning, zero-RAM streaming on PC) and H.264 Annex-B screen stream, each authenticated with a one-time `transferId\n` handshake.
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
