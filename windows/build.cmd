@echo off
setlocal EnableExtensions DisableDelayedExpansion
cd /d "%~dp0" || exit /b 1
if not exist "Keypad.csproj" (
  echo Place this file beside Keypad.csproj in the extracted portable source folder.
  exit /b 1
)
where dotnet >nul 2>&1 || (echo The .NET 10 SDK is required on the build PC only.& exit /b 1)
set "TAR=%SystemRoot%\System32\tar.exe"
if not exist "%TAR%" (echo Windows tar.exe was not found on this build PC.& exit /b 1)
set "ADBROOT=%~1"
if not defined ADBROOT set /p "ADBROOT=Path to your working Windows platform-tools folder: "
if not defined ADBROOT exit /b 1
set "ADBROOT=%ADBROOT:"=%"
for %%I in ("%ADBROOT%") do set "ADBROOT=%%~fI"
for %%F in (adb.exe AdbWinApi.dll AdbWinUsbApi.dll) do (
  if not exist "%ADBROOT%\%%F" (echo Missing required input: %%F& exit /b 1)
)
set "STAGE=%TEMP%\dji-n3-build-%RANDOM%-%RANDOM%"
set "OUTPUT=%~dp0out-adb-checked"
if exist "%OUTPUT%\DJI-N3-USB-Keypad.exe" (
  echo Move the previous out-adb-checked folder before rebuilding.
  exit /b 1
)
mkdir "%STAGE%\payload" || exit /b 1
copy /y "%ADBROOT%\adb.exe" "%STAGE%\payload\" >nul || goto fail
copy /y "%ADBROOT%\*.dll" "%STAGE%\payload\" >nul || goto fail
for %%F in (NOTICE.txt LICENSE LICENSE.txt source.properties) do (
  if exist "%ADBROOT%\%%F" copy /y "%ADBROOT%\%%F" "%STAGE%\payload\" >nul
)
call :testadb || goto fail
pushd "%STAGE%\payload" || goto fail
 dir /b /a-d > "%STAGE%\files.txt"
 "%TAR%" -a -cf "%STAGE%\adb-payload.zip" -T "%STAGE%\files.txt"
 set "ZIPRC=%ERRORLEVEL%"
popd
if not "%ZIPRC%"=="0" goto fail
"%TAR%" -tf "%STAGE%\adb-payload.zip" > "%STAGE%\contents.txt" || goto fail
for /f "usebackq delims=" %%F in ("%STAGE%\files.txt") do (
  "%SystemRoot%\System32\findstr.exe" /i /l /x /c:"%%F" "%STAGE%\contents.txt" >nul || (
    echo Missing from embedded payload: %%F
    goto fail
  )
)
echo ADB files to embed:
type "%STAGE%\contents.txt"
copy /y "%STAGE%\adb-payload.zip" "adb-payload.zip" >nul || goto fail
dotnet publish Keypad.csproj -c Release -o "%OUTPUT%" || goto fail
if not exist "%OUTPUT%\DJI-N3-USB-Keypad.exe" goto fail
rmdir /s /q "%STAGE%"
echo.
echo Built "%OUTPUT%\DJI-N3-USB-Keypad.exe"
echo Copy only that EXE to the target PC and test Select and Back offline.
exit /b 0
:testadb
setlocal
set "PATH=%SystemRoot%\System32;%SystemRoot%"
pushd "%STAGE%\payload" || exit /b 1
".\adb.exe" version
set "ADBRC=%ERRORLEVEL%"
popd
exit /b %ADBRC%
:fail
rmdir /s /q "%STAGE%"
echo Build failed. See the error above. Do not use a partial output.
exit /b 1
