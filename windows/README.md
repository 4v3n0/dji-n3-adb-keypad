# ADB Keypad for DJI Goggles N3 - Windows

A small Windows app that sends **Up, Down, Left, Right, Select, and Back** to DJI Goggles N3 over USB ADB. It builds into a single portable `DJI-N3-USB-Keypad.exe`: no installer, and ADB is embedded inside it.

## Features

- **Keypad:** the six controls laid out like the goggles' 5D button, plus **Check USB**.
- **Status light:** gray (not checked), amber (working), green (ready / key sent), red (error). Hover it to see the status text.
- **Global hotkeys** (**Hotkeys** button): control the goggles from any app.
  - Click the shortcut box next to a control and press the key. It's saved right away; Esc cancels.
  - **Number pad keys** (0-9, `*`, `+`, `-`, `.`, `/`, with NumLock on) and **F1-F11** work on their own.
  - Other keys (arrows, Enter, Esc, Space, Backspace, A-Z, top-row 0-9) need Ctrl, Alt, Shift, or Win.
  - Left and right modifiers are detected automatically, so **Left Ctrl + F8** and **Right Ctrl + F8** can do different things.
  - Assigning a shortcut that another control already uses moves it to the new control.
  - Import and export hotkey profiles as JSON.
  - While the keypad is open, a key used as a standalone hotkey goes to the goggles instead of other apps (for example, number pad digits won't type in Notepad).
- Follows your Windows light/dark setting (Windows 11), using standard controls and system colors; no custom themes. The mode is read when the app starts, so restart it after changing Windows' mode. On Windows 10 or High Contrast it keeps the classic look.
- **Safety checks** before anything is sent; see [`docs/input-mapping.md`](../docs/input-mapping.md).

Hotkeys are stored in `%LOCALAPPDATA%\DJI-N3-USB-Keypad\hotkeys.json`. Hotkey files from earlier versions still load; an old `theme.json` there is ignored.

## Requirements

- Windows 10/11 x64.
- Goggles N3 on firmware **V01.00.0900** (tested) or **V01.00.1500** (experimental; keypad controls not yet verified on hardware), with an **authorized root ADB shell over USB** already working on this PC. The app does not install drivers or enable ADB/root.

## Build

On a build PC with the **.NET 10 SDK**, run from Command Prompt in this folder:

```cmd
build.cmd "C:\path\to\platform-tools"
```

The folder must contain your working `adb.exe`, `AdbWinApi.dll`, and `AdbWinUsbApi.dll`. The script tests that ADB runs, packs it into `adb-payload.zip`, checks the package, and publishes:

```
out-adb-checked\DJI-N3-USB-Keypad.exe
```

Copy only that EXE to the target PC. On first run it extracts the .NET runtime and ADB to the user's temp folder, so running from temp must be allowed. Test **Check USB**, **Select**, and **Back** first, then the directions.

> ADB binaries are **not** in this repository (`adb-payload.zip` is ignored by git). Before attaching a built EXE to a public release, check the redistribution terms and notices for the platform-tools you embedded.

## Files

| File | Purpose |
|---|---|
| `Program.cs` | The whole app (WinForms). |
| `Keypad.csproj` | Single-file, self-contained win-x64 publish; embeds `adb-payload.zip`. |
| `build.cmd` | Packs your ADB files, verifies them, and publishes the EXE. |

## License

[AGPL-3.0-only](../LICENSE).
