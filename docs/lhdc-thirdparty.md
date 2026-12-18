<!-- SPDX-License-Identifier: AGPL-3.0-or-later -->
<!-- Copyright (C) 2026 feiudfyg -->

# LHDC V5 on a third-party AZ100 firmware

Date: 2026-11-22 (status updated 2026-12-18)

Target: Technics EAH-AZ100, Airoha AB1585 (Cortex-M33F + Cadence HiFi5 DSP,
8 MiB flash), firmware 1.030/1.040.

> **Current result:** the decoder fit and source-side analysis remain valid,
> but no working LHDC headset has been built. The phone-side gate is removed by
> the Vector/LSPosed module, and a RAM-only LHDC V5 SEP makes the phone select
> LHDC V5; the headset still rejects `SET_CONFIG` with `0xC1`. One modified
> app-only 1.030 image failed to boot after commit and is quarantined. See
> `docs/a2dp-lhdc-analysis.md` and `docs/postmortem-az100-lhdc-flash.md`.

Short answer: LHDC V5 is now technically feasible. A complete, Apache-2.0
software decoder exists and is small enough for the AZ100. The hard part is no
longer the codec algorithm; it is integrating it into the Airoha Bluetooth
stack, the audio/TWS path and a custom firmware image. The phone/PC side also
has to support LHDC V5; a normal Android app or Windows script cannot add the
encoder to the source's Bluetooth stack.

## 1. Decoder sources

Two independent implementations are available:

1. **AOSP Android 17 Rust decoder** - full source in
   `packages/modules/Bluetooth/system/audio/codecs/lhdcv5`.
2. **WillyBilly06 LHDC-V5-Decoder** - portable C99 implementation, Apache 2.0,
   with A2DP/Bluedroid glue and host/ESP32 tests:
   `https://github.com/WillyBilly06/LHDC-V5-Decoder`.

The C99 version is the better starting point for the AB1585: it is
self-contained, has no ESP-IDF dependency in the decoder math, and was already
run in real time on a 240 MHz ESP32.

A2DP identifiers (confirmed by the decoder's integration layer):

```text
vendor ID   0x0000053A
codec ID    0x4C35
version     1 (LHDC V5)
frame       5 ms
rates       44.1 / 48 / 96 / 192 kHz
bit depth   16 / 24 bit
bitrate     160/256/400/500/900/1000 kbps + Auto
```

The stock AZ100 firmware already contains a vendor-codec descriptor with
`vendor 0x053A / codec 0x4C35`; it has no decoder implementation. This is
consistent with "the Bluetooth stack knows the codec ID, but audio cannot be
decoded."

## 2. Size and CPU budget

The C99 decoder was compiled for Cortex-M33 (`thumbv8m.main`, `-Os`) as a
sanity check:

```text
.text                 26,528 B
.rodata              ~19,400 B
ARM.exidx              ~0.5 KB
total flash          ~46 KB
.bss                 ~13 KB
```

The decoder's own rate-sized workspace is about 10 KB at 48 kHz, 18 KB at
96 kHz and 32.5 KB at 192 kHz, plus a 3 KB fragment buffer and PCM buffers.
The AZ100's application section has a ~77 KB erased hole at
`0x311000..0x32439a`, so the decoder itself fits; integration code and
negotiation tables may push it close, and a repartitioned/expanded app section
is safer.

Reference performance: on a 240 MHz ESP32 (Xtensa LX6, single-precision FPU),
96 kHz/24-bit decode is roughly 1.2 ms per channel per 5 ms frame; 48 kHz is
comfortably real time. The AB1585 Cortex-M33F runs at up to 260 MHz and has an
FPU, so 44.1/48 kHz should be feasible on the M33. 96 kHz is likely tight; use
the HiFi5 DSP for IMDCT or optimize before promising it. 192 kHz should be
treated as DSP-only/experimental.

The C99 decoder needs `exp2f`, `ldexpf`, `powf`, `sinf`, `cosf`, `memcpy`,
`memset`, `malloc/free`; the firmware must provide these or static equivalents.
The host/diagnostic file-I/O paths can be compiled out.

## 3. What the stock firmware already has

- Full flash map: bootloader `0x08003000`, app `0x08122000` (`0x230000`),
  section 0 `0x08013000`, p9 voice ROFS `0x08352000`, section 2 `0x08401000`,
  NVDM and FOTA staging `0x084be000` (`0x342000`).
- AES key/IV and container format; custom images can be decrypted, patched,
  re-encrypted and repacked.
- A2DP codec descriptor and CIE table entry for LHDC V5; no enabled LHDC
  decoder path. Later analysis found LHDC helper functions and an exploratory
  DSP-side `0x4C35` branch, but no decoded audio has been verified.
- 8 MiB flash is full; no spare executable partition. The large erased area is
  the FOTA staging buffer.

If official OTA is abandoned, staging becomes usable for a custom firmware:

```text
app hole              ~77 KiB
p9 voice ROFS         680 KiB (if voice prompts are removed)
section 2             500 KiB (if voice data is removed)
FOTA staging          3.25 MiB
```

That is enough for a decoder, a custom control layer and assets. But the stock
bootloader/linker does not map those areas as application code. Reclaiming
them requires changing the partition table, bootloader or linker script and
the FOTA section map. Keep a full flash dump and a hardware recovery path
before touching the bootloader.

## 4. Integration options

### A. Airoha SDK / EVK firmware (recommended)

The official package is distributed as `IoT_SDK_for_BT_Audio_*_AB158x`
(current public references mention V5.2.0). It is not a public GitHub download:
it is obtained through the MediaTek/Airoha partner portal with an authorized
account, usually under NDA, together with an EVK. The all-in-one installer
contains the ARM GCC toolchain and the Cadence HiFi5 DSP toolchain/license
(`*_float.lic`), so the DSP side is not buildable without that license.

Official route:

- Airoha sales/contact: `https://www.airoha.com/contact` and
  `sales@airoha.com`.
- Distributors/partners that list AB1565/AB1585 SDK/EVK support, for example
  Macnica and WPGA. Ask specifically for the AB158x BT Audio SDK, EVK, Cadence
  DSP license and board-support package.
- If you are an individual, expect to need a company/NDA or to work through a
  design house; leaked SDK copies are not a safe or legal substitute.

Once the SDK is available:

1. Port the C99 decoder to the M33 (or HiFi5) and validate against AOSP/LHDC
   test vectors.
2. Add the LHDC V5 sink CIE to the A2DP SDP/AVDTP codec list.
3. Hook the LHDC payload callback to the decoder and feed PCM into the existing
   DSP/ANC/volume path.
4. Handle TWS: decode on the agent and forward PCM, or forward encoded frames
   and decode on both sides. MCSync timing and clock drift matter.
5. Bring up the AZ100 board: PMU, DAC, mics, touch, sensors, ANC calibration,
   NVDM layout. This is the part that makes "from scratch" expensive.

This gives maintainable source, but requires vendor SDK access and board
documentation.

### B. Binary patch the stock firmware

Keep the stock drivers/calibration and inject the decoder:

1. Use the recovered AES key to decrypt the app section.
2. Compile the decoder for Cortex-M33 and place it in the 77 KB app hole, p9
   (after removing voice prompts), or staging.
3. Find the A2DP LHDC receive callback and the PCM/DSP handoff; patch a branch
   to the decoder. If the stock stack already advertises LHDC, only the decode
   path may be missing.
4. Patch codec negotiation if the descriptor is not actually advertised.
5. Repack the app section, recompute SHA-256/container hashes, encrypt, and
   flash with the custom FOTA/RACE path.

This is the shortest path to a working single device, but it is brittle: no
source, fixed addresses, code caves, TWS/clocking, and a bad patch can brick.
The first modified app-only image failed to boot, likely because the repack
changed the LZMA property byte; treat the path as a research prototype, not a
maintainable product, and never flash without a recovery method.

### C. Full firmware from scratch

Writing a new Bluetooth stack, audio pipeline, ANC and power management for
the AB1585 without the vendor SDK/board support is not realistic. Use option A
if the goal is a real third-party firmware; option B if the goal is a
single-unit proof of concept.

## 5. Source-side requirement (important)

LHDC is negotiated by the **source** Bluetooth stack. A normal Android app
cannot insert an LHDC encoder into the phone's A2DP stack. To use LHDC
end-to-end you need one of:

- a phone with native LHDC V5 support (Xiaomi/Huawei/etc. with the codec
  enabled in the OEM stack);
- a custom Android ROM built from AOSP 17 with the LHDC V5 encoder;
- a custom Bluetooth transmitter/dongle with an LHDC V5 encoder (ESP32-S31,
  Linux/PipeWire, etc.).

Windows has no native LHDC A2DP source. A Windows script can control/flash the
headset and read RACE/PANA, but it cannot make Windows send LHDC without a
custom dongle or Bluetooth stack. Plan the source side before the headset
firmware.

### Android 15 / Magisk / custom kernel

A custom kernel does **not** add LHDC. LHDC is an A2DP userspace codec; the
kernel only carries HCI. Adding it requires the Android Bluetooth stack,
framework codec configuration and the LHDC encoder library, not a kernel
driver.

On Android 15 the Bluetooth stack is a Mainline module/APEX
(`com.android.btservices`). A Magisk module can overlay some system files, but
replacing or patching a signed/verified APEX and its native libraries is
fragile and version-specific. It also needs SELinux/AVB handling. A Magisk
module is viable only if you already have a matching patched Bluetooth
stack/APEX; it is not a simple "install LHDC" module.

Realistic source-side routes:

1. Check whether the OEM ROM already exposes LHDC (some MediaTek/Qualcomm
   phones do). Use the developer options Bluetooth codec selector or
   `dumpsys bluetooth_manager` while connected.
2. Build a custom Android 15/17 ROM with the AOSP 17 LHDC V5 encoder and the
   framework codec entries. This is the clean route.
3. Use a phone with native LHDC V5 support.
4. Build a separate LHDC transmitter/dongle; keep the Android app for headset
   control only.

Magisk is useful for overlaying an already-built matching library or for
research on a test device, not for inventing codec support from scratch.

## 6. Suggested bring-up order

1. **Backup/recovery**: full 8 MiB dump, NVDM backup, known-good 1.030/1.040
   packages, and a hardware recovery method. Do not start with the bootloader.
2. **Host decoder**: build the C99 decoder on PC, decode captured/known LHDC V5
   frames, verify PCM. Use AOSP or a phone with LHDC to generate vectors.
3. **Cortex-M33 build**: compile with `-Os`, measure flash/RAM, run on an AB1585
   EVK if available. Profile 48 kHz first, then 96 kHz.
4. **A2DP integration**: advertise the LHDC V5 CIE, implement the payload
   callback, feed PCM into the stock audio path. Test with one earbud before
   TWS.
5. **TWS/ANC/clocking**: add partner synchronization, buffer/clock-drift
   handling and ANC/volume integration.
6. **Custom app/tools**: extend the existing RACE/PANA/OTA/EQ tooling for
   codec selection, logs, firmware update and recovery.

## 7. Licensing

The C99 decoder is Apache 2.0, but that does **not** grant rights to the LHDC
codec itself, which is Savitech proprietary technology. Personal research and
interoperability work is one thing; distributing a product with LHDC may
require a Savitech license. Treat this as a legal/business question separate
from the source code license.

## 8. References

- C99 decoder and A2DP glue:
  `https://github.com/WillyBilly06/LHDC-V5-Decoder`
- LHDC V5 encoder:
  `https://github.com/WillyBilly06/LHDC-V5-Encoder`
- AOSP Rust LHDC V5 codec:
  `https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/heads/android17-release/system/audio/codecs/lhdcv5`
- Savitech AOSP integration (libraries not public):
  `https://gitlab.com/savitech-lhdc/savitech-lhdc-codec-aosp-14.0.0r19`
- A2DP vendor codec definitions (BlueZ/BlueALSA):
  `https://github.com/arkq/bluez-alsa/blob/master/src/a2dp-lhdc.c`
