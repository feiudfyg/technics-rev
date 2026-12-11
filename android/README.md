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
```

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

## LE Audio / LC3

The connection chips can request LC3. On the OnePlus Ace 5 this requires the
Vector/LSPosed module described in `../docs/leaudio-oneplus.md`. The app writes
PANA `LE_AUDIO` first, sends the repair broadcast to `com.android.bluetooth`,
then waits for the LE Audio profile to report connected. The module also bonds
and auto-confirms the peer earbud so both ears play LC3 and Android shows a
single device entry.

Switching back to LDAC/AAC/SBC sends `A2DP_OPTION` and `LE_AUDIO=0` in one RACE
GATT session when SPP is already gone, then waits for classic A2DP before
reconnecting SPP. The app detects redundant LC3 requests and does not re-pair
again. SPP is temporarily unavailable during either re-pair, but normally
returns after the new bond; the app retries it automatically and offers
Connect if it is not back yet.
