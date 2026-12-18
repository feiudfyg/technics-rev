<!-- SPDX-License-Identifier: AGPL-3.0-or-later -->
<!-- Copyright (C) 2026 feiudfyg -->

# Flash free space and LHDC / aptX feasibility

Date: 2026-11-22 (status updated 2026-12-18)

Hardware: the original Technics EAH-AZ100 (`BC:3E:0B:20:46:3C`), firmware
`JNZ1ZD 1.030` and `JNZ1ZE 1.040`. Later LHDC/LE Audio work uses the
replacement unit (`BC:3E:0B:35:AD:61` / peer `...AD:52`, stock 1.040).

Short answer: there is some erased space, but no spare executable partition.
LHDC/aptX cannot be enabled by a setting or a small patch with the current
firmware. The AZ100's official codecs are SBC, AAC, LDAC and LC3; LHDC is only
a generic codec-table entry, and aptX is absent.

## 1. Flash map

The AZ100 uses an 8 MiB flash. The partition table fills the whole address
space from `0x08000000` to `0x08800000`; a RACE `1027` read at flash offset
`0x800000` (the 8 MiB boundary) returns status 1 (out of range). There is no
unpartitioned 8 MiB extension.

| partition | address | size | notes |
|-----------|---------|-----:|-------|
| table/reserved | `0x08000000` | `0x3000` | partition table |
| bootloader | `0x08003000` | `0x10000` | AES key/IV, FOTA parser |
| section 0 | `0x08013000` | `0x10f000` | DSP / codec images |
| application | `0x08122000` | `0x230000` | ARM Cortex-M33 app |
| p9 / ROFS | `0x08352000` | `0x0ae000` | voice-prompt filesystem |
| p80 | `0x08400000` | `0x001000` | config page |
| section 2 | `0x08401000` | `0x07d000` | voice/ROFS data |
| NVDM backup | `0x0847e000` | `0x030000` | settings backup |
| NVDM current | `0x084ae000` | `0x010000` | settings |
| FOTA staging | `0x084be000` | `0x342000` | update buffer |

Erased runs of at least 4 KiB found in the 1.030 dump:

| area | erased run | size | usable for code? |
|------|-----------:|-----:|------------------|
| application | `0x311000..0x32439a` | 78,746 B (77 KiB) | inside app image; needs relink/rebuild |
| p9 ROFS | `0x3cb010..0x400000` | 217,072 B (212 KiB) | asset filesystem, not executable |
| FOTA staging | `0x4be000..0x7ff000` | 3,411,968 B (3.25 MiB) | reserved for OTA; must stay empty |
| NVDM | scattered pages | - | log-structured settings, not executable |

The rest of the image is dense: section 0 has only 2.5% `0xFF`, section 2
1.3%, and the application 4.8%. The application hole is part of the 2.19 MiB
application section, not a separate free partition. The device validates the
whole section SHA-256, so using that hole requires rebuilding the application
image and updating the container/section hashes.

The 3.25 MiB staging area is not free storage: it is where the FOTA package is
written before the bootloader applies it. Keeping data there would break the
next update. The 212 KiB ROFS tail is useful for adding voice-prompt files, but
ROFS is data, not code.

## 1.1 Voice-prompt space

The Japanese voice prompts are in the p9 ROFS partition (`0x08352000`,
`0xae000`). The ROFS directory lists 45 entries: 42 `.mp3` files plus
`vpConfig.bin`, `en-US.bin` and `ui.lz4`.

```text
p9 ROFS used:        0x79000 = 495,616 bytes (484 KiB)
p9 tail free:        0x35000 = 217,088 bytes (212 KiB)
Jp_*.mp3 total:      181,980 bytes (178 KiB)
Com_*.mp3 total:     301,788 bytes (295 KiB)
all files total:     488,918 bytes (477 KiB)
```

Section 2 (`0x08401000`, `0x7d000`) is nearly full (about 493 KiB) and also
contains voice/Japanese metadata. The separate Voice Guidance FOTA package
writes p9 (`dest 0x352000`, size `0xae000`) and p80 (`dest 0x400000`); it is not
part of the normal firmware app section.

Removing all Japanese prompts frees about 178 KiB inside p9; removing all
prompts frees about 477 KiB. Removing p9 plus section 2 voice data could free
roughly 1 MiB of content, but the partition table still reserves those
partitions. To turn that into executable code space, the partition table,
bootloader, linker script, MPU/execution permissions and FOTA section map would
all have to change. Deleting files alone only makes the ROFS smaller; it does
not enlarge the application section.

## 2. Codec evidence

Official EAH-AZ100 specification: SBC, AAC, LDAC, LC3. No LHDC, no aptX.

Search results over the full 8 MiB flash and the decrypted 1.030/1.040
sections:

```text
"aptX" / "APTX"     0 occurrences
"LHDC"              1 occurrence: generic codec-name table
                    SBC / AAC / LDAC / LHDC / LC3+ / None
"Savitech"          0 occurrences
"Qualcomm"          0 occurrences
```

There is also one A2DP vendor-codec descriptor near the codec table:

```text
LDAC: vendor_id 0x0000012D, codec_id 0x00AA
LHDC: vendor_id 0x0000053A, codec_id 0x4C35
```

The LHDC descriptor exists in both 1.030 and 1.040, with a slightly different
capability byte. It proves the SDK knows how to describe/parse an LHDC vendor
codec; it does not prove an LHDC decoder is present or enabled. No LHDC
decoder symbols, Savitech strings or LHDC A2DP option are present. Later
analysis found LHDC helper functions in the ARM app and an exploratory
`0x4C35` branch in the DSP section, but the ARM SET_CONFIG path still rejects
LHDC with `0xC1` and no LHDC audio decode has been verified; see
`docs/a2dp-lhdc-analysis.md`.

The app is consistent with this:

- `A2DP_OPTION` bits are AAC=1, aptX=2, aptX LL=4, aptX HD=8, LDAC=16.
- The AZ100 live value was `0x11` (AAC + LDAC).
- `parseByteToA2DPOptionCodec` only interprets AAC and LDAC.
- The app has no LHDC bit or LHDC UI.

## 3. What would be required

### LHDC

A2DP LHDC is a vendor codec. The headset must:

1. Include a Savitech-compatible LHDC decoder (usually a licensed library or
   DSP image).
2. Advertise the LHDC vendor codec ID in its A2DP sink capabilities and parse
   the phone's LHDC configuration.
3. Feed the PCM into the existing audio path/DSP with the right clocking and
   latency.

A codec descriptor alone is not enough. If the phone selects LHDC and there is
no decoder, the result is silence or a fallback to SBC/AAC. Implementing a
decoder from scratch is not realistic, and the vendor library is not in the
current firmware.

### aptX

aptX/aptX HD/aptX LL are Qualcomm codecs. They require a licensed decoder and
Qualcomm's integration/testing. The AZ100 firmware has no aptX strings,
vendor ID descriptor or decoder code at all. The aptX enums in the Android app
are shared across Panasonic models, not evidence that the AZ100 supports it.

## 4. Flash fit

Even if a decoder library were available, the current image has no comfortable
place for it:

- 77 KiB application hole: within the validated app section; needs relinking,
  new section hashes, and may not fit decoder + tables + integration code.
- 212 KiB ROFS tail: not executable; suitable for voice prompts only.
- 3.25 MiB FOTA staging: reserved; using it permanently would break updates.
- NVDM: settings only, not executable.
- No unused partition or extra 8 MiB flash range.

A firmware rebuild could shrink or relocate assets, but that is a full vendor
SDK integration task, not a settings mod. It also carries the usual FOTA/brick
risk. One modified app-only image was committed and failed to boot; the likely
cause is non-stock LZMA properties in the repack, and the image is quarantined.
See `docs/postmortem-az100-lhdc-flash.md`.

## 5. Practical recommendation

- Use LDAC for high-quality classic Bluetooth; it is already supported.
- Use LE Audio / LC3 for low-latency or LE Audio use.
- Do not expect LHDC or aptX to appear by changing `A2DP_OPTION`, NVDM keys or
  model strings. `A2DP_OPTION` only feeds the SBC/AAC/LDAC builder; see
  `docs/a2dp-lhdc-analysis.md`.
- If LHDC/aptX are mandatory, use headphones whose firmware/vendor actually
  licenses and implements them. A Windows/Android transmitter cannot add a
  missing decoder to the headset.

## 6. Reproducing the checks

```powershell
# Full 1.030 dump is local: work/dump/flash_1.030_full.bin
rg -a -i "LHDC|aptX|LDAC|Savitech|Qualcomm" work\dump\flash_1.030_full.bin

# Decrypted sections
python tools\fw_package.py firmware\EAH-AZ100_SW1.030_market_release.bin `
  --decrypt --key 61736e793578747378627662367a6971 `
  --iv 6e7437396c773774706d64373071736f `
  --out work\dump\az100_1030.raw --extract work\dump\az100_1030_sections
```

The flash size check was a read-only RACE `1027` read at `0x7ff000`,
`0x800000`, `0x880000` and `0x8ff000`: only the first returned status 0.
