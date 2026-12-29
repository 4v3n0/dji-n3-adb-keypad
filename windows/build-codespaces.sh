#!/usr/bin/env bash
# Builds DJI-N3-USB-Keypad.exe in GitHub Codespaces (Linux), no Windows PC needed.
# Usage (from anywhere):
#   bash windows/build-codespaces.sh                      # downloads Google's latest Windows platform-tools
#   bash windows/build-codespaces.sh path/to/platform-tools   # or your own folder / .zip
set -euo pipefail
cd "$(dirname "$0")"
[ -f Keypad.csproj ] || { echo "Keep this script beside Keypad.csproj."; exit 1; }

OUT="out-adb-checked"
STAGE="$(mktemp -d)"; trap 'rm -rf "$STAGE"' EXIT

echo "== 1/4 .NET 10 SDK"
export DOTNET_ROOT="$HOME/.dotnet" PATH="$HOME/.dotnet:$PATH" DOTNET_CLI_TELEMETRY_OPTOUT=1 DOTNET_NOLOGO=1
if ! dotnet --list-sdks 2>/dev/null | grep -q '^10\.'; then
  echo "Installing .NET 10 SDK into ~/.dotnet (one time per codespace)..."
  curl -fsSL https://dot.net/v1/dotnet-install.sh -o "$STAGE/dotnet-install.sh"
  bash "$STAGE/dotnet-install.sh" --channel 10.0 --install-dir "$HOME/.dotnet" >/dev/null
fi
dotnet --version

echo "== 2/4 Windows ADB files"
SRC="${1:-}"
if [ -z "$SRC" ]; then
  echo "Downloading Google's latest platform-tools for Windows..."
  curl -fsSL https://dl.google.com/android/repository/platform-tools-latest-windows.zip -o "$STAGE/pt.zip"
  SRC="$STAGE/pt.zip"
fi
mkdir -p "$STAGE/in" "$STAGE/payload"
if [ -f "$SRC" ]; then python3 -c "import zipfile,sys;zipfile.ZipFile(sys.argv[1]).extractall(sys.argv[2])" "$SRC" "$STAGE/in"
elif [ -d "$SRC" ]; then cp -r "$SRC"/. "$STAGE/in/"
else echo "Not found: $SRC"; exit 1; fi
ADBDIR="$(dirname "$(find "$STAGE/in" -iname adb.exe | head -1)")"
[ -n "$ADBDIR" ] && [ "$ADBDIR" != "." ] || { echo "adb.exe not found in $SRC"; exit 1; }
for f in adb.exe AdbWinApi.dll AdbWinUsbApi.dll; do
  [ -f "$ADBDIR/$f" ] || { echo "Missing required input: $f"; exit 1; }
  [ "$(head -c2 "$ADBDIR/$f")" = "MZ" ] || { echo "$f is not a Windows file"; exit 1; }
done
cp "$ADBDIR"/adb.exe "$ADBDIR"/*.dll "$STAGE/payload/"
for f in NOTICE.txt LICENSE LICENSE.txt source.properties; do [ -f "$ADBDIR/$f" ] && cp "$ADBDIR/$f" "$STAGE/payload/"; done
grep -h '^Pkg.Revision' "$ADBDIR/source.properties" 2>/dev/null | sed 's/^/platform-tools /' || true

echo "== 3/4 Packing adb-payload.zip"
python3 - "$STAGE/payload" adb-payload.zip <<'PY'
import os,sys,zipfile
src,dst=sys.argv[1],sys.argv[2]
with zipfile.ZipFile(dst,'w',zipfile.ZIP_DEFLATED) as z:
    for n in sorted(os.listdir(src)): z.write(os.path.join(src,n),n)
names=zipfile.ZipFile(dst).namelist()
need={'adb.exe','adbwinapi.dll','adbwinusbapi.dll'}
assert need <= {n.lower() for n in names}, 'payload check failed'
print('Embedded:', ', '.join(names))
PY

echo "== 4/4 Publishing win-x64 single-file EXE"
rm -rf "$OUT"
dotnet publish Keypad.csproj -c Release -o "$OUT" -p:EnableWindowsTargeting=true
[ -f "$OUT/DJI-N3-USB-Keypad.exe" ] || { echo "Build failed. Do not use a partial output."; exit 1; }
echo
echo "Built $(pwd)/$OUT/DJI-N3-USB-Keypad.exe ($(du -h "$OUT/DJI-N3-USB-Keypad.exe" | cut -f1))"
echo "In the Explorer: right-click it > Download. Not committed (ignored by git)."
