<!-- SPDX-License-Identifier: AGPL-3.0-or-later -->
<!-- Copyright (C) 2026 feiudfyg -->

# Technics Audio Connect reverse engineering

Research project for the firmware acquisition and OTA flow used by the
Panasonic/Technics Audio Connect Android app (`com.panasonic.technicsaudioconnect`)
with Airoha-based headphones.

## License

Original code and documentation in this repository are licensed under the
**GNU Affero General Public License v3.0 or later** (`AGPL-3.0-or-later`).
If you modify and distribute the work, or make it available over a network,
you must provide the corresponding source code under the same license.

The proprietary vendor library `libnative-peq.so`, Panasonic CA certificates,
Gradle wrapper, third-party dependencies, and untracked firmware binaries are
not covered by this license. See `LICENSE` and `THIRD_PARTY_NOTICES.md`.

Status: read-only RACE queries and a full TWS reflash of EAH-AZ100 1.040 have
been verified on real hardware. The first transfer needed the partner
role-switch recovery path; the second pass committed successfully. See
`docs/az100-ota-test.md`.

A 1.030 downgrade was also verified. On 1.030, RACE `0x1680` and full-flash
`1027` reads work again; this exposed the hardcoded AES key/IV in the
bootloader. The same key decrypts both 1.030 and 1.040 packages. See
`docs/az100-downgrade-key.md`.

A full 8 MiB flash dump is cached locally. The customer settings are stored in
NVDM and exposed through PANA RACE commands; volume cap, multipoint and LE
Audio writes have been tested and reverted. See `docs/az100-modding.md`.

LE Audio is supported by the OnePlus Ace 5 hardware and ColorOS Bluetooth
stack, but the vendor gates the per-device UUID and connection policy. The
Vector/LSPosed module now adds the vendor interop entry and brings up a
working LC3 link with the EAH-AZ100. See `docs/leaudio-oneplus.md`.

Phone-side LHDC work is in progress. A Vector/LSPosed module patches the native
`oplus_btif_lhdc_codec_is_supported` gate in `com.android.bluetooth` and makes
the phone initialize LHDC V3/V5. The headset's `0xC1` SET_CONFIG rejection is
traced to the ARM vendor-codec validator. A first app-only 1.030 image
replaced the LDAC SEP with LHDC V5, but it did not boot after commit and the
unit was sent for warranty service. The image is quarantined; see
`docs/postmortem-az100-lhdc-flash.md`. Do not flash it.

The stock firmware and NVDM recovery images are described in
`docs/recovery.md` before any patched-firmware flash. The package and OTA tools
reject any MOVER_INFO target in the partition-table/bootloader ranges
`0x0..0x13000` or `0x08000000..0x08013000`.

## Android controller app

The `android/` project is a personal Material 3 controller for the EAH-AZ100.
It includes the RACE/PANA controls, parametric EQ (up to 15 bands) through the bundled
PEQ JNI library, and an Updates tab that downloads the official stock 1.030
firmware and Japanese voice-guidance package from Panasonic's server. Each
download is checked against its expected size, CRC32 and SHA-256 hashes before
the TWS FOTA transfer starts.

The FOTA implementation is a Kotlin port of the hardware-tested
`tools/win_ota.py` flow. The 1.030 firmware path was validated on hardware; the
voice package uses the same Airoha FOTA container and has not been separately
flashed. Build instructions and the ignored credential configuration are in
`android/README.md`.

## Current status (2026-12-15)

The AZ100 test unit was returned from warranty service and is on stock 1.040
firmware. LE Audio/LC3 is active on the OnePlus Ace 5 through the LSPosed
module, with stereo playback, automatic SPP recovery, and LC3/LDAC switching
without re-pairing verified; a one-time auto-pairing path remains for a headset
still in classic-only mode. Android shows the headset battery in both LDAC and
LC3. The app-only LHDC image remains
quarantined; do not flash it. The stock recovery kit, protocol tools, EQ tools
and reverse-engineering notes remain valid.

## Layout

```text
android/                    Material 3 EAH-AZ100 controller app
  README.md                 build, credentials and official-update notes
docs/                       reverse-engineering and protocol notes
  protocol.md               RACE framing, FOTA state machine, TWS flow
  firmware.md               metadata server, download and verification
  firmware-format.md        Airoha container, encryption, modding feasibility
  az100-ota-test.md         live 1.040 TWS update record
  az100-downgrade-key.md    live 1.030 downgrade and AES key recovery
  az100-modding.md          full flash map, NVDM/PANA settings, mod targets
  eq.md                     parametric EQ (up to 15 bands) and factory-slot mods
  codec-flash.md            flash free space and LHDC/aptX feasibility
  lhdc-thirdparty.md        LHDC V5 decoder and third-party firmware path
  lhdc-binary-patch.md      AZ100 stock-firmware LHDC patch plan
  a2dp-lhdc-analysis.md     stock A2DP codec path and LHDC findings
  lhdc-phone-hook.md        Vector/LSPosed phone hook and current blocker
  leaudio-oneplus.md        OnePlus LE Audio support and LSPosed enablement
  postmortem-az100-lhdc-flash.md
                            failed app-only LHDC test image and lessons
  recovery.md               stock firmware, flash dump and NVDM recovery kit
  security.md               security observations
firmware/                   local firmware cache (binaries ignored by git)
  MANIFEST.md               sizes and hashes of the local cache
tools/
  fota_client.py            metadata query/download CLI
  fw_package.py             Airoha firmware container parser/validator
  recovery_check.py         verify stock firmware and local recovery images
  race_proto.py             RACE framing, IDs, CRC8
  win_ota.py                Windows RFCOMM query/update PoC
  lsposed_lhdc/             Vector/LSPosed LHDC + LE Audio gate patch
  peq_gen.py                RACE PEQ payload generator (libnative-peq.so)
  peq_emu.py                AArch64 PEQ library emulator
  win_eq.py                 Windows custom-EQ sender / NVDM slot tool
  probe_live.py             raw RACE reply dumper
  RfcommBridge/             C# WinRT Bluetooth RFCOMM bridge
  certs/sdmcacert.pem       Panasonic appliance CA used by the app
artifacts/                  local APK, decompiled work, packet plans (ignored)
work/                       raw APK extraction and decompilation (ignored)
```

The original APK and extracted/decompiled files are intentionally not tracked.
Firmware binaries are also excluded from git; `firmware/MANIFEST.md` records
their hashes.

## Requirements

- Windows 10/11 with a Bluetooth adapter
- .NET SDK 11 (for `RfcommBridge`)
- Python 3.11+ and `requests`

## Build the RFCOMM bridge

```powershell
dotnet build tools\RfcommBridge\RfcommBridge.csproj -c Release
```

The bridge must be paired with the headphones in Windows first. It exposes:

```text
RfcommBridge list <mac>
RfcommBridge bridge <mac> [uuid]
```

`win_ota.py` starts the bridge in `bridge` mode automatically.

## Read the headset

```powershell
python tools\win_ota.py list  --mac <headset-mac>
python tools\win_ota.py query --mac <headset-mac>
```

`query` reads the agent side, both battery levels, both firmware versions, the
TWS FOTA state and the staging partition. It does not write to the device.

## Query/download vendor firmware metadata

The vendor endpoint uses HTTP Digest credentials that are hardcoded in the APK.
They are **not** committed here. Create a local credentials file:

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

`tools/local_credentials.json` is ignored by git.

## OTA PoC

```powershell
python tools\win_ota.py plan `
  --file firmware\EAH-AZ100_SW1.040_market_release.bin `
  --agent 0x08000000 --partner 0x08000000
```

`plan` only prints the RACE byte stream. The real command is:

```powershell
python tools\win_ota.py update `
  --mac <headset-mac> `
  --file firmware\EAH-AZ100_SW1.040_market_release.bin
```

The update command queries the real partition addresses, erases/programs the
agent, runs integrity checks and commits. If the partner does not reach state
785, it performs a role switch, reconnects and repeats the write for the other
side. This path has been exercised on an EAH-AZ100.

Use `--preflight` first to validate the file, model, battery, idle state and
partition without writing anything.

## Custom parametric EQ

The stock UI has 8 sliders, but the firmware PEQ is parametric and accepts at
least 10 bands. The app's own `libnative-peq.so` is used to generate the
coefficients, which are sent over RACE 3587. This does not modify firmware.

```powershell
py -3.12 tools\win_eq.py --mac <headset-mac> `
  --bands '[["low_shelf",100,-6,0.7], ["peaking",1000,6,2.0]]'
```

Save to custom slot 3 and switch to it:

```powershell
py -3.12 tools\win_eq.py --mac <headset-mac> --save-slot 3 --activate `
  --bands '[["peaking",1000,6,2.0], ["peaking",2000,-4,2.5]]'
```

The tool backs up the old slot first. Realtime EQ is volatile; a power cycle
restores the stored preset. See `docs/eq.md` for the payload/NVDM formats, the
10-band test record and restore instructions.

## Codec support

The AZ100 supports SBC, AAC, LDAC and LC3. The 8 MiB flash has no spare
executable partition: the large erased area is the FOTA staging buffer, the
ROFS tail is for voice prompts, and the small application hole is inside the
validated app image. LHDC appears only as a generic A2DP vendor-codec
descriptor, and aptX is absent from the firmware. Neither can be enabled by a
setting. See `docs/codec-flash.md` for the flash map and evidence.

LHDC V5 is different from aptX: an Apache-2.0 portable C decoder exists and
compiles to about 46 KB of flash / 13 KB RAM on Cortex-M33. A third-party
firmware could add it, but needs A2DP/TWS/audio-path integration and a source
device that speaks LHDC. The OnePlus Ace 5's LHDC 5.0 matches the V5 decoder;
see `docs/lhdc-thirdparty.md` for the options and
`docs/lhdc-binary-patch.md` for the stock-firmware patch plan.

A live OnePlus Ace 5 test confirms the stock AZ100 does **not** advertise
LHDC: the phone exposes local LHDC codec types 18/19, but the AZ100's
selectable A2DP capabilities are only LDAC/AAC/SBC, so selection falls back to
LDAC. IDA analysis of the 1.030 app section found the `A2DP_OPTION` builder at
`0x0817F294` creates SBC/AAC/LDAC records only; the LHDC CIE at `0x082EA991`
has no xrefs. See `docs/a2dp-lhdc-analysis.md` for addresses and patch stages.

The phone-side platform gate is now patched live by
`tools/lsposed_lhdc`. This enables local LHDC V3/V5 initialization but does not
make LHDC selectable until the headset advertises a matching SEP. Writing the
headset's app table at `0x082EA980` is not safe through RACE RAM writes; it
resets the headset. See `docs/lhdc-phone-hook.md` for the verified logs and the
next headset-side work.

## Firmware container

The downloaded `.bin` is an Airoha FOTA container: a 0x100-byte header, TLV
metadata, and an AES-CBC encrypted LZMA blob. All current Technics packages use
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

## Safety

- Do not interrupt an update once it starts.
- Use a charged headset and a stable Bluetooth link.
- Disconnect the phone app and other audio links first.
- Verify the firmware model and version before writing.
- Treat the update command as capable of bricking the device.
