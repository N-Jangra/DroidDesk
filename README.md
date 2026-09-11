# DroidDesk (AndroidDeX)

Stream your Android screen to your PC over **USB** (or LAN) and control it from the desktop with minimal input lag.

## Why USB?

- **Video:** Traffic goes over the USB link via ADB port forwarding instead of Wi‑Fi, reducing latency and jitter.
- **Input:** Mouse and keyboard are sent with `adb shell input`, so input goes over the same USB connection with minimal delay.

## Structure

- **android-app/** – MediaProjection → MediaCodec (H.264) → WebSocket server (port 7110)
- **pc-client/** – Electron + React: WebSocket client (localhost when USB) → WebCodecs decoder → canvas; input via ADB
- **shared/** – Protocol (messages.proto) and types (InputEvent, VideoFrame)

## Data flow

| Mode   | Video | Input |
|--------|--------|--------|
| **USB** | Phone WebSocket (7110) ← ADB reverse → PC connects to `localhost:7110` | PC → `adb shell input tap/keyevent/swipe` → device |
| Network | PC → `ws://<phone-ip>:7110` | (Future: WebSocket 7111) |

## Build & run

### 1. Android app

**Easiest: Android Studio**

1. Open **Android Studio** → **File → Open** → select the `android-app` folder.
2. Wait for Gradle sync, connect your phone (USB debugging on) or start an emulator.
3. Click the green **Run** button to build and install.

**From command line** (need Android SDK + Gradle):

```bash
cd android-app
gradle wrapper   # one-time, if ./gradlew doesn’t exist
./gradlew installDebug
```

Or build the APK only: `./gradlew assembleDebug`, then  
`adb install -r app/build/outputs/apk/debug/app-debug.apk`.

For a release build, update the placeholder signing values in
`android-app/app/build.gradle.kts` with your own keystore path, store password,
key alias, and key password. Never commit real passwords or private keystore
files; keep them in a local file such as `.build.dont-commit`, which is ignored
by Git.

Then on the device: open the app, grant “Display over other apps”; the app stays in background and serves the stream on port 7110.

### 2. PC client (USB)

1. Connect the phone with a **USB cable** and ensure **USB debugging** is enabled.
2. Install and run the PC client:

```bash
cd pc-client
npm install
npm run build
npm run dev
# or: npm start  (builds then runs)
```

3. In the app: choose **USB**, click **Setup USB** (runs `adb reverse tcp:7110 tcp:7110` and `tcp:7111 tcp:7111`).
4. Click **Connect**. Video appears over localhost (via USB).
5. **Click on the video** to focus it, then use mouse (tap, drag) and keyboard to control the device.

### 3. Network mode (optional)

- Choose **Network**, enter the phone’s IP (same Wi‑Fi as PC), then **Connect**.
- No ADB required; input over network is not implemented yet.

## Ports

- **7110** – Video (WebSocket, binary H.264)
- **7111** – Reserved for input over network (future)

## Requirements

- **USB:** [Android platform tools (adb)](https://developer.android.com/studio/releases/platform-tools) on your PATH.
- **Android:** API 26+; screen capture permission.
