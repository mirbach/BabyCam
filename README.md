<div align="center">

# 🌙 BabyCam

**A private baby monitor made from two Android phones.**
Live video and sound over your home Wi-Fi. No cloud, no account, no subscription.

[![Download APK](https://img.shields.io/github/v/release/mirbach/BabyCam?label=Download%20BabyCam.apk&style=for-the-badge&color=FFBE7A&labelColor=251F45)](https://github.com/mirbach/BabyCam/releases/latest/download/BabyCam.apk)

![Android 12+](https://img.shields.io/badge/Android-12%2B-3DDC84?logo=android&logoColor=white)
![Kotlin](https://img.shields.io/badge/Kotlin-Jetpack%20Compose-7F52FF?logo=kotlin&logoColor=white)
![WebRTC](https://img.shields.io/badge/WebRTC-LAN%20only-333333?logo=webrtc&logoColor=white)

</div>

---

Got an old phone in a drawer? Put it next to the cot as the **Camera**, and watch and listen on your own phone, the **Viewer**. Either phone can take either role. You pair them once by scanning a QR code; after that they find each other on their own.

Video and sound never leave your network. They go straight from one phone to the other, encrypted, and the phones refuse to talk to each other through anything but your local network.

## ✨ Features

- 📹 **Live video and sound**, with low latency over WebRTC
- 🔒 **LAN only and end-to-end encrypted.** No servers, no STUN/TURN, no internet needed (only for the daily update check)
- 📷 **One-time QR pairing.** After that, the viewer reconnects automatically
- 🌙 **Nightlight theme.** Dark, low-glare screens made for a dark nursery
- 🔋 **Camera battery level** shown on the viewer, coral when it drops to 20%
- 🔔 **Silent alerts** when the camera can't be reached or the picture freezes for 30 seconds, so they never wake the baby
- 👣 **Optional movement detection and clips.** Off until you switch it on in Settings. A silent notification on the viewer when the baby moves, and a clip recorded on the camera phone while there is movement, which you browse with thumbnails on the viewer, play straight from the camera, and download to the viewer's videos if you want to keep it
- 📴 **Works with the screen off** on both phones. The camera's notification stays on the lock screen, so it's always clear the camera is on
- 📶 **Works when your router has no internet**, even with mobile data switched on

## 📲 Install

1. On each phone, download **[BabyCam.apk](https://github.com/mirbach/BabyCam/releases/latest/download/BabyCam.apk)** from the [latest release](https://github.com/mirbach/BabyCam/releases/latest).
2. Open it and allow installing from your browser or file manager when Android asks.

You need two phones with **Android 12 or newer**.

## 👶 Using it

1. Put both phones on the **same Wi-Fi**. A hotspot from one of the phones works too.
2. On the phone next to the baby, tap **Use as Camera**, and allow camera, microphone and notifications. A QR code appears.
3. On your phone, tap **Use as Viewer → Pair camera** and scan the code. On the camera phone, check that both phones show the same 4-digit code and tap **Allow**. Video and sound start.
4. Next time, open **Use as Viewer** and tap the camera in the list. No scanning needed.

**Movement and recordings:** open **Settings** (the gear on the start screen, or on the viewer while watching). Switch on **Detect movement** for a silent notification on the viewer, and **Record clips** to record while there is movement. The **Recordings** tile on the start screen opens the camera's clips with a thumbnail, also when the camera phone is not in camera mode (BabyCam just needs to be open on it); tap one and it plays at once, streamed from the camera. **Download** in the player saves it to the viewer's videos (Movies/BabyCam).

> [!TIP]
> For a whole night, keep the camera phone plugged in, and tap **Allow running unrestricted** on the camera screen so battery saving doesn't stop the stream.

## 🔐 How it keeps things private

| | |
|---|---|
| **Media** | WebRTC (H.264/VP8 + Opus), encrypted with DTLS-SRTP |
| **LAN only** | No STUN/TURN servers. Every ICE candidate and address must be a private or link-local IP; cellular and VPN adapters are ignored, and the camera only accepts clients on its Wi-Fi, hotspot or Ethernet, with limits on unauthenticated connections. |
| **Pairing** | The QR code carries a 32-byte secret that only works while the code is on screen, for at most 3 minutes, and pairs one phone. The person at the camera must allow each new viewer after comparing a 4-digit code shown on both phones. |
| **Keys** | Every connection runs an ephemeral ECDH (P-256) key exchange, authenticated by the QR secret when pairing and by the stored key afterwards. The long-term key comes from that exchange, so a QR code seen later is useless, and each session key mixes in fresh ECDH, so a key stolen later can't decrypt recorded traffic. |
| **Signaling** | After login, every message is encrypted and authenticated with AES-256-GCM and numbered against replay. This ties the WebRTC fingerprints to the paired phones and blocks a man-in-the-middle on the LAN. Device names and keys are covered by the handshake signature. |
| **Key storage** | Pairing keys are encrypted at rest with an AES-GCM key held in the Android Keystore. |
| **Finding each other** | The camera announces itself over mDNS (`_babycam._tcp`), so other devices on your Wi-Fi can see that a BabyCam camera is running. The viewer tries the last known address first, then searches, and retries as soon as Wi-Fi returns. |
| **Recordings** | Off by default. Clips are written to the camera phone's app-private storage (not the gallery, not backed up) and reach a viewer only on request, over the same encrypted signaling channel, to paired viewers. While recording is on, the camera's lock-screen notification says so. Clips are deleted after 7 days, and the oldest ones once all clips take up 2 GB. |
| **Screens** | The pairing code, the live picture and recordings are kept out of screenshots, screen recordings and the recent-apps view. App data is excluded from backups and phone-to-phone transfer. |
| **Update check** | Once a day the app asks `api.github.com` for the latest release, with no account or device data. That's its only connection outside your network; it only accepts download links from this repository's releases. |
| **Verify the APK** | Each release lists the APK's SHA-256. The signing certificate's SHA-256 is always `85:1b:c1:b8:3a:83:82:31:ce:14:10:ee:d5:52:b5:a6:72:bd:2d:0d:cd:b5:1b:d4:5c:b6:e8:d5:f5:91:22:a0`; check it with `apksigner verify --print-certs BabyCam.apk`. |

## 🛠️ Build it yourself

```bash
git clone https://github.com/mirbach/BabyCam.git
cd BabyCam
./gradlew assembleDebug    # APK in app/build/outputs/apk/debug/
./gradlew test             # unit tests
```

Or open the folder in [Android Studio](https://developer.android.com/studio) (JDK 17+) and press **Run**.

<details>
<summary><b>Project layout</b></summary>

```
app/src/main/java/com/babycam/
  MainActivity.kt, BabyCamApp.kt   navigation + app init
  ui/        Home, Camera (QR + preview), Viewer list, Scan, Watch screens
  pairing/   QR payload, crypto, Keystore-backed pairing store, QR rendering
  net/       LAN checks, protocol, handshake, WebSocket server/client, mDNS discovery
  rtc/       WebRTC factory, camera streamer, viewer session
  service/   Camera and viewer foreground services, notifications, locks
```

</details>

## 🩺 Troubleshooting

| Message | What to do |
|---|---|
| **Camera not reachable** | Both phones must be on the same network. Guest and public Wi-Fi often isolate devices from each other. |
| **Video could not start** | The phones can talk, but the video path is blocked. Usually the same client isolation; try your main Wi-Fi or a phone hotspot. |
| **QR code is outdated** | Each code works for one pairing only. Scan the code the camera shows now. |
| **Camera does not know this phone** | The viewer was removed on the camera. Pair again. |
| **A VPN is on** | A VPN on either phone can block the phones from reaching each other. Turn it off, or allow local network access (LAN bypass) in the VPN app. |

---

<div align="center">
<sub>Made for sleepy parents. 💛</sub>
</div>
