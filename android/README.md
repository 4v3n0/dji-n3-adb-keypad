# ADB Keypad for DJI Goggles N3 - Android (phone + Wear OS)

Unofficial phone remote for DJI Goggles N3. A gesture pad sends the same input events as the Windows app over a USB OTG connection: **swipe** up, down, left, or right to move, **tap** to select, and **double-tap** to go back. No PC, no internet, and no root on the phone.

**Requirements:** Android 11+ phone with USB host (OTG) support, a **USB-C OTG adapter** (a direct USB-C to USB-C cable does not work), and a USB data cable. Goggles N3 on firmware **V01.00.0900** (tested) or **V01.00.1500** (experimental; keypad controls not yet verified on hardware). The goggles must already expose a **root ADB shell** over USB. The app does not root, flash, or change the goggles.

## Build

1. Push this folder to a GitHub repository.
2. Open **Actions > Build APK > Run workflow** (it also runs on every push).
3. Download the **n3-keypad-apk** artifact. It contains `app-debug.apk` (phone) and `wear-debug.apk` (watch). The phone app also carries the watch app inside it.

Local build: Android Studio, or `gradle assembleDebug` with JDK 17, Gradle 8.11 and the Android SDK.

## Cable and adapter: use a USB-C OTG adapter

A **direct USB-C to USB-C cable between the phone and the goggles does not work.** In testing (Galaxy S26 Ultra and Goggles N3) the phone did not detect the goggles and only showed a slow-charging notice. Connect them through a USB-C OTG adapter instead:

```
phone > USB-C OTG adapter (USB-C male to USB-A female) > USB-A to USB-C data cable > powered-on goggles
```

- The adapter needs a **USB-C male** plug (into the phone) and a **USB-A female** socket (the cable plugs into it). Adapters the other way around (USB-C female to USB-A male) do not work.
- Use a **data** cable, not a charge-only cable.
- If the phone's USB notification offers **USB controlled by**, choose **This device**.
- This was tested on one phone model. Other phones may behave differently.

## Install and use

1. Open the `.apk` on the phone and allow installing from that app when Android asks.
2. Stop other ADB tools first (for Termux: `termux-adb kill-server`). Only one app can hold the goggles' ADB connection.
3. Connect **phone > OTG adapter > cable > powered-on goggles**. Allow USB access when prompted.
4. Wait for the green status light and the green pad border, then swipe or tap anywhere on the pad. **Check USB** reconnects.

A single tap is sent after a short pause, because the app waits to make sure it isn't the first half of a double-tap.

The status light is gray when disconnected, amber while working, green when ready, and red on error (the error also appears as a message). Long-press it to see the status text.

## Settings (cog icon, bottom right)

- **Goggles control:** **Gestures** (swipe to move, tap = Select, double tap = Back) or **Buttons** (on-screen Up/Down/Left/Right, Select, and Back). The watch follows this setting: in Buttons mode its face becomes four wedges (Up, Right, Down, Left) around a center button; tap the center for **Select**, double-tap it for **Back**. The watch picks up the change right away if it's open, or the next time it opens.
- **Invert swipe Up/Down:** swaps Up and Down for phone and watch swipes. The Up and Down buttons (phone and watch) always send what they say.

Both settings are saved and apply immediately.

## Watch companion (Wear OS)

The `wear` module is a watch app with the same gestures, or the 4-way button face when Buttons mode is chosen on the phone. The watch sends each gesture to the phone app over Bluetooth, and the phone forwards it to the goggles and replies with a status line (for example **Select sent**).

- Once the goggles are connected (green), the watch keeps working with the phone app in the background or the phone locked. A **N3 Keypad connected** notification shows while this is active; it ends when the goggles are unplugged or the app is closed. The watch shows **Phone not ready** if the goggles aren't connected.
- The watch app keeps the watch screen on while it's open and shows over the watch's lock screen. Apps can't turn off the watch's screen lock; to remove it, change it in the watch's security settings.
- Swipe-to-dismiss is turned off so swipe right works. Leave the app with the watch's **Back** button.
- The phone and watch apps must come from the **same build**. Wear OS only passes messages between apps with the same ID and signing key.

### Watch setup (tap the Watch label)

The **Watch** label at the bottom left has a small clock icon: **green** when the watch app is connected, **gray** otherwise. Tap it to open **Watch setup**, a checklist that runs each step in order and marks it ✓ (done), … (working), ✗ (needs you), or – (skipped):

1. **Watch connected:** the watch is connected through Galaxy Wearable. If the watch app is already connected **and up to date**, steps 2-4 are skipped. If its version is older than the one inside the phone app (builds before v0.9.0 don't report a version and count as older), setup continues through steps 2-4 to update it.
2. **Wireless debugging address:** the phone finds the watch's IP:port on Wi-Fi and verifies it twice before installing anything:
   - **Answering:** the port responds. A stale port (it changes every time Wireless debugging is toggled) is caught here.
   - **Is a watch:** once connected, the device reports its model and whether it's a watch. Step 2 then shows, for example, `192.168.1.50:37123, verified: SM-L310`. If it isn't a watch, you can change the address or choose **Install anyway**.
   - If several devices have Wireless debugging on, it picks the IP that worked last time. Otherwise it lists them so you can confirm or edit the address.
   - If nothing is found, the box is pre-filled with the last working address so you only need to fix the port.
3. **Phone paired with watch:** only the first time. Open **Wireless debugging > Pair new device** on the watch and type the 6-digit code; pairing starts on the sixth digit. If the pairing screen is on a different IP than the chosen address, the app switches to the watch's address automatically.
4. **Watch app installed:** reads the version installed on the watch. If it's older than the bundled one, it's uninstalled first, then the new one is installed. An incompatible copy (different build key) is also removed and replaced automatically.
5. **Watch app connected:** opens the app on the watch and waits for it to check in. The dot turns green.

**Change address** is available from step 2 until setup finishes, including during pairing and install. It stops the current step and opens the address box with the current IP:port to edit; **Check address** verifies the new one and continues. **Retry** continues from the step that failed. When everything is green, **Reinstall** pushes the watch app again (useful after a new build). Turn Wireless debugging off on the watch when you're done. You can still install from a PC: `adb pair`, `adb connect`, then `adb install wear-debug.apk`.

## Signing (for updates)

Android only installs an APK as an update if it's signed with the same key as the installed version. Set this up once per repository:

1. Create a key (keep the passwords; store the `.jks` file somewhere safe and **never commit it**):
   ```bash
   keytool -genkeypair -v -keystore n3-release.jks -alias n3 -keyalg RSA -keysize 4096 -validity 10000 -dname "CN=N3 Keypad"
   base64 -w0 n3-release.jks > n3-release.b64
   ```
2. In the repository: **Settings > Secrets and variables > Actions > New repository secret**, add:
   - `N3_KEYSTORE_BASE64`: contents of `n3-release.b64`
   - `N3_KEYSTORE_PASSWORD`: keystore password
   - `N3_KEY_ALIAS`: `n3`
   - `N3_KEY_PASSWORD`: key password (the same as the keystore password unless you chose a different one)
3. Delete `n3-release.b64` from the build machine.

Without the secrets, builds still work but use a throwaway key, so each one has to be installed fresh. If you lose the key, users must uninstall once to move to a build signed with a new key.

## Safety checks

Before enabling the pad, the app confirms the device is `e3t_zv300` on an allowed firmware version, that the shell is root, and that the input devices match the verified mapping. If anything differs, nothing is sent.

## Notes

- The app creates its own ADB key on first run. If the goggles require key approval and don't accept it, the app reports that instead of connecting.
- Updates: with the signing secrets set (see **Signing** below), every CI build is signed with the same key and has a higher version number, so a new APK installs over the old one as an update and keeps your settings. Watch setup then updates the watch app.
- The goggles connection uses the minimal ADB client in `AdbUsb.java`, with no third-party code.
- Third-party components, each under its own license: Google Play services `play-services-wearable` (proprietary, phone-watch messaging); [libadb-android](https://github.com/MuntashirAkon/libadb-android) (wireless ADB pairing for the watch install; see its license files); Conscrypt (Apache 2.0); Bouncy Castle (MIT-style).

## License

[GNU Affero General Public License v3.0 only](../LICENSE) (`AGPL-3.0-only`). Unofficial project, not affiliated with or endorsed by DJI.
