# ADB Keypad for DJI Goggles N3

Control the menus of **DJI Goggles N3** from another device when the goggles' own 5D button is broken or hard to reach. Each app sends the goggles the same key events as the physical buttons, over **ADB**: **Up, Down, Left, Right, Select, Back**.

> **Unofficial project.** Not affiliated with or endorsed by DJI. Use at your own risk. Don't navigate menus while flying.

## Platforms

| Platform | Folder | Status | How it connects |
|---|---|---|---|
| **Windows** | [`windows/`](windows/) | Working | USB ADB from a PC (single portable EXE) |
| **Android phone + Wear OS watch** | [`android/`](android/) | Working | USB OTG adapter from the phone (a direct USB-C to USB-C cable does not work); the watch controls it through the phone |

More platforms may follow. Each one lives in its own folder and follows the shared rules in [`docs/`](docs/).

## Requirements (all platforms)

- DJI Goggles N3 on firmware **V01.00.0900** (tested) or **V01.00.1500** (experimental; keypad controls not yet verified on hardware).
- The goggles must **already expose a root ADB shell** over USB. These apps do not root, flash, or modify the goggles; they only send key events.

## Safety

Every app checks the target before sending key events: device `e3t_zv300`, an allowed firmware version, a root ADB shell, and the expected input devices. If any check fails, nothing is sent. See [`docs/input-mapping.md`](docs/input-mapping.md).

## Getting the apps

- **Android:** download the APKs from the latest **Android** run under the repository's **Actions** tab (or from Releases, if published). See [`android/README.md`](android/README.md).
- **Windows:** build the portable EXE with `windows/build.cmd` (.NET 10 SDK and your own ADB platform-tools). See [`windows/README.md`](windows/README.md).

## License

[GNU Affero General Public License v3.0 only](LICENSE) (`AGPL-3.0-only`). Third-party components keep their own licenses; see each platform's README.
