# A2DP/LHDC analysis on AZ100 1.030

Date: 2026-11-22

Scope: determine why the stock AZ100 does not negotiate LHDC with a phone that
supports LHDC 5.0, and identify the firmware path that would need to change.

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

## Next steps

- Locate the AVDTP SEP registration consumer for the `0x0423B498` records.
- Verify the record's `type` byte and length expected by the SEP layer.
- Find the A2DP payload dispatch that switches on codec type.
- Generate a patched app section offline and validate SHA-256/section chain
  before any hardware write.
