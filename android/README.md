<!-- SPDX-License-Identifier: AGPL-3.0-or-later -->
<!-- Copyright (C) 2026 feiudfyg -->

# AZ100 Control

Personal Material 3 controller for the Technics EAH-AZ100.

## Build

`local.properties` must contain the Android SDK path and the FOTA digest
credentials:

```properties
sdk.dir=E:\\CodeProjects\\android-sdk
TECHNICS_FOTA_USER=<user>
TECHNICS_FOTA_PASS=<password>
```

The values are injected as `BuildConfig.FOTA_USER` / `FOTA_PASSWORD`; the file
is git-ignored. Build with the project Gradle wrapper:

```powershell
.\gradlew.bat :app:assembleDebug
.\gradlew.bat :app:assembleRelease
```

The release APK is at `app\build\outputs\apk\release\app-release.apk`.
It is minified with R8 and signed with the local debug key so it can update
over the debug install on the same machine.

The build uses AGP 9.5.3 with built-in Kotlin and compileSdk 37.1
(`platforms;android-37.1`).

## Official updates

The Updates tab downloads these vendor files over HTTPS with Digest auth and
the Panasonic CA bundled in `assets/sdmcacert.pem`:

- firmware 1.030:
  `EAH-AZ100_SW1.030_market_release.bin`
- Japanese voice guidance:
  `VoiceGuidance_AZ100_JA_01.00.bin`

Each file is checked for expected size, CRC32, header SHA-256, and whole-file
SHA-256 before any RACE command is sent. The updater then uses the same
two-pass TWS FOTA flow validated by `tools/win_ota.py`: query battery/state/
partition, erase the staging area, program the package in 256-byte pages,
verify, role-switch if needed, commit, and reconnect.

Both earbuds must be above 70%. Do not disconnect or leave the app during a
transfer. A failed transfer can leave the headset unusable.

## EQ

`ANC on` and `ANC off` select factory groups 1 and 2, which hold the measured
bilateral Harman fits (15 bands, -7.5 dB preamp). They are read-only in the
app; `BuiltInPresets.kt` stores both curves for the response preview.
C1-C3 are writable custom slots supporting 1-15 parametric bands. Coefficients
are generated in pure Kotlin by `PeqEngine.kt`; no vendor native library is
bundled or loaded. Saving writes NVDM on both earbuds, verifies both readbacks
(prefix for the 1000-byte RACE read limit), then reloads the group.
Coefficients longer than 1000 bytes use RACE 3287 role switch to write the
partner directly because relay 3329 cannot carry them.

## LE Audio / LC3

The connection chips can request LC3. On the OnePlus Ace 5 this requires the
Vector/LSPosed module described in `../docs/leaudio-oneplus.md`. The app reads
PANA GET 89 and keeps the headset at `LE_AUDIO=1`, so normal LC3 <-> LDAC
switches only change the phone's Bluetooth profile policy and reuse both
existing bonds. The repair broadcast is used once only if the headset is still
in classic-only mode (`LE_AUDIO=0`). The module auto-confirms the main bond and
the CSIP peer bond so both ears play LC3 and Android shows a single device.

Switching back to LDAC/AAC/SBC writes only `A2DP_OPTION` (over SPP or the RACE
GATT fallback when SPP is gone), then waits for classic A2DP and reconnects
SPP with retry. SPP is briefly unavailable during a profile switch; the app
closes the stale socket and retries automatically, showing Connect only if it
still cannot reconnect.
