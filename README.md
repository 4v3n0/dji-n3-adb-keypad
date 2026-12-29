# N3 Keypad for Android

Unofficial phone remote for DJI Goggles N3. A gesture pad sends the same input events as N3 Keypad V1 for Windows over a USB OTG connection: **swipe** up, down, left, or right to move, **tap** to select, and **double-tap** to go back. No PC, no internet, and no root on the phone.

**Requirements:** Android 10+ phone with USB host (OTG) support, an OTG adapter, and a USB data cable. Goggles N3 on firmware **V01.00.0900** that already expose a **root ADB shell** over USB. The app does not root, flash, or change the goggles.

## Build

1. Push this folder to a GitHub repository.
2. Open **Actions → Build APK → Run workflow**.
3. Download the **n3-keypad-apk** artifact. It contains `app-debug.apk` (phone) and `wear-debug.apk` (watch).

Local build: Android Studio, or `gradle assembleDebug` with JDK 17, Gradle 8.11 and the Android SDK.

## Install and use

1. Open the `.apk` on the phone and allow installing from that app when Android asks.
2. Stop other ADB tools first (for Termux: `termux-adb kill-server`). Only one app can hold the goggles' ADB connection.
3. Connect **phone → OTG adapter → cable → powered-on goggles**. Allow USB access when prompted.
4. Wait for the green status light and the green pad border, then swipe or tap anywhere on the pad. **Check USB** reconnects.

A single tap is sent after a short pause, because the app waits to make sure it isn't the first half of a double-tap.

The status light is gray when disconnected, amber while working, green when ready, and red on error (the error also appears as a message). Long-press it to see the status text.


## Watch companion (Wear OS)

The `wear` module is a watch app with the same gestures. The watch sends each gesture to the phone app over Bluetooth, and the phone forwards it to the goggles and replies with a status line (for example **Select sent**).

- Keep the phone app open and connected (green). The watch shows **Phone not ready** otherwise.
- Swipe-to-dismiss is turned off so swipe right works. Leave the app with the watch's **Back** button.
- The phone and watch apps must come from the **same build**. Wear OS only passes messages between apps with the same ID and signing key.

### Install on the watch (one time per build)

1. On the watch: **Settings > About watch > Software information**, tap **Software version** 5 times to enable Developer options.
2. **Settings > Developer options**: turn on **ADB debugging** and **Wireless debugging**. Put the watch and PC on the same Wi-Fi.
3. In **Wireless debugging**, tap **Pair new device** and run on the PC: `adb pair <ip>:<pairing-port>` and enter the code.
4. Then run `adb connect <ip>:<port>` (the port shown on the main Wireless debugging screen) and `adb install wear-debug.apk`.

## Safety checks

Before enabling the buttons, the app confirms the device is `e3t_zv300` on firmware `01.00.09.00`, that the shell is root, and that the input devices match the verified mapping. If anything differs, nothing is sent.

## Notes

- The app creates its own ADB key on first run. If the goggles require key approval and don't accept it, the app reports that instead of connecting.
- CI builds are signed with a temporary debug key. To install a newer build, uninstall the old one first.
- The ADB client is a minimal implementation in `AdbUsb.java`. The phone-watch link uses Google Play services (`play-services-wearable`), which is proprietary; everything else has no third-party code.

## License

[GNU Affero General Public License v3.0 only](LICENSE) (`AGPL-3.0-only`). Unofficial project, not affiliated with or endorsed by DJI.
