<div align="center">

# ADON

**View and control your Android phone from any web browser on your local network — with low-latency H.264 video and real-time touch.**

No root · No ADB · No desktop app · No cloud · ~1.4 MB APK

[![Platform](https://img.shields.io/badge/platform-Android%207.0%2B-3DDC84?logo=android&logoColor=white)](#requirements)
[![Kotlin](https://img.shields.io/badge/Kotlin-100%25-7F52FF?logo=kotlin&logoColor=white)](app/src/main/java/com/altomedia/adon)
[![License: MIT](https://img.shields.io/badge/license-MIT-blue.svg)](LICENSE)
[![Release](https://img.shields.io/github/v/release/kdsmedia/ADON?include_prereleases)](https://github.com/kdsmedia/ADON/releases)
[![Donate](https://img.shields.io/badge/Donate-PayPal-00457C?logo=paypal&logoColor=white)](https://paypal.me/vudinhviet)

</div>

> 🌐 **Bahasa Indonesia:** [README.md](README.md)

---

## Table of contents

- [Overview](#overview)
- [Features](#features)
- [How it works](#how-it-works)
- [Requirements](#requirements)
- [Installation](#installation)
- [Usage](#usage)
- [Permissions](#permissions)
- [Performance & latency](#performance--latency)
- [Building from source](#building-from-source)
- [Project structure](#project-structure)
- [WebSocket protocol](#websocket-protocol)
- [Security](#security)
- [Troubleshooting](#troubleshooting)
- [Contributing](#contributing)
- [Support the project](#support-the-project)
- [License](#license)

## Overview

ADON turns your phone into a small web server. Open the address shown in the app from a
browser on the same network, enter the PIN, and you get a live view of the screen you can click,
drag, scroll and type into, plus hardware keys (power, volume, Back / Home / Recents) and detailed
device information.

Everything runs on the phone itself: a hand-written HTTP + WebSocket server with no third-party
libraries, an Accessibility Service for input, and MediaProjection + the hardware video encoder for
the screen stream.

## Features

| | |
|---|---|
| 🎥 **Live screen** | H.264 hardware-encoded video, up to 60 fps, adaptive quality (Auto / Low / Medium / High) |
| 👆 **Real-time touch** | Finger follows the mouse while dragging (Android 8+); tap, long-press, swipe, mouse-wheel scroll, right-click = Back |
| ⌨️ **Keyboard** | Type on your computer keyboard straight into the focused field on the phone; Backspace, Enter, paste |
| 🔘 **Hardware keys** | Power (tap = screen off / wake, hold = power menu), volume ± (hold to repeat), Back / Home / Recents |
| 📸 **Screenshot** | Full-resolution capture (Android 11+) or the current video frame |
| 📊 **Device info** | Model, Android version, battery, RAM, storage, volume, IP, uptime, stream statistics |
| 🔒 **Secure by default** | 6-digit PIN, LAN only, optional HTTPS with a per-device key in the Android Keystore |
| 🪶 **Lightweight** | ~0 % CPU while idle, nothing captured when nobody is watching, ~6 KB gzipped web UI |

## How it works

```
 Phone                                                      Browser
┌──────────────────────────────────────────────┐          ┌──────────────────────────┐
│ MediaProjection → VirtualDisplay              │          │                          │
│        → MediaCodec H.264 (hardware, surface) │  binary  │ WebCodecs (HTTPS)        │
│        → SPS rewrite (no frame reordering)    │ ───────► │   or MSE + fMP4 muxer    │
│        → per-viewer queue (drops stale frames)│    WS    │ → <canvas>/<video>       │
│                                               │          │                          │
│ AccessibilityService                          │   text   │ pointer / keyboard events│
│   dispatchGesture (continued strokes),        │ ◄─────── │ "d:x,y" "m:x,y" "a:home" │
│   global actions, ACTION_SET_TEXT             │    WS    │                          │
└──────────────────────────────────────────────┘          └──────────────────────────┘
```

## Requirements

| | Minimum | Notes |
|---|---|---|
| Android | **7.0** (API 24) | Real-time drag requires 8.0+, full-resolution screenshots require 11+ |
| Browser | Any modern Chrome, Edge, Firefox or Safari | Chromium-based browsers give the lowest latency (WebCodecs) |
| Network | Phone and computer on the same LAN / hotspot, or USB via `adb forward` | |

## Installation

1. Download `ADON-x.y.z.apk` from [Releases](https://github.com/kdsmedia/ADON/releases)
   (or [build it yourself](#building-from-source)).
2. Install it (allow installing from unknown sources if asked).
3. Open **ADON** and grant the permissions listed under **Permissions** in the app.

> Ready-built binaries are in [`ALTOMEDIA/`](ALTOMEDIA): `ADON-1.8.7-release.apk`, `ADON-1.8.7-release.aab`, `ADON-1.8.7-debug.apk` and `SHA256SUMS.txt`.

## Accounts and the admin panel

The app uses **Google sign-in (Firebase Auth)**. Everybody signs in through the same form, but only
the admin account gets the control panel:

- **Admin:** `appsidhanie@gmail.com` → control panel plus the list of every user.
- **Other accounts:** they only see their own device information. The web server is **not**
  started for a non-admin account, so the panel cannot be reached from a regular account.

The user list comes from the Firestore collection `users` (one document per account: email, name,
device model, Android version, online flag and last-seen time). The admin can pick a user and
**Block/Unblock** or **Delete** it. A blocked account stops its own web server automatically.

### One-time setup for the project owner

1. **Register the app's SHA-1** in Firebase Console → *Project settings* → *Your apps* →
   `com.altomedia.adon` → *Add fingerprint*:
   `FF:16:8B:6B:DD:CE:EA:3A:6C:D8:44:3A:35:B4:2F:DE:5D:F9:19:A9`
   Without it, Google sign-in fails with `DEVELOPER_ERROR` (status 10).
2. **Enable Firestore** (native mode) in project `cineprompt-8a29c`.
3. **Deploy the security rules**: `firebase deploy --only firestore:rules` using
   [`firestore.rules`](firestore.rules). Those rules — not just the app code — enforce that only
   the admin can read other users.
4. After adding the SHA-1, download `google-services.json` again and replace
   [`app/google-services.json`](app/google-services.json).

> The web page (the panel opened in a browser) is still protected by the PIN. The account gate
> lives in the app: the server only runs while the device is signed in as the admin. Google
> sign-in cannot be added to the web page because Google only accepts HTTPS domains as origins,
> not `http://LAN-IP`.

## Panel bridge (admin.html)

The app and the web panel share **one Firebase project: `adon-app-5c5c6`**, so the Google account
uid is identical on both sides. Every device publishes itself to
`phoneset/users/<uid>/devices/<deviceId>/` — the layout `admin.html` reads.

| Node | Contents |
|---|---|
| `info` | model, brand, Android, battery, IP, port, `lastSeen` (every 30 s) |
| `contacts` / `sms` / `calls` | contacts, per-thread SMS, call log |
| `gallery` / `files/<folder>` | device media and files (URL appears after an upload) |
| `location` | lat, lng, accuracy, timestamp |
| `screenshots` / `camera_results` | screenshot and camera captures |
| `commands/<id>` | panel commands; the device writes `status: done` plus `result` |

Handled commands: `backup`, `screen` (on/off/lock/screenshot), `ringtone`, `ring_mode`,
`get_location`, `lock_app`, `send_sms`, `add/update/delete_contact`, `delete_sms`, `delete_call`,
`sync_files`, `request_file`, `delete_file`, `upload_gallery`, `delete_gallery`,
`camera` (front/back photo **and video**), `wipe`.

A clip is 10 seconds long, includes audio when the microphone permission is granted, and is
published as a media link and listed in both `camera_results` and `gallery` so the panel can play it with
a real video player. One recording at a time.

How media reaches the panel: photos are shrunk and sent as a **data URL** (5 MB cap), while videos
and larger files are sliced into 256 KB packets under `media/<id>` (200 MB cap). The panel writes
those slices straight into the file the operator picks (Chrome/Edge file picker, one slice at a time,
so a 200 MB clip never has to sit in RAM) and falls back to a Blob elsewhere. **Nothing downloads by
itself**: a large file is only fetched after the operator presses **Unduh**, because a download
started from a timer cannot open the save dialog and the whole clip would land in RAM. Preview is not
loaded automatically above 8 MB either — there is a "Muat pratinjau" button (60 MB cap). Without the
save dialog a file over 60 MB is refused with a clear message instead of exhausting memory.

**No IP links at all.** The app never builds an `http://<ip>:<port>/media` link, never stores one in
`url`, and the panel refuses to open one if it finds it in older data (the item counts as unavailable
and is re-requested from the device). If a file is past 200 MB or the database refuses the write, the
device records the reason in `note` (for example `File 240 MB melebihi batas panel 200 MB`) and the
panel shows that message.

Not supported yet: `wipe` on a device that is not the device owner.

### One-time setup

> **Single source of truth:** the Firebase project lives in `Firebase.kt` (app) and `admin.html`
> (panel). `app/google-services.json` is kept as a reference, and the `FirebaseConfigTest` unit
> test **fails** if the two disagree, so they cannot drift apart unnoticed.

1. Firebase Console project `adon-app-5c5c6`: enable **Google** sign-in, **Realtime Database**,
   **Firestore**. Storage is not used because it now requires billing.
2. Paste the rules into the matching Rules tab. Each file holds nothing but the rules, so copying
   the whole file is safe:
   - Realtime Database -> [RULES.txt](RULES.txt)
   - Firestore -> [rules/firestore.rules](rules/firestore.rules)

   Storage is not needed. Previews and downloads travel through Realtime Database as data URLs
   (photos are shrunk first, 5 MB per file at most), and APKs from the panel use the same path, so
   every feature works on the free plan without a credit card.
3. If the API key is restricted per package, add `com.altomedia.adon` plus the release SHA-1
   `FF:16:8B:6B:DD:CE:EA:3A:6C:D8:44:3A:35:B4:2F:DE:5D:F9:19:A9`.
4. In the app: sign in with Google. The Android permission dialogs (contacts, calls, location,
   camera, microphone, notifications, media) appear **once per app version**; after an answer the
   app never asks again, and a granted permission stays granted. Opening the app never shows a
   permission dialog. If something was denied, the **Give** button on the *Permissions* card opens
   the app settings so it can be enabled by hand. The **Panel** row in
   the device list shows `connected` once the bridge is running.

### Full control (files, apps, browser)

The device asks for **All files access** so the panel can manage photos, videos, MP3, PDF, TXT and
everything else, not just the app sandbox. It is not an automatic dialog; the **Give** button on
the *Permissions* card opens the system screen that grants it once.

File commands the device runs: `sync_files` (list a folder), `request_file` (publish a media link and
write the URL back to `files/.../url`), `delete_file`, `mkdir`, `rename_file`, `write_file`,
`read_file`, `save_file` (pull a URL onto the phone), `install_apk`, `uninstall_apk`.

Installed apps are published to `apps` (package, label, system) and power `open_app` (Chrome
included) and `uninstall_apk`. `open_url` opens a URL in Chrome on the phone.

**Important:** `admin.html` has no buttons for create folder, rename, edit, upload, install APK,
app list or browser. To make these usable today I added a separate page **`kelola.html`** (a new
file, `admin.html` is untouched) that uses the same Google login and database. Open `kelola.html`
in the same browser as the panel.

A full sync runs automatically **every 5 minutes** (contacts, SMS, calls, gallery, files, location,
app list, device info), and device info every 30 seconds.

## App screens

- **Login page**: only the app icon, the name **ADON**, and the official Google button. Nothing
  else is printed there; failures show up as a toast instead of on-page text.
- **After sign-in**: the app opens **Arena ADON**, ten mini-games written in native Kotlin (no
  WebView). There is no ⚙ button — a player only sees the games; admins open the panel settings
  from the long-press menu.
- **Permissions are asked once**: the usual permissions (contacts, calls, location, camera,
  microphone, notifications, media) are requested one time per app version through the Android
  dialog and never reappear after an answer; a granted permission stays granted. Screen-capture
  consent is **never** opened automatically when the app runs — only when you tap **Start now** in
  the panel, the *Allow screen capture* notification, or the **Screen capture** switch. Permissions
  that Android only grants from a system screen (all files, accessibility, notification access)
  are buttons on the *Permissions* card; the game runs without them.
- **Ten native games**: Memory Match, Light Sequence, Quick Math, Slide the Numbers, Word Builder,
  Tap 1-16, Colour Trap, Catch the Squirrel, Rock-Paper-Scissors, and Logic Series. All of them use
  real Android views (TextView, GridLayout, framework animations) and need no network.
- **Player progress**: XP, coins, level, rank (from Pemula Ceria to Grandmaster Legenda), daily
  streak, four quests, and a personal record per game. Everything is stored in
  `SharedPreferences` (`arena_profile`) and survives an app restart.
- **Bottom navigation**: a fixed bar with **Beranda, Poin, Bonus, Peringkat, Profil**; its height
  includes the phone navigation area so nothing hides behind it.
- **Hidden menu**: long-press the arena title to open **Keluar akun**. Admin accounts also see
  **Buka pengaturan** there, and the back button returns straight to the arena.
- **App icon**: a cute robot head — glowing blue eyes, pink cheeks, yellow antenna — on a purple
  gradient, with adaptive and monochrome variants for Android 13 themed icons.
- **Entirely inside the APK**: the arena never calls the network. `index.html` at the repository
  root is the browser version of the game; `app/src/main/assets/index.html` is the remote-control
  page `WebServer` serves when you open `http://<ip>:<port>` on the LAN.

## Usage

1. In the app, check that the status says **Ready**, then note the address and PIN, e.g.
   `http://192.168.1.17:8080` and `305734`.
2. Open the address in a browser on the same network and enter the PIN.
3. When the panel asks for video, tap **Start now** in the panel (or the *Allow screen capture*
   notification on the phone) to approve screen capture; the app never opens that dialog itself.
4. For the lowest latency, click **Switch to low-latency mode (HTTPS)** on the web page
   (port `8081`) and accept the self-signed certificate once.

**Over USB** (no Wi-Fi needed):

```bash
adb forward tcp:8080 tcp:8080
# then open http://localhost:8080 — localhost is a secure context, so WebCodecs is used
```

### Controls

| Action | How |
|---|---|
| Tap / long-press / drag | Click / hold / drag on the screen |
| Scroll | Mouse wheel over the screen |
| Back | Right-click on the screen, `Esc`, or the ◀ button |
| Type text | Tap a text field on the phone, then just type; paste with `Ctrl+V` |
| Screen off / wake | Tap the power button |
| Power menu | Hold the power button for 0.6 s |
| Volume | Click or hold the volume buttons |

## Background & notifications

The app stays alive through the **accessibility service** Android hosts, so it needs neither a
notification nor an open UI:

- The panel bridge, local web server, commands, camera, location, SMS and file uploads keep
  working when the app is closed, swiped from recents, or after the phone reboots.
- `AdonApp` installs an `AuthStateListener`, so when Android restarts the process the bridge
  reconnects on its own without opening the app.
- `android:stopWithTask="false"` on both services means "remove from recents" stops nothing.

The only notification that can appear is **screen streaming (MediaProjection)**. Android requires
a foreground service for screen projection to show a notification, and there is no supported way
to hide it. It is made as quiet as possible: `IMPORTANCE_MIN` channel, no sound, no vibration, no
badge, hidden on the lock screen, no timestamp. With screen streaming off the app shows **no
notification at all**.

## Permissions

| Permission | Why | Required |
|---|---|---|
| Accessibility service | Inject touches, keys and text; global actions (Back, Home, …) | ✅ |
| Screen capture (MediaProjection) | Video stream of the screen | ✅ (only through **Start now** in the panel, the *Allow screen capture* notification, or the **Screen capture** switch; never automatic on launch) |
| Screen lock (device admin) | Turn the screen off from the web on **Android < 9** only | Optional |
| Unrestricted battery | Keep the service alive in the background | Recommended |
| Notifications | Only while screen streaming is on (Android requirement) | Automatic |
| Internet / Wi-Fi state | Local web server and showing the LAN address | ✅ |
| **SMS access** | Shows incoming messages in the panel | Never blocks the app |

### SMS access on Android 10 and later

Since Android 10 the system **refuses** `READ_SMS`/`SEND_SMS` to any app that is not the default
SMS handler — no dialog appears, so the permission cannot be forced. ADON therefore no longer
treats SMS as a blocking permission (the old dialog could reappear forever and lock the app) and
uses whichever of these three routes the device allows:

| Route | What it enables | How to turn it on |
|---|---|---|
| **Notification access** (used automatically) | Incoming messages reach the panel with sender and body | Settings → Notification access → ADON |
| **Default SMS app** | Inbox history, sending and deleting | Settings → Default apps → SMS → ADON |
| **ADB** (once, from a computer) | Same as above without changing the default SMS app | `adb shell pm grant com.altomedia.adon android.permission.READ_SMS` then `... SEND_SMS` |

The **SMS access** button in the app's Permissions card shows the current state (`Full`,
`Notifications` or `Set up`) and opens either route.

When the send permission is missing, `send_sms` from the panel still works: the app opens the
messaging app with the number and text filled in, so the user only taps send. Messages that cannot
be read from the inbox are still captured from notifications, so the panel is never empty.

After signing in with Google the app talks to Firebase (project `adon-app-5c5c6`) to power the
panel bridge; without a session it sends nothing. The local web page loads only the Roboto font
and Material Symbols icons from Google Fonts — offline the icons fall back to text.

## Performance & latency

Measured on a Samsung Galaxy J7 Prime (Exynos 7870, Android 8.1) over Wi-Fi:

| Stage | Time |
|---|---|
| On-phone encode (480p / 720p) | ~20 ms / ~31 ms |
| Network round trip | 3–9 ms |
| Browser decode → display | ~1 ms |
| Bandwidth, static screen | ≈ 0–2 KB/s |
| Bandwidth, scrolling (480p60) | ≈ 100–250 KB/s |

Key techniques:

- **Zero-copy capture**: the virtual display renders directly into the encoder's input surface.
- **SPS rewrite**: the encoder's SPS is patched to declare `max_num_reorder_frames = 0`, so
  decoders output every frame immediately instead of buffering ~10 frames (~250 ms).
- **Live-edge playback**: 1 ms sample durations in MSE and `optimizeForLatency` in WebCodecs.
- **Backpressure**: each viewer has its own send queue; when it backs up, P-frames are dropped
  until the next keyframe, so latency never accumulates.
- **Idle cost**: the encoder is torn down when nobody watches; blocking I/O keeps the server at ~0 % CPU.

## Building from source

**Prerequisites:** Android Studio (or JDK 17+) and Android SDK Platform 37.

```bash
git clone https://github.com/kdsmedia/ADON.git
cd ADON
./gradlew assembleRelease        # Windows: gradlew.bat assembleRelease
```

The APK is written to `app/build/outputs/apk/release/app-release.apk`.

> The release build type is signed with the debug key so it installs straight away.
> Configure your own `signingConfig` before publishing to a store.

### Signing

The release keystore and its passwords live in `ALTOMEDIA/` (`ALTOMEDIA.jks` +
`keystore.properties`, alias `kdsmedia`, valid until 2054). Release builds pick them up
automatically:

```properties
storeFile=ALTOMEDIA/ALTOMEDIA.jks
storePassword=<keystore password>
keyAlias=kdsmedia
keyPassword=<key password>
```

Without it the release build falls back to the debug key so it still installs.

### Automatic release (OTA)

The version number comes from `version.properties`. Every push to `main` that touches app code
runs `.github/workflows/ota.yml`: it bumps the version, runs `testDebugUnitTest` + `lintDebug` +
`assembleRelease`, signs the APK, copies it into `ALTOMEDIA/`, then refreshes and commits
`update.json` and `SHA256SUMS.txt`. Phones poll that manifest every 15 minutes and download the
build themselves — there is no publish button for an admin to press. Installation still needs the
one "Install" tap Android requires, unless the phone is a device owner.

### Tests

```bash
./gradlew testDebugUnitTest    # JVM unit tests, no device or emulator needed
./gradlew lintDebug            # Android Lint
```

The suite drives the real protocol over a local socket and checks the parts that are easy to
break silently:

- `WebServerTest` — HTTP page (gzip and plain), 404s, PIN rejection, the RFC 6455 accept-key
  vector, masked / 16-bit-length / fragmented client frames, ping-pong, the close handshake,
  1009 on oversized messages, and the length encoding of server frames.
- `SpsFixTest` — builds SPS bitstreams and parses the rewritten ones back: the bitstream
  restriction is added, existing VUI fields survive, and malformed input is returned unchanged.
- `DeviceInfoTest` — JSON encoding, including the escapes that would otherwise corrupt a message.

## Project structure

```
app/src/main/
├── java/com/altomedia/adon/
│   ├── MainActivity.kt        # Minimal Material 3 UI: status, address/PIN, permissions, device info
│   ├── GameScreen.kt          # Native arena: hub, Poin/Bonus/Peringkat/Profil tabs, navigation
│   ├── GamesBoard.kt          # Board games: Memory, Slide the Numbers, Word Builder, Tap 1-16, Sequence
│   ├── GamesFast.kt           # Timed games: Quick Math, Colour Trap, Catch the Squirrel, RPS, Logic Series
│   ├── MiniGame.kt            # Game base class: page, stat chips, reward, result dialog
│   ├── GameStore.kt           # XP, coins, level, rank, daily streak, quests, personal records
│   ├── Arena.kt               # Arena colours, type scale and view helpers
│   ├── RemoteService.kt       # AccessibilityService: command handling, real-time gestures, JPEG fallback
│   ├── CaptureService.kt      # MediaProjection → hardware H.264 encoder (foreground service)
│   ├── ProjectionActivity.kt  # Transparent activity that requests screen-capture consent
│   ├── WebServer.kt           # HTTP + WebSocket server (RFC 6455), per-viewer video queues
│   ├── SpsFix.kt              # H.264 SPS rewriter (adds VUI bitstream_restriction)
│   ├── Tls.kt                 # Self-signed TLS identity in the Android Keystore
│   ├── DeviceInfo.kt          # Device information + tiny JSON encoder
│   ├── AdminReceiver.kt       # Device admin (screen lock on Android < 9)
│   └── Prefs.kt               # Port, PIN, LAN addresses
├── assets/index.html          # Remote-control web client served by WebServer on the LAN
└── res/                       # Layouts, themes, accessibility & device-admin configs

app/src/test/java/com/altomedia/adon/   # JVM unit tests (protocol, SPS rewriter, JSON, arena rules)
```

## WebSocket protocol

Endpoint: `ws://<phone>:<port>/ws?k=<PIN>` (or `wss://<phone>:<port+1>/ws?k=<PIN>`).

**Client → phone** (text):

| Command | Meaning |
|---|---|
| `V:width,kbps,fps` | Start / adjust the video stream (`width` 0 = stop) |
| `d:x,y` · `m:x,y` · `u:x,y` | Finger down / move / up (coordinates 0–10000 of the screen) |
| `t:x,y` · `l:x,y` · `s:x1,y1,x2,y2,ms` | Tap · long-press · swipe |
| `a:back\|home\|recents\|notif\|qs\|power\|lock\|shot` | Global action |
| `P` | Power key: screen off / wake |
| `v:up\|down\|mute` | Media volume |
| `x:text` · `b` · `X` · `e` | Type · backspace · clear field · Enter |
| `c` | Full-resolution screenshot (Android 11+) |
| `i` · `p` | Device info · ping |

**Phone → client:** text messages are JSON (`{"t":"info",…}`, `{"t":"err","m":…}`).
Binary messages start with a type byte:

| Byte | Payload |
|---|---|
| `3` | H.264 config: `[width:u16][height:u16][SPS+PPS, Annex-B]` |
| `4` | H.264 access unit: `[keyframe:u8][Annex-B data]` |
| `1` | JPEG live frame (fallback without screen-capture permission) |
| `2` | JPEG full-resolution screenshot |

## Security

- Access requires the 6-digit PIN (regenerate it anytime in the app).
- The server listens on the local network only, and only while the Accessibility Service is on
  and **Web server** is enabled.
- Plain `http` traffic is **not encrypted**. Use the HTTPS port or USB (`adb forward`) on networks you don't fully trust.
- The HTTPS certificate is self-signed. Its private key is generated on the device and never
  leaves the Android Keystore.
- Never expose the port to the internet (no port forwarding on your router).

## Troubleshooting

| Problem | Fix |
|---|---|
| Status shows **Inactive** | Enable ADON in *Settings › Accessibility* (on some phones: *Installed apps*). |
| Black screen in the browser | Tap **Start now** in the panel or the *Allow screen capture* notification and approve the dialog on the phone, or toggle **Screen capture**. |
| "Port busy" | Change the port in the app (1024–65535). |
| Page doesn't load | Phone and computer must be on the same network. Some routers isolate Wi-Fi clients ("AP isolation"). |
| Service stops after a while | Allow **Unrestricted battery** and lock the app in Recents (MIUI, One UI, ColorOS…). |
| Typing does nothing | Tap a text field on the phone first so it has focus. |
| Power button only opens the menu (Android < 9) | Grant **Screen lock** in the app. |

## Contributing

Issues and pull requests are welcome.

1. Fork the repository and create a branch: `git checkout -b feature/my-change`
2. Keep the app dependency-free and lightweight, and follow the existing Kotlin style.
3. Build and test on a real device: `./gradlew assembleDebug`
4. Open a pull request that describes the change and how you tested it.

## Support the project

If ADON is useful to you, consider buying me a coffee ☕

[![Donate with PayPal](https://img.shields.io/badge/Donate-PayPal-00457C?style=for-the-badge&logo=paypal&logoColor=white)](https://paypal.me/vudinhviet)

Starring ⭐ the repository also helps others find it.

## License

Copyright © 2026 Vu Dinh Viet ([@vitvu](https://github.com/vitvu)).

Released under the [MIT License](LICENSE). You may use, modify and distribute this software,
provided the copyright notice and license text are included in all copies or substantial portions.

*Android is a trademark of Google LLC. This project is not affiliated with or endorsed by Google.*

- **Command history**: every command has `pending → sent → done/failed`, three automatic attempts and a **Retry** button.
- **Battery & sync mode**: info/backup intervals, Wi-Fi-only uploads, which datasets sync, media retention and how many copies stay on the phone.
- **Load more**: pull 200 more SMS/contacts/media without duplicating what is already there.
- **Search & export**: one box across contacts/SMS/gallery/files, CSV per dataset plus a JSON dump.
- **Device map**: every last known location on one Leaflet + OpenStreetMap map.
- **Panel notifications**: sound and browser notification when a device comes online, the battery hits 20% or new SMS arrive (the tab must stay open).
- **Admins & roles**: full or view-only through the `admins` node.
- **Automatic APK update (OTA)**: every push to `main` builds a new version and refreshes the
  manifest; phones check every 15 minutes, download it, verify the SHA-256 and open the installer.
