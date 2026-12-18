<!-- SPDX-License-Identifier: AGPL-3.0-or-later -->
<!-- Copyright (C) 2026 feiudfyg -->

# LHDC binary-patch plan: AZ100 + OnePlus Ace 5

Date: 2026-11-22 (status updated 2026-12-18)

> **Update:** live phone testing and IDA analysis are recorded in
> `docs/a2dp-lhdc-analysis.md` and `docs/lhdc-phone-hook.md`. The stock
> firmware does not advertise LHDC; the CIE is at VA `0x082EA991` (file offset
> `0x1C8991`), and the A2DP option builder at `0x0817F294` has no LHDC branch.
>
> **Current result:** a RAM-only LHDC V5 SEP makes the phone select LHDC V5,
> but the headset rejects `SET_CONFIG` with `0xC1`. The first app-only 1.030
> test image (section 6) passed offline and OTA checks, was committed, and did
> not boot. It is quarantined; do not flash it. The replacement unit is
> `BC:3E:0B:35:AD:61` on stock 1.040. No LHDC audio decode has been verified.

Source device: OnePlus Ace 5 (PKG110), Android 15 / ColorOS 15. Official
specification lists **LHDC 5.0**; developer options expose LHDC. This matches
the AZ100 stock firmware's LHDC V5 vendor codec descriptor
(`vendor 0x053A`, codec `0x4C35`) and the C99 decoder.

Target: keep the stock AZ100 firmware (drivers, ANC, calibration, TWS) and
inject an LHDC V5 decoder plus the missing A2DP/audio glue.

## 1. First test: does the stock firmware advertise LHDC?

Before writing anything, capture what the current AZ100 does with an LHDC
phone:

1. On the phone, enable Developer options -> **Bluetooth HCI snoop log**.
2. Pair the AZ100, make sure LE Audio is off, and play music over classic
   Bluetooth.
3. In Developer options -> **Bluetooth audio codec**, select LHDC / LHDCV5.
4. Note whether:
   - audio keeps playing and the codec stays LHDC;
   - audio is silent but the codec shows LHDC;
   - the phone immediately falls back to AAC/LDAC/SBC.
5. Capture:
   - `adb shell dumpsys bluetooth_manager > dumpsys.txt`
   - `adb logcat -d > logcat.txt`
   - `adb bugreport bugreport.zip` (contains btsnoop)

Outcomes:

- **LHDC stays selected, silence**: the stock stack already negotiates LHDC;
  only the decode/PCM path is missing. Patch the receive callback.
- **LHDC falls back**: the stock firmware does not advertise LHDC. Patch the
  A2DP SDP/AVDTP capability table first, then the decoder.
- **LHDC selected but stutters**: decoder/transport exists partially; inspect
  logs before patching.

The btsnoop AVDTP exchange is the authoritative check: look for the LHDC
vendor ID `0x053A`, codec ID `0x4C35`, and the selected configuration.

## 2. Where the patch can live

The 1.030 app section is at flash `0x08122000` (`0x230000`). There is an erased
run at file offset `0x311000..0x32439a`, i.e. virtual address
`0x08311000..0x0832439a`, about 77 KiB.

The C99 decoder compiled for Cortex-M33 `-Os` is about:

```text
.text       26.5 KB
.rodata     19.4 KB
BSS         13 KB
workspace   10 KB @48k / 18 KB @96k / 32.5 KB @192k
```

So the decoder fits in the hole. The remaining glue needs to be small:
codec parsing, frame reassembly, PCM handoff and a few hooks. If it does not
fit, the p9 voice partition (680 KiB) or FOTA staging (3.25 MiB) can be
repurposed, but that requires partition/linker changes.

Before using the hole, verify from the disassembly/linker layout that it is
unused padding and that the app runs XIP from `0x08122000` (the app entry is
Thumb code at that address, consistent with XIP). The section SHA-256 must be
updated after patching.

## 3. Patch structure

```text
stock app code
  A2DP/AVDTP codec table  -> advertise LHDC V5 CIE if needed
  LHDC receive callback    -> trampoline (BL) to injected code
injected code (app hole)
  frame reassembly (3 KB)
  lhdc_dec_* (C99 decoder)
  PCM ring / handoff
  return to stock audio path
```

If the stock stack has no LHDC receive callback, the trampoline can be placed
at the A2DP vendor-codec dispatch point and keyed on vendor/codec ID. If the
stack has a generic vendor-codec path, hook its decode function.

The decoder needs:

- `exp2f`, `ldexpf`, `powf`, `sinf`, `cosf` (or table/soft-float replacements);
- `memcpy`, `memset`, `malloc/free` (or a static workspace allocator);
- a 5 ms frame timer / PCM clock compatible with the stock DSP;
- TWS handling: either decode on the agent and forward PCM, or forward encoded
  frames to the partner and decode on both sides. Test one earbud first.

## 4. Static-analysis next steps

The 2026-11-22 IDA pass has already covered the first items. Use
`docs/a2dp-lhdc-analysis.md` as the current address map.

1. Load the decrypted app section (`section_01_...`) in IDA as ARMv8-M /
   Thumb, base `0x08122000`; set the compiler to GCC `eabi`. If IDA is left in
   Thumb-1 mode, 32-bit Thumb-2 instructions are decoded incorrectly.
2. The LHDC CIE is at VA `0x082EA991` (file offset `0x1C8991`), not
   `0x082EA980`:
   `3A 05 00 00 35 4C 00 98 03 25 04`.
3. `A2DP_OPTION` is read/written by `0x081F0088` / `0x081F0030`. The builder
   `0x0817F294` creates 18-byte records at `0x0423B498` for SBC/AAC/LDAC only.
   LHDC has no branch and no xrefs.
4. **Superseded by live tests:** the advertised SEP comes from the shared-RAM
   record at `0x0423B4BC`; an 11-byte LHDC V5 record made the phone select
   LHDC V5, but the headset's SET_CONFIG validation at `0x08226F38` /
   `0x0817F3CC` / `0x0817F3E8` returned `0xC1`. See
   `docs/a2dp-lhdc-analysis.md` for the recorded addresses and the current
   blocker.
5. Build an advertise-only patch first, then a frame-logging hook, before
   attempting audio decode or TWS; any future image must first pass a
   stock-repack boot test.

## 5. Risks

- The app hole may be padding but not executable under the MPU; verify before
  committing.
- Patching the app invalidates the section SHA-256; repack/re-encrypt the FOTA
  container or write the section directly with the custom flasher.
- No official OTA means no easy recovery; keep a full 8 MiB dump and a
  hardware recovery path. Do not touch the bootloader until the app patch is
  proven.
- TWS, clock drift, ANC and volume path are the likely failure points, not the
  codec math.
- LHDC codec licensing is separate from the Apache-2.0 decoder source.

## 6. Offline 1.030 test image (2026-11-30)

The first app-only image is local (not tracked):

```text
firmware/EAH-AZ100_SW1.030_LHDC_test.bin
size     2,005,344
sha256   df1c9e4894ae3332fbad8f6383db62e431fd1ac15f53138de2b5ab33a281e3a1
crc32    c08f70ce
section1 500064f9eef9f70593641e2539aa5e5b13a8ce421dc0899c7af05ac12d2e42d0
```

It changes only the app section:

```text
0x0817F378  LDAC vendor record IDs -> LHDC 0x053A / 0x4C35
0x0817F3CC  accept LHDC in capability validation
0x0817F3E8  copy LHDC config during SET_CONFIG
0x08182FE4  emit 11-byte LHDC V5 codec info
```

The emitted 18-byte SEP record is:

```text
ff 01 0b 3a 05 00 00 35 4c 30 07 11 40 00 02 00 01 00
```

`A2DP_OPTION` must remain `0x11` (AAC + vendor codec), otherwise the builder
does not reach the vendor record. The stock LDAC record is replaced, so this
is an experiment rather than a dual-codec image.

The image passed offline container checks and the OTA preflight, but the
headset did not boot after commit. SPP and BLE never returned; the original
unit was replaced under warranty, and the current unit is `BC:3E:0B:35:AD:61`
on stock 1.040. The image is quarantined and must not be flashed. The likely
cause is the non-stock LZMA properties (`0x2d` instead of stock `0x5d`) in the
repacked container. See `docs/postmortem-az100-lhdc-flash.md`.
