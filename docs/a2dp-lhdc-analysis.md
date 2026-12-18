<!-- SPDX-License-Identifier: AGPL-3.0-or-later -->
<!-- Copyright (C) 2026 feiudfyg -->

# A2DP/LHDC analysis on AZ100 1.030

Date: 2026-11-22 (status updated 2026-12-18)

Scope: determine why the stock AZ100 does not negotiate LHDC with a phone that
supports LHDC 5.0, and identify the firmware path that would need to change.

> **Current status:** the phone-side gate is removed by the Vector/LSPosed
> module (`org.feiudfyg.az100hook`). With a RAM-only LHDC V5 SEP patch at
> `0x0423B4BC`, the phone selects LHDC V5, but the headset rejects AVDTP
> `SET_CONFIG` with `0xC1` (INVALID_CODEC_TYPE). The ARM validation stubs are
> `0x0817F3CC` and `0x0817F3E8`; LHDC helper functions and an exploratory DSP
> branch exist, but no LHDC audio decode has been verified. An app-only 1.030
> test image did not boot after commit and is quarantined; see
> `docs/postmortem-az100-lhdc-flash.md`. The original unit
> (`BC:3E:0B:20:46:3C`) was replaced by `BC:3E:0B:35:AD:61` on stock 1.040.
> Sections below are a chronological record; later tests correct earlier
> assumptions about `0x0423B4BC`.

## Phone-side result

Phone: OnePlus Ace 5 (PKG110), Android 15 / ColorOS 15, official LHDC 5.0.

With the stock AZ100 connected:

- `dumpsys bluetooth_manager` reports the phone's local LHDC capabilities as
  codec types **18** and **19**:
  - type 19: 48/96/192 kHz, 16/24-bit, stereo
  - type 18: 48/96 kHz, 16/24-bit, stereo
- The A2DP state machine's `mCodecsSelectableCapabilities` contains only
  **LDAC, AAC and SBC**.
- Selecting LHDC falls back to LDAC.

This means the headset does not advertise an LHDC sink SEP, so the source
never gets a chance to select it. The patch must first add A2DP capability,
then provide a decoder.

## Firmware image and IDA setup

Decrypted app section:

```text
work/dump/EAH-AZ100_1.030.sections/section_01_src000e5000_dst00122000.bin
VA base  0x08122000
size     0x230000
```

IDA load:

- ARM little-endian, **ARMv8-M**, Thumb
- VFPv5 / FPv5-SP
- no NEON, no MVE, no WMMX, no custom datapath
- compiler `gcc:eabi`, pointer size 4

Without `ARM:ARMv8-M`, IDA decodes 32-bit Thumb-2 instructions as pairs of
16-bit instructions (for example `LDR.W` becomes `BL LR` + `ADDS`). The
decompiler output is then unusable. The IDB in this project was fixed with
`ida_idp.set_processor_type("ARM:ARMv8-M", ...)` and the affected functions
were re-analyzed.

The A2DP code also uses a shared-RAM window around `0x04000000` for codec
records and stream nodes. The initial IDB only had `0x20000000` RAM, so
`0x0423B498` and `0x04250370` were unmapped and their xrefs were invisible.
Adding a `SHARED_RAM` segment `0x04000000..0x04260000` makes those references
resolvable.

## A2DP control path

| Address | Meaning |
|---|---|
| `0x0814A258` | RACE `race_Set_A2dp_Option` entry |
| `0x081F0030` | write NVDM `A2DP_OPTION` |
| `0x081F0088` | read NVDM `A2DP_OPTION` |
| `0x0817F294` | build A2DP SEP/codec records from `A2DP_OPTION` |
| `0x0817F404` | wrapper: build records, set config-changed flag |
| `0x0817F44C` | update codec config, then `sub_8223838` |
| `0x0817F49C` | update codec config (second path), then `sub_8223838` |
| `0x08223838` | A2DP reconfiguration entry; calls `sub_8223650` |
| `0x08223650` | deregister all AVDTP SEPs, reset A2DP role flags |
| `0x08225160` | `bt_avdtp_deregister_sep` list walk |

`A2DP_OPTION` bits observed from the app:

```text
0x01  AAC
0x02  aptX (not present in AZ100)
0x04  aptX LL
0x08  aptX HD
0x10  LDAC
```

Current live value is `0x11` (AAC + LDAC).

### Codec record builder

`sub_817F294` reads `A2DP_OPTION` and fills 18-byte codec records in RAM at
`0x0423B498`. It returns:

```text
out[0] = record count
out[1] = 0x0423B498
out[2] = 0x000F05DC
out[3] = 0
```

Branches:

- option `0`: SBC record only
- option `0x10`: SBC/LDAC path
- otherwise: SBC, optionally AAC (`0x01`), optionally LDAC (`0x10`)

Record helpers:

| Address | Function |
|---|---|
| `0x08182F50` | SBC record (`type 0`) |
| `0x08182F9C` | AAC record (`type 2`) |
| `0x08182FE4` | LDAC record (`type 0xFF`) |

There is **no LHDC branch** and no LHDC record builder.

## LHDC descriptor

The AZ100 firmware contains exactly one LHDC V5 codec-specific information
element:

```text
VA 0x082EA991
3A 05 00 00 35 4C 00 98 03 25 04
vendor 0x053A, codec 0x4C35
```

IDA reports **no code/data xrefs** to `0x082EA8D0..0x082EAA00`, including the
CIE at `0x082EA991`. It is present in the image but not referenced by the
stock A2DP configuration path. It cannot be enabled by changing
`A2DP_OPTION` alone.

## What a patch needs

1. Add an LHDC codec record (or equivalent SEP descriptor) to the builder at
   `0x0817F294`; use the existing CIE and a codec-type value accepted by the
   AVDTP layer.
2. Ensure the record is included in the count and the config-change path runs
   (`0x0817F404` -> `0x0817F44C`/`0x0817F49C` -> `0x08223838`).
3. Find the A2DP encoded-frame dispatch and add an LHDC receive path. The stock
   image has no LHDC decoder.
4. Port the C99 LHDC V5 decoder to the app hole or another executable region;
   handle frame reassembly, PCM handoff and TWS.
5. Repack the section, recompute section SHA-256 and container hashes, encrypt
   and flash only after a full backup.

The minimum useful experiment is an **advertise-only patch**: add the record
without a decoder and verify that the phone's `mCodecsSelectableCapabilities`
contains LHDC. Audio will be silent or fail; that still proves the negotiation
patch is correct.

## SEP/stream findings after adding shared RAM

With `0x04000000..0x04260000` mapped, the `0x0423B498` config buffer has only
one code xref besides the builder: `0x081839B4` writes a single byte to
`0x0423B49E` (record `+6`). No direct code read of the record buffer was found.
It may be consumed by a DMA/audio block or by a path outside the app section.

The `0x04250370` list is an **AVDTP stream-node list**, not the static SEP
capability table:

- `0x082252F4` opens/allocates a 160-byte stream node and manipulates
  `0x04250374`;
- `0x08225160` walks/deregisters the nodes and logs
  `bt_avdtp_deregister_sep`;
- `0x08225AE4` is the AVDTP signaling handler (open/start/suspend/close).

At this point the static SEP/capability source was not identified. Later live
tests (2026-11-29, below) showed that the shared-RAM record at `0x0423B4BC` is
the source of the A2DP SEP advertisement. The `0x04250370` list remains an
AVDTP stream-node list, not a static SEP table.

## Audio codec location

The decrypted `section_00` (`VA 0x08013000`, size `0x10F000`) contains the
audio codec strings:

```text
strm_a2dp
TRIGGER_A2DP_PROCSESS_TIMER
AIR_AAC_init / AIR_AAC_decoder
sbc_init / sbc_frame_header_decode / sbc_frame_decode
_CVSD_Decoder_Init / _CVSD_Decoder
```

There is no LDAC or LHDC decoder string in that section. This section appears
to be the audio/DSP-side firmware, separate from the Bluetooth/AVDTP control
code in section 1. A C99 LHDC decoder placed only in the app hole would still
need a PCM handoff into this audio pipeline, or a DSP-side port.

### Loading section_00 in IDA

IDA's `xtensa.dll` module can load this section as a raw Xtensa image:

```text
idat -A -B -pxtensa -b801300 -Tbinary \
  -o work/section0_xtensa.i64 \
  work/dump/EAH-AZ100_1.030.sections/section_00_src00001000_dst00013000.bin
```

The generic module disassembles standard Xtensa instructions and recognizes
functions that start with `entry`. It does **not** have a Hex-Rays decompiler
for Xtensa, and Cadence HiFi5 custom instructions may show as `.byte`.
Auto-analysis also does not create functions from a raw image; define code at
`entry` addresses manually (for example `0x080193F4`, `0x08019470`,
`0x08019814`) and use `add_func`.

Useful observations from the Xtensa IDB:

- `strm_a2dp` is at `0x08098AD8`; its pointer is stored at `0x080F0DA0`.
- The pointer is referenced by literal-pool entries at `0x080198A4` and
  nearby, used by code around `0x08019B00` as a log/task tag.
- `entry` functions around `0x080193F4..0x08019854` manipulate stream state
  and call shared-memory/dispatch helpers. This is the A2DP audio-side code to
  inspect further.
- Section 00 contains no LDAC/LHDC codec strings; the stock AAC/SBC/CVSD
  decoders are present. LHDC support still requires new decoder code and a
  PCM handoff into this section.

Full HiFi5 analysis needs the Cadence Xtensa/HiFi toolchain or a matching IDA
processor extension; generic Xtensa disassembly is enough to map data and
calls, but not to safely rewrite the audio pipeline.

### A2DP codec dispatch found in section_00

After defining the `entry` functions, IDA resolves the audio-side codec
setup. The stream object is allocated by `sub_805B4C4` (0x5DC bytes) and uses
`+0x40` as the codec type:

- `0x00` = SBC
- `0x02` = AAC
- `0xFF` = vendor codec; on stock firmware this is LDAC

Relevant code:

- `sub_805B8F4` / `sub_805B9CC` set up SBC streams; called from
  `sub_8049C24` / `sub_804A2A0`.
- `sub_805B700`, `sub_805B80C`, `sub_805B58C`, `sub_805B648` are other codec
  stream setup paths. They also write `+0x40` from their codec argument.
- `sub_805C588`, `sub_805C6CC`, `sub_805C714`, `sub_805C794` install the
  codec callback function table at stream offsets `+0xBC..+0xD8`.
- `sub_805C80C`, `sub_805C914`, `sub_805CAC8` are codec-specific frame/bitrate
  helpers. The table at `0x08049974` contains `0x0805BD68`,
  `0x0805C80C`, `0x0805C914`, and `0x0805FB00`.
- `sub_8019B00` calls `sub_805CAC8` and uses `strm_a2dp` as its log tag; this
  is the A2DP audio-side processing function.
- `sub_805BD68` copies codec/stream parameters into the 0x5DC-byte object and
  stores fields at `+0x44/+0x48/+0x4C/+0x50` and callback pointers at
  `+0xA8/+0xAC/+0xC0/+0xC8`.

The callback tables themselves split into two groups. `sub_805C588` installs
section_00 functions (`0x0805C558`, `0x0805C4E4`, `0x0809147C`, `0x0809149C`,
`0x08091468`, `0x0805C51C`); `sub_805C6CC` installs `0x0805C5CC`,
`0x0805C608`, `0x080914A4`, `0x080914AC`, `0x080914B4`, `0x0805C690`.
`sub_805C714` and `sub_805C794` instead install shared-RAM callbacks:
`0x04706434`, `0x04706494`, `0x04703238`, `0x047064BC`, `0x0470657C` (plus
section_00 trampolines `0x0805C74C`, `0x0805C768`, `0x0805C7C0`,
`0x0805C7DC`). The shared-RAM group is the vendor/LDAC handoff to the other
audio core/DSP; the section_00 group is the local SBC/AAC path.

There is no vendor-ID branch for LHDC in this dispatch: all `0xFF` streams go
to the stock vendor (LDAC) path. An LHDC port therefore needs a new codec
branch, a decoder, and a callback table entry; advertising LHDC alone would
route the bitstream into the LDAC decoder and fail.

## HiFi5 toolchain and LHDC capability branch (2026-11-23)

A matching Xtensa/HiFi5 disassembler is now built from binutils 2.41 plus the
R128 HiFi5 overlay (`work/vendor/hifi5/binutils-build`). `objdump` decodes the
reset vector and the A2DP codec setup correctly and agrees with IDA at
`0x0805B700`. The full section_00 disassembly is
`work/vendor/hifi5/section0_hifi5.asm`.

The HiFi5 disassembly exposes a codec branch that the earlier generic-Xtensa
pass missed:

```text
08049A20  l16ui a7, a3, 68        ; codec/vendor field at +0x44
08049A29  bnei  a7, 1, 08049A2F
...
08049A2F  movi  a8, 53
08049A33  addmi a8, a8, 0x4c00    ; a8 = 0x4C35 (LHDC codec id)
08049A36  beq   a7, a8, 08049A3C
08049A3C  l32r  a8, 0x04702728
08049A3F  callx8 a8
08049A42  ...                       ; log/status path
```

`0x4C35` is the LHDC codec id. The branch calls the DSP-side `0x04702728`
setup routine, so at least part of the audio firmware is prepared for LHDC.
This is not yet proof that a complete decoder is present, but it makes an
advertise-only experiment worthwhile.

The ARM-side A2DP capability builder is at `0x0817F294`. Its LDAC branch is:

```text
0817F36A  movs r3, #0x3c
0817F36C  movs r2, #0x7
0817F36E  movs r0, #0x12
0817F370  strd r3, r2, [sp]
0817F374  mla  r0, r0, r4, r7
0817F378  movs r3, #0xaa          ; LDAC codec id
0817F37A  movw r2, #0x12d         ; Sony vendor id
0817F37E  movs r1, #1
0817F380  bl   0x08182FE4        ; vendor codec capability writer
```

A minimal experiment replaces the LDAC capability with LHDC:

```text
0817F378: f6 44 35 43   movw r3, #0x4c35
0817F37C: f2 40 3a 52   movw r2, #0x053a
```

`r1` is already `1` on every path that reaches this block, so the two 32-bit
`movw` instructions fit in the same eight bytes as the original `movs` +
`movw` + `movs`. The rest of the builder and the SEP registration are
unchanged. This minimal `movw`-only patch was only assembled and disassembled
offline; it was not flashed. The separate four-patch test image that was later
flashed is described below.

## Live phone-side LHDC hook (2026-11-23)

The OnePlus source-side platform gate is
`oplus_btif_lhdc_codec_is_supported` in `libbluetooth_jni.so` at
`0x79D424`. The first Vector/LSPosed test at `tools/lsposed_lhdc` patched this
function in the `com.android.bluetooth` process through `/proc/self/mem` as
root, bypassing the Magisk mount namespace. The current module uses the Java
interop API and sets `vendor.bluetooth.lhdc_codec.supported=true`; root
`/proc/self/mem` patching was also used for the live experiments below. The
gate was verified live:

```text
oplus_btif_lhdc_codec_is_supported: platform: a2dp_lhdc_codec.supported = 1
init: initialized Source codec LHDC V5, idx 19
init: initialized Source codec LHDC V3, idx 18
```

This only enables the phone's local LHDC codecs. The phone's
`mCodecsSelectableCapabilities` still contains no LHDC because the headset does
not advertise a valid LHDC SEP.

The stock app-section codec table contains an LHDC V5 CIE at
`0x082EA991`:

```text
0x082EA980: 0F 09 00 0F 01 2D 01 00 00 AA 00 A9 08 00 00
            01 00 3A 05 00 00 35 4C 00 98 03 25 04 ...
```

`0x082EA980` is a flash alias; writing it through RACE `0x1681` resets the
headset and the original bytes return. The earlier assumption that the
shared-RAM record at `0x0423B4BC` was not the advertised capability buffer was
wrong: later HCI tests showed it is the source of AVDTP capabilities. The
phone-side builder/parser pair expects the `0D 00 FF ...` form
(`A2DP_BuildInfoLhdcV5` at `0xA80E7C`, `A2DP_ParseInfoLhdcV5` at `0xA7ED00`).

See `docs/lhdc-phone-hook.md` for the module, tested logs, reverted
experiments and the current state.

## 2026-11-29: LHDC is advertised, but SET_CONFIG is rejected

The live record at `0x0423B4BC` is in fact the source of the A2DP SEP
advertisement. A minimal patch is enough to change the record's codec info
length from 10 to 11 and make the AVDTP LOSC 13:

```text
ff 01 0b 3a 05 00 00 35 4c 10 02 11 00 00 02 00 01 00
```

After reconnecting, HCI showed the headset advertising:

```text
0D 00 FF 3A 05 00 00 35 4C 10 02 11 00
```

The phone accepted this as LHDC V5 (`selectable codecs: LHDC V5, AAC, SBC`)
and sent `AVDTP_SET_CONFIGURATION` with the same codec info. The headset
answered with AVDTP error `0xC1` (INVALID_CODEC_TYPE), then closed the stream:

```text
40 03 0c 20 01 00 07 0d 00 ff 3a 05 00 00 35 4c 10 02 11 00 00 08 00
43 03 00 c1
```

Trying the 48 kHz/24-bit-only capability (`10 02 ...`) and a second live copy
at `0x04250380` (`ff 00 08 2d ...`) did not change the rejection. Setting PANA
`A2DP_OPTION` from `0x11` to `0x31` also did not add LHDC to the headset's
GetCapabilities response. The phone-side hook and advertisement are therefore
working; the remaining blocker is the headset's ARM A2DP SET_CONFIG/SEP
validation, not the phone whitelist. Section 00 still contains the DSP-side
`0x4C35` branch, so a firmware patch that adds LHDC to the ARM A2DP codec
handling may be sufficient, but it is not proven to decode audio.

All RAM patches were reverted to the stock LDAC record and the phone was left
on LDAC 96 kHz/32-bit. No firmware was flashed.

## 2026-11-30: ARM SET_CONFIG validation and offline image

The `0xC1` source is now identified. `AVDTP` capability validation at
`0x08226F38` dispatches on the codec type. For vendor codecs (`0xFF`) it
recognizes LDAC vendor `0x012D` and calls the LDAC validator at
`0x082273C0`; every other vendor ID goes to `0x0817F3CC`, which only logs and
returns 0. The caller interprets 0 as `INVALID_CODEC_TYPE`. The separate
SET_CONFIG comparison at `0x08227048` has the same pattern and calls
`0x0817F3E8`, also a stub returning 0.

The ARM image already contains LHDC plumbing beyond the advertisement:

- `0x08180D74` maps vendor `0x053A` / codec `0x4C35` to the `LHDC` name.
- `0x081B5C30` and `0x081B5CBC` compute LHDC frame/packet sizes.
- `0x081B5DB0` builds the A2DP stream and calls both size helpers.
- Section 00 has the Xtensa `0x4C35` branch that calls shared-RAM
  `0x04702728`; this still needs a live decode test.

A first offline image patches only the app section:

```text
0x0817F378  LDAC vendor record -> LHDC vendor/codec IDs
0x0817F3CC  accept LHDC capability validation
0x0817F3E8  copy the LHDC SET_CONFIG record
0x08182FE4  emit an 11-byte LHDC V5 codec-info record
```

The record writer is changed from the stock 8-byte LDAC form to the 11-byte
LHDC V5 form expected by the phone parser (the final `00` is part of the
codec info):

```text
ff 01 0b 3a 05 00 00 35 4c 30 07 11 40 00 02 00 01 00
```

This replaces LDAC with LHDC V5 in the A2DP SEP. The image keeps all three
MOVER targets (`0x13000`, `0x122000`, `0x401000`), updates the section SHA-256
and container header, and is rejected by the OTA guard if any target enters
the boot area. It was validated offline and then flashed; it passed the
transfer and commit but did not boot. See the status section at the end and
`docs/postmortem-az100-lhdc-flash.md`.

## Status after the first hardware test

The offline image passed container checks and preflight, but the headset did
not boot after the TWS commit. SPP and BLE did not return; the unit was sent
for warranty service. The image is quarantined and must not be flashed.

The most likely cause is that the repack changed the LZMA properties from the
stock `0x5d` (`lc=3, lp=0, pb=2`) to `0x2d` (`lc=0, lp=0, pb=1`) to avoid AES
padding. The bootloader may only accept the stock decoder configuration.
Any future attempt must first repack and boot-test the stock image with the
same pipeline.

See `docs/postmortem-az100-lhdc-flash.md`.
