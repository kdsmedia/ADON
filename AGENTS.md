# AGENTS.md

ADON (`com.altomedia.adon`): an Android app (Kotlin, 100%) that serves a single-page web UI over
the LAN so a browser can view and control the phone. No root, no ADB, no cloud.

## Build and verify

```bash
export JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64   # JDK 17+ works
export ANDROID_HOME=$HOME/android-sdk                 # needs SDK platform 37 + build-tools 37.0.0
./gradlew assembleDebug testDebugUnitTest lintDebug
./gradlew assembleRelease bundleRelease                # R8; APK ~1.4 MB, AAB ~1.7 MB
```

All three gates must stay green: `testDebugUnitTest` (21 JVM tests), `lintDebug` (currently
zero issues), and both APK builds. There is no emulator in this environment (`/dev/kvm` is
missing) and no instrumented tests, so on-device behaviour has to be verified by hand.

## Architecture

- `WebServer.kt` is **pure JVM on purpose** (no Android APIs): that is what lets the protocol be
  unit-tested on the host. Keep it that way — no `android.util.Base64`, no `Context`.
- The WebSocket protocol is documented in the README. Client messages are `"<1 char>:<arg>"`.
  Binary frames to the client use a leading type byte: 1 live JPEG, 2 full JPEG, 3 H.264 config
  (`[3][w:2][h:2][SPS+PPS annex-B]`), 4 H.264 frame (`[4][key:1][annex-B]`).
- `SpsFix.kt` rewrites the encoder's SPS to declare `max_num_reorder_frames = 0`. Without it
  browsers hold back a full reorder buffer (~250 ms).
- `CaptureService.kt` (MediaProjection + hardware H.264) is the video path; `RemoteService.kt`
  (AccessibilityService) is the fallback JPEG path plus every command. `updateCapture()` picks
  the backend from the viewers' requested widths.
- Screen-capture consent is per session and cannot be stored. It is asked **once**, and only while
  no session exists and the owner never refused: `requestProjection()` and `updateCapture()` call
  `promptGrant()`, which opens `ProjectionActivity` (the system dialog) and falls back to the
  "Main & Belajar Sekarang" notification when Android blocks a background activity start. A denial
  lands in `Prefs.screenDenied` and nothing re-prompts until the panel's `capture_grant` command or
  the Capture switch clears it. No picture is sent before the grant. The panel never stops a live
  `CaptureService`, so every later projection reuses the session instead of asking again.
- `CaptureService` encodes H.264 (MediaProjection -> VirtualDisplay -> hardware encoder); the
  panel decodes `[3]` config + `[4]` frames through WebCodecs. `startJpegFallback()` takes over when
  the encoder throws or emits nothing for 3 s and streams `[5][jpeg]`, which needs no decoder.
- The relay heals itself: `applyConfig` retries `relayWhenSignedIn` until Firebase restores the
  session after boot, `AdonApp`'s auth listener calls `ensureRelay`, and the panel's `relay_restart`
  command forces a fresh socket through `RemoteService` or `SyncService`. The projection page must
  never tell the owner to open the app: it shows "menunggu HP", heals the relay through the command
  queue and resumes the stream when the phone returns.
- The projection page is a flex column (topbar, one-line status, stage, two icon-only bars) and the
  bottom nav is hidden there, so the controls fit a 360x640 screen; keep buttons icon-only.
- `minSdk` is 24, so Android 8 and newer are supported: every API-30+ call (`takeScreenshot`,
  `foregroundServiceType`, `POST_NOTIFICATIONS`, media permissions) stays behind a `SDK_INT`
  check, and `lintDebug` treats a missing guard as an error.
- Two web pages, do not mix them up: `index.html` at the repository root is the browser game,
  while `app/src/main/assets/index.html` is the remote-control client `WebServer` serves on the
  LAN (fMP4 muxer for MSE, WebCodecs when the page is a secure context — the HTTPS listener on
  `port+1` exists for that reason). Deleting the asset breaks the LAN server. The cloud panel is
  `admin.html`: markup only, with `panel/panel.css` plus three classic scripts (`panel-core.js`
  holds state/auth/navigation and must load first, then `panel-projection.js`, then
  `panel-features.js`). The shell is responsive: bottom nav below 900 px, sticky sidebar and a
  3-column device grid above it, so keep new styles inside those breakpoints. Its projection stage
  stacks the canvas and the database fallback `<img>` and
  `projShow()` keeps exactly one of them visible, so a stale JPEG can never sit beside the live
  picture. Touch is streamed with `d`/`m`/`u` (throttled to ~60/s), never replayed only on release.

- Media for the panel travels three ways, picked by size in `Bridge.linkFor`: a data URL up to
  5 MB, `MediaChunks` slices under `media/<id>` up to 200 MB. The panel streams the slices into the
  file the operator picks (`saveChunksToDisk`) or into a Blob (`resolveMediaUrl`, preview capped at
  60 MB). Nothing fetches media on its own above `AUTO_FETCH_BYTES` (8 MB) and no poll may call a
  download function: a save dialog needs a real click, otherwise the clip lands in RAM. No IP link exists anywhere: the bridge has no generator for one, the panel treats any
  `/media?` LAN url as unavailable (`isLanMediaUrl`) and re-requests the item, and a failure writes
  `note` only. Chunk sets carry an entry in `media_index/<id>` and are swept after 48 hours.

- System bars are handled in exactly one place: `MainActivity` pads `rootHost` with
  `systemBars + displayCutout + tappableElement` (IME aware). Do not add insets inside
  `GameScreen` — it is transparent and lets the host paint the arena gradient behind the bars.
  `ScreenFit` holds the width breakpoints (2 columns, 3 from 600 dp) and is unit tested.

## Conventions

- Minimal changes, no redundant comments. A comment earns its place only when the code cannot
  express the reason (a device quirk, an ordering constraint, a deliberate trade-off).
- Any change to the protocol, the SPS rewriter or the JSON encoder needs a test in
  `app/src/test/`. Mutation-check it: revert the fix locally and confirm the test fails.
- Permissions are asked once, ever. `PermissionPolicy` filters the missing set against
  `Prefs.permAsked`, and `Prefs.permBatchDone` lets the automatic batch run once in the app
  lifetime, so no launch or update reopens a dialog. Accessibility gets a single ask
  (`Prefs.a11yAsked`); afterwards only the settings card can reopen it.
- Accessibility is a switch the owner flips once and keeps. `A11y.enabled()` reads
  `Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES` (pure `A11y.listed()` is unit tested) and
  `A11y.connected()` reports the live binding; the info message carries both as `a11y` and
  `a11yOn`, so the panel can say "menyambung" instead of asking for the switch again. Nothing may
  call `disableSelf()`, and `onServiceConnected` wraps its work in `runCatching`, because a
  service that crashes on connect is one the system stops offering. `onUnbind` returns true so a rebind
  re-initialises instead of leaving a dead service.
- Closing the app must not cost the binding. The process is what Android binds into, so
  `onServiceConnected` also re-arms the foreground `SyncService` when it is not running, and every
  service callback (`onServiceConnected`, `onRebind`, `onDestroy`) is wrapped in `runCatching`.
  `A11yWatch` is the safety net: a 15-minute inexact alarm (armed from `AdonApp`, `BootReceiver`,
  `MainActivity.onResume` and the service itself) wakes the process, restarts the foreground
  service, and — only when the switch is on with nothing bound — posts one notification that opens
  the accessibility settings. `needsOwner()` is the tested decision; do not notify while the system
  is still binding. Screen capture is a
  per-session Android grant: the transparent `ProjectionActivity` opens only on an explicit
  projection request, finishes without a dialog when a session exists, and `Prefs.screenDenied`
  stops automatic re-prompts. Never add a dialog or activity start that fires on launch.
- Accounts: Google sign-in via Firebase Auth (`com.google.gms.google-services` + `firebase-auth`).
  `Auth.ADMIN_EMAIL` decides who may serve the panel: `RemoteService.applyConfig()` returns early
  unless `Cloud.isAdmin`, so a non-admin device never opens the port. The user list is Firestore
  `users/{uid}`; `firestore.rules` is the real authorization boundary — keep it in sync with the
  fields `Cloud.touch()` writes.
- `README.md` is the Indonesian document and `README.en.md` its English twin. Change both in the
  same commit, or they drift.
- Release signing reads `ALTOMEDIA/keystore.properties` (tracked, like the keystore itself and the
  built binaries in that folder — the owner asked for all of it to be public). Without the
  properties the release build silently falls back to the debug key, so always verify with
  `apksigner verify --print-certs` — the DN must read `CN=ALTOMEDIA`.
- `index.html` has no build step; run `node --check` on the extracted script after editing it.
  It is only the browser version now — the APK ships native games instead.

## Admin panel (`admin.html` + `panel/`)

- Icons are a local subset: `panel/icons.css` and `panel/icons-*.woff2` are generated by
  `python3 tools/icons.py` from the classes `admin.html` and `panel/*.js` name. No CDN icon link, no
  `fa-` name built by string concatenation (write the class whole, as `MEDIA_ICON` does) — the tool
  exits on a name Font Awesome Free does not carry, because an unknown glyph is an empty box.
  `python3 tools/icons.py --check` must pass before committing.
- Leaflet is not loaded at startup: `needLib('leaflet')` injects it the first time the map opens.
  `html2canvas` was unused and is gone. Do not add render-blocking `<script>`/`<link>` back to the
  head or body end; the panel must paint with only `panel.css` + `icons.css`.
- `attachDataListener` tags every listener with the screen that opened it and `showScreen` drops the
  others, so a long session does not stack re-renders of pages the owner already left. Attach
  listeners *after* `showScreen` (see `selectDevice`), otherwise they belong to the old screen.
- Lists are long: `.list-item` / `.gallery-item` use `content-visibility: auto`, the gallery pages
  in batches, the device list repaints once per frame, and the search boxes are debounced. Keep the
  renders off the keystroke path when touching them.
- `sw.js` answers from cache and lets the network race it for 1.2 s, so a repeat launch paints at
  once; bump `CACHE` when the shell file list changes.
- The in-app game is native Kotlin, not a WebView: `GameScreen` (hub, tabs, navigation) hosts the
  ten `MiniGame` subclasses in `GamesBoard.kt` / `GamesFast.kt`, with progress in `GameStore`
  (`SharedPreferences` key `arena_profile`). Rules live in `GameStoreTest`; keep it green when
  changing XP, coins, streak, quests or records. A running game must be stopped through
  `MiniGame.stop()` / `GameScreen.release()` — every clock is a `Handler` callback.
- The git credential for pushing lives in `.git/adon-credentials` (repo-local `store` helper).
  Never commit it and never delete it. This sandbox also sets a global
  `credential.https://github.com.helper` that returns a read-only app token, and URL-scoped helpers
  win over the generic one, so the repo-local URL-scoped helper has to point at the store file:
  reset it with an empty value, then
  `git config --local --add credential.https://github.com.helper "store --file=$PWD/.git/adon-credentials"`.
  Without that, `git push` is rejected with "Permission to kdsmedia/ADON.git denied to kdsmedia".

## Build

`bash tools/build.sh <gradle tasks>` reinstalls the JDK/SDK when the sandbox lost them (this
container resets often) and then runs Gradle, e.g.
`bash tools/build.sh testDebugUnitTest lintDebug assembleRelease bundleRelease`.
Release artifacts are copied to `ALTOMEDIA/` with `SHA256SUMS.txt`.

## Realtime Database reads

Media chunks live under `devices/<id>/media/<chunkId>/c*`, so **never attach `on('value')` to a
parent** (`phoneset/users`, `phoneset/users/<uid>/devices`, the device root): one clip is tens of
thousands of base64 nodes and the panel will spin on "loading" for minutes. Enumerate with
`shallowKeys()` (REST `?shallow=true` plus the ID token) and listen to small leaves (`info`,
`gallery`, `files/<folder>`) or to `media/<id>` only when the operator asks for that file.

## Command queue

Every command node carries `status`: `pending` -> `sent` -> `done` | `failed` (plus `attempts`,
`startedAt`, `completedAt`, `result`). `Bridge.runCommand` retries a throwing handler three times
with backoff and then parks the command as `failed`; the panel's `Ulangi` button sets it back to
`pending` and `onChildChanged` picks it up. A running-set stops a restart from double-executing.
The `value` payload is deleted once the command finishes, so watching the node stays cheap.

## Per-device settings (`settings` node)

`infoSeconds` (10-3600), `backupSeconds` (60-86400), `wifiOnly`, `mediaKeepHours` (1-720),
`localKeepFiles` (1-500), `otaCheck`, `storageEnabled`, `storageBucket`, `compressVideos`, and
`sync/{contacts,sms,calls,gallery,files,apps,location}`. `DeviceSettings.from` clamps everything and
falls back to defaults, so a missing node behaves exactly like the old build. The phone caches the
values in `Prefs` and re-schedules its loops when the node changes.

## Paging and delta sync

Collectors stop at `MAX_SMS` / `MAX_CONTACTS` / `MAX_MEDIA`. `sync_page` (`{kind, offset, limit}`)
merges one more page into the node instead of replacing it. `publishIfChanged` hashes each list and
skips the write when nothing changed - the free database has a 360 MB/day download budget.

## Media storage

Chunks (`media/<id>/c*`, base64, 256 KB each) are the default. When `storageEnabled` is on,
`uploadToStorage` puts the file under `media/<uid>/<file>` in Cloud Storage and the panel receives a
plain https URL instead. Path matches `rules/storage.rules`. `compressVideos` transcodes clips above
40 MB to 720p H.264 with Media3 Transformer before upload; any failure falls back to the original.

## OTA

`phoneset/ota` = `{versionCode, versionName, url, sha256}`. The phone compares `versionCode` with its
own, downloads, verifies `sha256` when present and hands the APK to the system installer.
`check_update` forces a check. The panel card publishes the node.

Publishing is automatic: `.github/workflows/ota.yml` runs on every push to `main` that touches app
code. It bumps `version.properties` (the only source of `versionCode`/`versionName`), runs the
tests + lint + `assembleRelease`, copies the APK into `ALTOMEDIA/`, regenerates `update.json` and
`SHA256SUMS.txt` with `tools/ota.py manifest`, verifies the `CN=ALTOMEDIA` signature and commits
with `[skip ota]`. The app polls the manifest every 15 minutes (`OTA_MS`), so a merge is enough — no
panel action. The panel node stays a fallback for builds outside the repo.

## Panel roles

`admins/<email with dots as underscores>` = `"full"` | `"view"`. A view-only admin can read
everything but `sendCommand` refuses anything outside `VIEW_ONLY_ALLOWED`. The two owner emails in
`ADMIN_EMAILS` are always full.

## Build artifacts

`tools/build.sh` only runs Gradle. The OTA workflow copies the release APK, refreshes
`ALTOMEDIA/update.json` + `SHA256SUMS.txt` and commits them. For a manual release, bump
`version.properties`, build, copy `app/build/outputs/apk/release/app-release.apk`,
`.../bundle/release/app-release.aab` and `app/build/outputs/apk/debug/app-debug.apk` into
`ALTOMEDIA/` with the version in the name, then run `python3 tools/ota.py manifest`. The panel's
download link follows the manifest, so no versioned link needs editing.

## Cloudflare R2 (optional, free 10 GB + free egress)

`cloudflare/` holds a Worker that exchanges a Firebase ID token for a signed R2 URL. Keys stay in
Worker secrets, never in the APK. Flow: APK asks `/sign/put`, PUTs the file to R2, stores `r2:<key>`
in the database; the panel turns `r2:<key>` into a signed URL through `/sign/get` right before
downloading and streams it to disk with the file picker. Settings: `useR2` + `r2Worker` (per device).
`npm run check` inside `cloudflare/` tests routing, authz, CORS and the real SigV4 signature offline.
