# Printer connection and readiness

## Prepared update · 2026-12-31

**0.3.11 (code 15)** is built locally as `.build/Voron-Pixel.apk`. Its package
name and signing certificate match the archived APK from the installation
below. Update in place to retain app data. The phone build disables debugging,
including the emulator endpoint override and Android `run-as`. The separate
`.build/Voron.apk` remains available for development.

This update has only been checked on desktop. When the phone is available for
testing, check **More → Startup** for **Voron 0.3.11 · Pixel**, allow local
network access and verify the existing printer address and fresh readings.
Keep the current launcher and PIN. No printer motion is needed for this check.

## Last verified installation · 0.3.10

The development Pixel 10 was running Voron **0.3.10 (code 14)**. Its installed APK
matches the verified build. The previous 0.3.3 APK is backed up outside Git at
`%LOCALAPPDATA%/VoronPanel/deployment-backups/2026-11-12/`.
Existing app data and the saved connection were preserved. The PIN, launcher
and Linux setup were not changed.

The app uses the actual printer at `http://10.1.39.216:7125`, without the emulator's
debug fixture override. The simulator remains isolated on its loopback fixture.

From this Windows PC, the actual Pixel gateway at `http://10.1.39.231:8765` passed:

- Authenticated live printer telemetry, with Klipper ready and no Moonraker warnings.
- All required custom macros and status objects, including Load/Unload,
  compensated Level, and front/rear calibration.
- Heater-limit compatibility for PLA 200/60 and ABS 240/100 presets.
- Listing all 32 stored G-code files.
- Uploading a unique comment-only file with `print=false`, exact read-back,
  and deletion of that temporary file. No print was started.
- Rejection of an unauthenticated request with HTTP 401.
- Gateway availability while Android is locked, after the app update/relaunch.

The printer stayed in standby with nozzle and bed targets at zero. No G-code command,
homing, probing, heating, print start, firmware change or printer restart was sent.
See the sanitized [readiness receipt](evaluation/printer-readiness.json).

Repeat the non-actuating checks from this workspace with:

```powershell
python pixel-panel/tests/check_printer_readiness.py --serial 66270DLCR002RH --upload-check
```

The test keeps the gateway key in memory and never prints or records it. It
requires the development APK's existing `run-as` access and the phone's Wi-Fi.

## Use now on the current LAN

Unlock the Pixel and open **Voron**. The Home screen should show the real nozzle
and bed readings and Ready. Axes are currently unhomed, so home them only after
clearing the machine. Load/Unload automatically heat to the selected material
temperature; manual Feed/Retract require a hot nozzle. Level refreshes the
compensated heightmap. Paper calibration remains under More / Maintenance.

For Orca, choose Moonraker and the phone address above; get the private API key
from Voron's Connection / Orca connection screen. Existing slicer profiles have
not been changed. The phone's DHCP address can change. The direct Pi URL above
also remains available. Stop local sharing in the app to stop its gateway;
the Pi continues executing an existing print independently.

## Remaining acceptance checks

At the previous check, the phone was unlocked. Home and Prepare were checked against the live printer;
Feed/Retract padding now fits the real phone's safe margins. Authenticated live
camera frames were verified over LAN, then the camera was stopped with the light
off. No camera image was saved. The saved encrypted unlock credential verifies;
no PIN or credential change was needed. The earlier unlock helper failure has
not been retested through a new lock/unlock cycle.

Leo explicitly limited printer tests to read-only. No homing, Level, heating,
filament motion, print start or service restart has been performed. The earlier
comment-only upload round trip passed on 0.3.9; the 0.3.10 follow-up used GETs only.

Portable operation is not signed off: connect the intended dedicated phone to
the Pi over USB, prove tethering and an actual offline hotspot client, measure
charging under screen/camera load, and verify cold-start/network recovery on
that dedicated setup. Do not reboot or change this development Pixel's PIN,
launcher or Linux session for those checks. Never automatically resume a print.

Until those checks pass, this is verified LAN communication and an installed
app, not a fully validated portable printer deployment.
