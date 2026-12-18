<!-- SPDX-License-Identifier: AGPL-3.0-or-later -->
<!-- Copyright (C) 2026 feiudfyg -->

# APK reverse-engineering notes

## Target

- APK: `Technics Audio Connect - v5.0.1.apk`
- Package: `com.panasonic.technicsaudioconnect`
- Panasonic/Technics share most of the codebase under `com.panasonic.audioconnect`
- Decompiled with jadx 1.5.7; FOTA is implemented in Java, not native code.

The raw APK, `work/` extraction and the jadx output are kept locally but are
ignored by git.

## Hardware generations

`Constants.getUnitVersion` maps models to a generation, which selects the MMI,
transport and FOTA implementation:

| Generation | Models | FOTA implementation |
|---|---|---|
| V1 | EAH-AZ70 | old `AirohaLink` + `AirohaRaceOtaMgr` |
| V2 | EAH-A800, EAH-AZ60, EAH-AZ40 | `DeviceFotaAiroha2` -> `AirohaFotaMgr1568` |
| V3 | EAH-AZ80, EAH-AZ60M2, EAH-AZ40M2 | `DeviceMmiAiroha3`; GATT if LE Audio else SPP |
| V4 | EAH-AZ100 | `DeviceMmiAiroha4`; GATT if LE Audio else SPP |
| V5 | EAH-A1000 | `DeviceMmiAiroha5`; GATT if LE Audio else SPP |

Regional suffixes (`G`, `E`, `P`, ...) collapse to one model type. The FOTA
server tag is the normalized model name, for example `EAH-AZ100`.

## Relevant classes

- `DeviceManager.confirmAirohaFwVersion` — metadata check/cache
- `AsyncFileDownload` — firmware download and SHA256 header check
- `FwUpdatePromoteManager` — change-log promotion and forced checks
- `DeviceFotaConstants` — model table, battery limits, single-FOTA conditions
- `DeviceFotaAiroha2` / `DeviceSingleFotaAiroha2` — V2+ FOTA wrappers
- `AirohaFotaMgr1568` — libfota1568 state machine
- `FirmwareUpdateDialogFragment` — user-facing update entry
- `DeviceInfoFragmentZui.startFota` — starts transfer with model as transfer id
- `FotaManager` — download/transfer/commit dialogs

## Transport selection

`DeviceMmiAiroha3/4/5` normally uses the Airoha GATT service when LE Audio is
connected. Before OTA, `FirmwareUpdateDialogFragment` calls `reconnectSpp()`:
disconnect, switch `mBdAddress` to `edrAddress`, reconnect Classic SPP, then
start the FOTA manager. This is why the Windows PoC only needs RFCOMM.

## UI flow

1. Device info screen has acquired model, version and battery.
2. `startFota` sets `transferType=FIRMWARE`, `transferId=model`, calls
   `fotaDoTransfer(isTws)` and opens the transfer dialog.
3. The firmware dialog compares the downloaded package with the latest version,
   reconnects SPP when needed, and calls the transfer.
4. `FotaManager` owns download, transfer and commit dialogs, plus voice
   guidance downloads.

## Native libraries

The stock APK's native libraries are for ANC, PEQ, logging and similar
features. FOTA framing, state handling and download logic are Java.
`liblinker`'s `GeneralHost` wraps the transport but still sends raw RACE
frames. This repository replaces the vendor PEQ library with the FOSS
coefficient generator in `tools/peq_math.py` and the app's `PeqEngine.kt`; see
`docs/eq.md`.

## Reproducibility

The Python tooling in `tools/` reimplements the observed framing and sequence.
`tools/probe_live.py` dumps raw replies, which is useful when a new firmware or
model changes the response layout. The Windows RFCOMM bridge lives in
`tools/RfcommBridge`; protocol details are in `docs/protocol.md` and the
metadata/download flow in `docs/firmware.md`.
