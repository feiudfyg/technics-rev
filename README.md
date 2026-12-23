<!-- SPDX-License-Identifier: AGPL-3.0-or-later -->
<!-- Copyright (C) 2026 feiudfyg -->

# Technics Audio Connect reverse engineering

Research project for the firmware acquisition and OTA flow used by the
Panasonic/Technics Audio Connect Android app
(`com.panasonic.technicsaudioconnect`) with Airoha-based headphones.

The repository also contains the **AZ100 Control** Android app, Windows RACE,
OTA and parametric-EQ tools, and protocol/firmware notes for the Technics
EAH-AZ100.

## Current status (2026-12-18)

- **Headset:** the current unit is an EAH-AZ100 at `BC:3E:0B:35:AD:61` with
  CSIP peer `BC:3E:0B:35:AD:52`, running stock `JNZ1ZE 1.040`. The original
  unit (`BC:3E:0B:20:46:3C`) was used for the 1.030/1.040 OTA, downgrade,
  flash-dump and EQ experiments; it did not boot after a modified LHDC test
  image and was replaced under warranty. Other notes use that old address only
  for historical test records.
- **Firmware:** stock 1.040 reflash, 1.040-to-1.030 downgrade and the TWS
  two-pass OTA flow were verified with `tools/win_ota.py`. The AES key/IV was
  recovered from the 1.030 bootloader and decrypts both 1.030 and 1.040.
  One modified app-only image was committed but did not boot; it is quarantined
  and must not be flashed. See `docs/postmortem-az100-lhdc-flash.md`.
- **Parametric EQ:** the stock UI shows eight sliders, while the firmware PEQ
  accepts up to 15 parametric bands. The pure-Python and Kotlin coefficient
  generators reproduce the vendor library output byte-for-byte. The measured
  bilateral 15-band Harman fits for ANC on/off are stored in factory groups 1
  and 2; custom slots 1-3 are editable. No firmware modification is needed for
  EQ.
- **Android app:** `org.feiudfyg.az100control` is a Material 3 controller with
  the EQ tools, measured response chart, official firmware/voice downloads, and
  AAC/LDAC/SBC/LC3 connection controls.
- **LE Audio:** the OnePlus Ace 5 hardware and stack support LE Audio, and the
  Vector/LSPosed module `org.feiudfyg.az100hook` enables stereo LC3. With the
  headset kept at PANA `LE_AUDIO=1`, LC3 and classic LDAC switch without
  re-pairing; a one-time repair path handles a headset still in classic-only
  mode. See `docs/leaudio-oneplus.md`.
- **LHDC:** the phone-side platform gate is bypassed by the same module, and a
  RAM-only headset SEP patch makes the phone select LHDC V5. The headset still
  rejects `SET_CONFIG` with AVDTP error `0xC1`; no LHDC audio has been decoded.
  The first firmware attempt failed to boot. See
  `docs/a2dp-lhdc-analysis.md` and `docs/lhdc-binary-patch.md`.

## License

Original code, documentation, and measurement/preset data in this repository
are licensed under the **GNU Affero General Public License v3.0 or later**
(`AGPL-3.0-or-later`). If you modify and distribute the work, or make it
available over a network, you must provide the corresponding source code under
the same license.

Panasonic CA certificates, the Gradle wrapper, third-party dependencies, and
untracked firmware binaries are not covered by this license. See `LICENSE` and
`THIRD_PARTY_NOTICES.md`.

## Repository layout

```text
android/                    Material 3 EAH-AZ100 controller app
  README.md                 build, modules, credentials, updates and EQ notes
  app/                      activity, ViewModel, adaptive shell and assets
  core/                     protocol, repository, FOTA, EQ math and models
  core-designsystem/        Material 3 theme and shared components
  feature-*/                home, sound, updates and settings screens
docs/                       reverse-engineering and protocol notes
  protocol.md               RACE framing, FOTA state machine, TWS flow
  firmware.md               metadata server, download and verification
  firmware-format.md        Airoha container, encryption, modding feasibility
  reverse-engineering.md    Technics Audio Connect APK structure and FOTA flow
  security.md               security observations
  az100-ota-test.md         live 1.040 TWS update record
  az100-downgrade-key.md    live 1.030 downgrade and AES key recovery
  az100-modding.md          flash map, NVDM/PANA settings, mod targets
  eq.md                     parametric EQ (up to 15 bands), formats and slots
  codec-flash.md            flash free space and codec feasibility
  lhdc-thirdparty.md        LHDC V5 decoder and third-party firmware path
  lhdc-binary-patch.md      AZ100 stock-firmware LHDC patch plan and result
  a2dp-lhdc-analysis.md     A2DP codec path and LHDC findings
  lhdc-phone-hook.md        phone-side LHDC hook, tests and blocker
  leaudio-oneplus.md        OnePlus LE Audio enablement and LC3 switching
  postmortem-az100-lhdc-flash.md
                            failed modified image and lessons learned
  recovery.md               stock firmware, flash dump and NVDM recovery kit
firmware/                   local firmware cache (binaries ignored by git)
  MANIFEST.md               sizes and hashes of the local cache
tools/
  fota_client.py            metadata query/download CLI
  fw_package.py             Airoha firmware container parser/validator
  recovery_check.py         verify stock firmware and local recovery images
  race_proto.py             RACE framing, IDs, CRC8
  win_ota.py                Windows RFCOMM query/update PoC
  lsposed_lhdc/             Vector/LSPosed LHDC + LE Audio module
  peq_math.py               FOSS Airoha PEQ coefficient generator
  peq_gen.py                RACE PEQ payload generator
  win_eq.py                 Windows EQ sender / NVDM slot tool
  probe_live.py             raw RACE reply dumper
  RfcommBridge/             C# WinRT Bluetooth RFCOMM bridge
  certs/sdmcacert.pem       Panasonic appliance CA used by the app
artifacts/                  local APK, decompiled work, packet plans (ignored)
work/                       raw APK extraction and local experiments (ignored)
```

The original APK and extracted/decompiled files are not tracked. Firmware
binaries are also excluded from git; `firmware/MANIFEST.md` records their
hashes and marks the quarantined test image.

## Requirements

- Windows 10/11 with a Bluetooth adapter
- .NET SDK 11 (for `RfcommBridge`)
- Python 3.11+; `requests` is required by `fota_client.py`
- For the Android app: JDK 21 and an Android SDK with `platforms;android-37.1`
  (see `android/README.md`)

Only the firmware cache and RFCOMM tools need Python; the Android app computes
PEQ coefficients in Kotlin and needs no native PEQ library.

## Build the RFCOMM bridge

```powershell
dotnet build tools\RfcommBridge\RfcommBridge.csproj -c Release
```

The bridge must be paired with the headphones in Windows first. It exposes:

```text
RfcommBridge list <mac>
RfcommBridge bridge <mac> [uuid]
```

`win_ota.py` and `win_eq.py` start the bridge in `bridge` mode automatically.
`probe_live.py` dumps raw RACE replies useful for new firmware or model
variants.

## Read the headset

```powershell
python tools\win_ota.py list  --mac <headset-mac>
python tools\win_ota.py query --mac <headset-mac>
```

`query` reads the agent side, both battery levels, both firmware versions, the
TWS FOTA state and the staging partition. It does not write to the device.

## Firmware metadata and downloads

The vendor endpoint uses HTTP Digest credentials that are hardcoded in the
stock APK. They are **not** committed here. Create a local credentials file:

```powershell
Copy-Item tools\credentials.example.json tools\local_credentials.json
# fill in the V1..V5 digest user/password values
```

Alternatively set `TECHNICS_FOTA_CREDS` to the path of a JSON file with the
same shape. Then:

```powershell
python tools\fota_client.py list
python tools\fota_client.py fw EAH-AZ100G --no-download
python tools\fota_client.py fw EAH-AZ100G
```

`tools/local_credentials.json` is ignored by git. The retail suffix `G` is
accepted as an alias; the server tag is `EAH-AZ100`.

The Android updater and repository tools verify the expected size, CRC32,
header SHA-256 and whole-file SHA-256 before writing. The stock app verifies
the container header SHA-256 during download and does not check the XML CRC32.
See `docs/firmware.md` for the metadata and version-decision logic.

## OTA tools

`plan` only prints the RACE byte stream and does not open Bluetooth:

```powershell
python tools\win_ota.py plan `
  --file firmware\EAH-AZ100_SW1.040_market_release.bin `
  --agent 0x08000000 --partner 0x08000000
```

The real update command is:

```powershell
python tools\win_ota.py update `
  --mac <headset-mac> `
  --file firmware\EAH-AZ100_SW1.040_market_release.bin
```

The update command verifies the package, checks the live FOTA partition, queries
the real partition addresses, erases/programs the agent, runs integrity checks
and commits. If the partner does not reach state 785, it performs a role switch,
reconnects and repeats the write for the other side. This two-pass path was
exercised on an EAH-AZ100 for stock 1.030 and 1.040.

Use `--preflight` first to validate the file, model, battery, idle state and
partition without writing anything. The package and OTA tools reject any
MOVER_INFO target that overlaps the partition table or bootloader ranges
`0x0..0x13000` or `0x08000000..0x08013000`.

Android app flashing ports the same two-pass flow. The voice package uses the
same Airoha FOTA container, but its in-app flash path has not been separately
validated on hardware.

## Custom parametric EQ

The stock UI has 8 sliders, but the firmware PEQ is parametric and accepts up
to 15 bands; 16-band requests time out. A FOSS coefficient generator
(`tools/peq_math.py` and the app's `PeqEngine.kt`) produces the same fixed-point
payload as the vendor library and sends it over RACE 3587. This does not modify
firmware.

Realtime (volatile) from Windows:

```powershell
python tools\win_eq.py --mac <headset-mac> `
  --bands '[["low_shelf",100,-6,0.7], ["peaking",1000,6,2.0]]'
```

Save to custom slot 3 and switch to it:

```powershell
python tools\win_eq.py --mac <headset-mac> --save-slot 3 --activate `
  --bands '[["peaking",1000,6,2.0], ["peaking",2000,-4,2.5]]'
```

The tool backs up the old slot first. Realtime EQ is volatile; a power cycle
restores the stored preset. The Android app handles 15-band two-earbud writes,
including the role-switch path required for coefficient blobs longer than 1000
bytes; relay command 3329 times out on a 1244-byte write. See `docs/eq.md` for
the payload/NVDM formats, built-in slots and restore instructions.

## Android controller app

The `android/` project is a personal Material 3 controller for the EAH-AZ100.
It provides the RACE/PANA controls, a 15-band parametric EQ with a FOSS
coefficient generator and measured response chart, measured ANC-on/off presets
in factory groups 1/2, writable custom slots C1-C3, and an Updates tab for the
official stock 1.030/1.040 firmware and Japanese voice-guidance package. Each
download is checked against its expected size, CRC32 and SHA-256 hashes before
the TWS FOTA transfer starts.

The FOTA implementation is a Kotlin port of the hardware-tested
`tools/win_ota.py` flow. Build instructions, credential setup and the
LE Audio/LC3 notes are in `android/README.md`.

## Firmware container and research notes

The downloaded `.bin` is an Airoha FOTA container: a 0x100-byte header, TLV
metadata, and an AES-CBC encrypted LZMA blob. Current Technics packages use
`LZMA_AES` with SHA-256 integrity. The container has no RSA signature. The
vendor AES key/IV is not in the app or metadata, but it is stored in the
bootloader and was recovered through the 1.030 read interfaces. The same key
decrypts 1.030 and 1.040. See `docs/firmware-format.md` for the format and
`docs/az100-downgrade-key.md` for the recovery test.

Inspect a package:

```powershell
python tools\fw_package.py firmware\EAH-AZ100_SW1.040_market_release.bin `
  --crc32 2be1eadc
```

The parser validates the header SHA-256, padding, TLV layout, section chain and
optionally the XML CRC32. With the recovered key/IV, `--decrypt` also unpacks
and validates every section:

```powershell
python tools\fw_package.py firmware\EAH-AZ100_SW1.040_market_release.bin `
  --decrypt --key 61736e793578747378627662367a6971 `
  --iv 6e7437396c773774706d64373071736f `
  --out work\az100.raw --extract work\az100_sections
```

The stock 1.030 bootloader has no rollback rejection for 1.030 and exposes RACE
`0x1680` RAM reads plus full-flash `1027` reads; 1.040 removes those read
interfaces without rotating the encryption key. A 1.030 downgrade was verified
on the original unit. See `docs/az100-downgrade-key.md`.

## Codec and platform notes

The AZ100 officially supports SBC, AAC, LDAC and LC3. aptX is absent. LHDC
appears only as a generic vendor-codec descriptor and a CIE table entry in the
stock firmware; it is not advertised and no decoder path is enabled. See
`docs/codec-flash.md` for the flash map and evidence, and
`docs/lhdc-thirdparty.md` for the decoder/SDK route.

The phone-side LHDC gate is patched by `tools/lsposed_lhdc` (module
`org.feiudfyg.az100hook`), which enables local LHDC V3/V5 initialization. A
RAM-only patch of the live A2DP SEP at `0x0423B4BC` makes the phone select LHDC
V5, but the headset rejects the stream with AVDTP `0xC1`. The first app-only
1.030 image replaced LDAC with LHDC V5 and did not boot after commit; the
likely cause is non-stock LZMA properties in the repacked container. The image
is quarantined. See `docs/a2dp-lhdc-analysis.md`,
`docs/lhdc-phone-hook.md`, `docs/lhdc-binary-patch.md` and
`docs/postmortem-az100-lhdc-flash.md`.

## Safety

- Do not interrupt an update once it starts.
- Use a charged headset and a stable Bluetooth link.
- Disconnect the phone app and other audio links first.
- Verify the firmware model and version before writing.
- Treat the update command as capable of bricking the device.
- Never flash `EAH-AZ100_SW1.030_LHDC_test.bin` or any image derived from it.
