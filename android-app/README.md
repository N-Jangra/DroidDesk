# DroidDesk Android app

---

## How to create an APK in Android Studio

### Step 1: Open the project

1. Launch **Android Studio**.
2. **File → Open** (or “Open” on the welcome screen).
3. Browse to and select the **`android-app`** folder (the one that contains `build.gradle.kts`), then click **OK**.
4. Wait for **Gradle sync** to finish (progress at the bottom). If it asks to install or update anything (SDK, Gradle, etc.), accept.

### Step 2: Build the APK

**Debug APK (for testing; no signing needed):**

1. In the menu bar: **Build → Build Bundle(s) / APK(s) → Build APK(s)**.
2. Wait for the build to complete. A small notification appears in the bottom-right: **“APK(s) built successfully”**.
3. In that notification, click **“locate”** to open the folder containing the APK.  
   Or go there manually:
   - **Debug APK:**  
     `android-app/app/build/outputs/apk/debug/app-debug.apk`

**Release APK (for distribution; requires signing):**

Before building a release APK, replace the `CHANGE_ME_*` placeholder values in
`app/build.gradle.kts` with your own keystore path, store password, key alias,
and key password. Keep the real values in a local file such as
`.build.dont-commit`; it is ignored by Git and must never be committed.

1. **Build → Generate Signed Bundle / APK…**.
2. Choose **APK** → **Next**.
3. **Create new** (or choose an existing) keystore:
   - **Key store path:** e.g. `~/my-release-key.jks`
   - **Password:** choose and confirm.
   - **Alias:** e.g. `droiddesk`, **Key password:** same or different.
   - Fill in certificate details (name, etc.) → **OK**.
4. Pick **release** build variant, click **Next**, then **Finish**.
5. Release APK path:  
   `android-app/app/build/outputs/apk/release/app-release.apk`

### Step 3: Install the APK

- **From Android Studio:** Connect the phone via USB (USB debugging on), then **Run** (green play) to install the built app.
- **Manually:** Copy the APK to the phone (e.g. via USB or cloud) and open it to install, or run:
  ```bash
  adb install -r app/build/outputs/apk/debug/app-debug.apk
  ```

---

## Option 1: Run on device from Android Studio

1. **Install [Android Studio](https://developer.android.com/studio)** if you don’t have it.
2. **Open the project:** File → Open → select this `android-app` folder.
3. Wait for **Gradle sync** to finish.
4. **Connect your phone** via USB and turn on **USB debugging** (Settings → Developer options), or start an **emulator**.
5. Click the green **Run** button (or press **Shift+F10**) to build and install the app on the device/emulator.

When the app starts, allow **“Display over other apps”** (screen capture). The stream will be available on port 7110.

---

## Option 2: Command line

You need the **Android SDK** and **Gradle**.

1. **Set `ANDROID_HOME`** to your SDK path, e.g.:
   ```bash
   export ANDROID_HOME=$HOME/Android/Sdk
   ```
2. **Create the Gradle wrapper** (one-time, from this folder):
   ```bash
   cd android-app
   gradle wrapper
   ```
3. **Build and install** on a connected device:
   ```bash
   ./gradlew installDebug
   ```
   Or only build the APK:
   ```bash
   ./gradlew assembleDebug
   ```
   The APK will be at `app/build/outputs/apk/debug/app-debug.apk`. Install it manually:
   ```bash
   adb install -r app/build/outputs/apk/debug/app-debug.apk
   ```

---

## After installation

1. Open **DroidDesk** on the device and grant screen capture permission.
2. The app goes to the background and runs as a foreground service.
3. On your PC, run the **pc-client** and connect (USB: run “Setup USB” then “Connect”; or use Network mode with the phone’s IP).
