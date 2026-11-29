# BabyCam

An Android baby monitor app that works only on your local network. One phone is the **Camera** and streams live video and sound. A second phone is the **Viewer**. Either phone can take either role. Pairing is done by scanning a QR code once. After that the phones find each other automatically.

## Build & run

1. Install [Android Studio](https://developer.android.com/studio) (a recent version with JDK 17+ bundled).
2. *File → Open* this folder and let Gradle sync. Accept any suggested AGP or Gradle upgrades.
3. Connect a phone with USB debugging enabled and press **Run**. Or build an APK with *Build → Build APK(s)*, or `./gradlew assembleDebug`, then install it on both phones.
4. Run the unit tests with `./gradlew test`.

The phones need **Android 12 (API 31)** or newer. The app targets API 36.

## Using it

1. Put both phones on the **same Wi-Fi network**. A hotspot from one of the phones also works.
2. On the phone next to the baby, tap **Use as Camera**. Grant camera, microphone and notification access. The screen shows a QR code.
3. On your phone, tap **Use as Viewer → Pair camera** and scan the code. Video and sound start.
4. Next time, open **Use as Viewer** and tap the camera in the list. No scanning is needed.

You can lock either phone and the stream keeps going: the camera keeps streaming and the viewer keeps playing sound. A notification with a **Stop** button stays visible while it runs. For long sessions, keep the camera phone plugged in. Also tap *Allow running unrestricted* on the camera screen so battery optimisation doesn't stop it. The viewer shows the camera phone's battery level in the top right corner of the live view; it turns coral at 20% or less.

## How it works

| Area | Implementation |
|---|---|
| Media | WebRTC (`io.getstream:stream-webrtc-android`): H.264/VP8 + Opus, encrypted with DTLS-SRTP |
| LAN only | No STUN/TURN servers, so only host candidates are used. Cellular and VPN adapters are ignored. Every ICE candidate and the QR address must be a private or link-local IP. The signaling server rejects non-LAN clients. |
| Signaling | WebSocket server on the camera (Java-WebSocket), port 47820 by default |
| Pairing | The QR code holds `{camera id, name, ip, port, 32-byte one-time secret}`. The phones run a mutual HMAC challenge/response, so the secret never goes over the network. Both phones then derive a long-term key with HKDF. The camera rotates the secret after each pairing. |
| Reconnect | The camera advertises `_babycam._tcp` over mDNS (NSD) and re-announces it when its network changes. The viewer tries the last known address (or the QR address) first, then looks the camera up with NSD. It retries at once when Wi-Fi comes back. |
| Wi-Fi without internet | The viewer opens its signaling connection on the Wi-Fi network itself, so it still works when the router has no internet and Android prefers mobile data. |
| Alerts | If the viewer cannot reach the camera, or the picture freezes, for 30 seconds, it posts a sounding "Monitor alerts" notification. The camera also tells the viewer when its camera or microphone is taken by another app or a call. |
| Integrity | Every signaling message after authentication is HMAC-signed and has a sequence number. This ties the WebRTC DTLS fingerprints to the paired devices and blocks a man-in-the-middle on the LAN. |
| Key storage | Pairing keys are encrypted at rest with an AES-GCM key held in the Android Keystore. |
| Background | Foreground services: `camera|microphone` on the camera phone, `mediaPlayback` on the viewer. Both hold a wake lock and a Wi-Fi lock. |

## Project layout

```
app/src/main/java/com/babycam/
  MainActivity.kt, BabyCamApp.kt   navigation + app init
  ui/        Home, Camera (QR + preview), Viewer list, Scan, Watch screens
  pairing/   QR payload, crypto, Keystore-backed pairing store, QR rendering
  net/       LAN checks, protocol, handshake, WebSocket server/client, NSD discovery
  rtc/       WebRTC factory, camera streamer, viewer session
  service/   CameraStreamService, ViewerService, notifications/locks
```

## Troubleshooting

- **"Video could not start"**: signaling works but the video connection does not. The network probably blocks devices from talking to each other directly (common on guest Wi-Fi).
- **"Camera not reachable"**: the phones must be on the same network. Some guest or public Wi-Fi networks isolate clients from each other, which blocks the connection.
- **"QR code is outdated"**: each code works for one pairing only. Scan the code the camera is showing now.
- **"Camera does not know this phone"**: the viewer was unpaired on the camera. Pair again.
