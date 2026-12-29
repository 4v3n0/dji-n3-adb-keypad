# N3 Keypad for Android

Unofficial phone remote for DJI Goggles N3. A gesture pad sends the same input events as N3 Keypad V1 for Windows over a USB OTG connection: **swipe** up, down, left, or right to move, **tap** to select, and **double-tap** to go back. No PC, no internet, and no root on the phone.

**Requirements:** Android 11+ phone with USB host (OTG) support, an OTG adapter, and a USB data cable. Goggles N3 on firmware **V01.00.0900** that already expose a **root ADB shell** over USB. The app does not root, flash, or change the goggles.

## Build

1. Push this folder to a GitHub repository.
2. Open **Actions > Build APK > Run workflow** (it also runs on every push).
3. Download the **n3-keypad-apk** artifact. It contains `app-debug.apk` (phone) and `wear-debug.apk` (watch). The phone app also carries the watch app inside it.

Local build: Android Studio, or `gradle assembleDebug` with JDK 17, Gradle 8.11 and the Android SDK.

## Install and use

1. Open the `.apk` on the phone and allow installing from that app when Android asks.
2. Stop other ADB tools first (for Termux: `termux-adb kill-server`). Only one app can hold the goggles' ADB connection.
3. Connect **phone > OTG adapter > cable > powered-on goggles**. Allow USB access when prompted.
4. Wait for the green status light and the green pad border, then swipe or tap anywhere on the pad. **Check USB** reconnects.

A single tap is sent after a short pause, because the app waits to make sure it isn't the first half of a double-tap.

The status light is gray when disconnected, amber while working, green when ready, and red on error (the error also appears as a message). Long-press it to see the status text.

## Invert Up/Down

The **Invert Up/Down** toggle at the bottom right swaps Up and Down for both phone and watch gestures. The setting is saved.

## Watch companion (Wear OS)

The `wear` module is a watch app with the same gestures. The watch sends each gesture to the phone app over Bluetooth, and the phone forwards it to the goggles and replies with a status line (for example **Select sent**).

- Once the goggles are connected (green), the watch keeps working with the phone app in the background or the phone locked. A **N3 Keypad connected** notification shows while this is active; it ends when the goggles are unplugged or the app is closed. The watch shows **Phone not ready** if the goggles aren't connected.
- The watch app keeps the watch screen on while it's open and shows over the watch's lock screen. Apps can't turn off the watch's screen lock; to remove it, change it in the watch's security settings.
- Swipe-to-dismiss is turned off so swipe right works. Leave the app with the watch's **Back** button.
- The phone and watch apps must come from the **same build**. Wear OS only passes messages between apps with the same ID and signing key.

### Watch icon and installing from the phone

The **Watch** label at the bottom left of the phone app has a status dot: **green** when a watch with the app is connected, **gray** otherwise. Tap it to check, step by step:

1. **No watch connected:** connect it in the Galaxy Wearable app.
2. **Watch app installed:** the dot turns green.
3. **App missing:** the phone looks for the watch's **Wireless debugging** on your Wi-Fi.
   - **Not found:** the app shows how to enable it (Developer options, ADB debugging, Wireless debugging, same Wi-Fi as the phone).
   - **Found:** tap **Install**. The first time, open **Wireless debugging > Pair new device** on the watch and enter the 6-digit code. The phone then installs the watch app bundled inside it.

Turn Wireless debugging off on the watch when you're done. You can still install from a PC: `adb pair`, `adb connect`, then `adb install wear-debug.apk`.

## Safety checks

Before enabling the pad, the app confirms the device is `e3t_zv300` on firmware `01.00.09.00`, that the shell is root, and that the input devices match the verified mapping. If anything differs, nothing is sent.

## Notes

- The app creates its own ADB key on first run. If the goggles require key approval and don't accept it, the app reports that instead of connecting.
- CI builds are signed with a temporary debug key. To install a newer build, uninstall the old one first, on both phone and watch.
- The goggles connection uses the minimal ADB client in `AdbUsb.java`, with no third-party code.
- Third-party components, each under its own license: Google Play services `play-services-wearable` (proprietary, phone-watch messaging); [libadb-android](https://github.com/MuntashirAkon/libadb-android) (wireless ADB pairing for the watch install; see its license files); Conscrypt (Apache 2.0); Bouncy Castle (MIT-style).

## License

[GNU Affero General Public License v3.0 only](LICENSE) (`AGPL-3.0-only`). Unofficial project, not affiliated with or endorsed by DJI.
