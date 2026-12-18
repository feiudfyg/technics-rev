<!-- SPDX-License-Identifier: AGPL-3.0-or-later -->
<!-- Copyright (C) 2026 feiudfyg -->

# EAH-AZ100 firmware and settings modding notes

Date: 2026-11-22 (status updated 2026-12-18)

Hardware: the original Technics EAH-AZ100 (`BC:3E:0B:20:46:3C`, both earbuds,
firmware `JNZ1ZD 1.030`). Live tests were later repeated on the replacement
unit (`BC:3E:0B:35:AD:61` / peer `...AD:52`, stock 1.040); its NVDM settings
and calibration data are separate.

This note is based on a full 8 MiB flash dump, the decrypted 1.030/1.040
firmware, the v5.0.1 APK, and live RACE reads/writes over SPP and BLE GATT.
Only the owner's hardware was used. Writes to NVDM/PANA settings are
reversible, but a failed firmware write can still brick the headset.

## 1. Full flash layout

The 1.030 flash was read through RACE `1027` (`storage page read`) after the
1.030 downgrade. The image is `work/dump/flash_1.030_full.bin`, 8 MiB.

The partition table is at flash offset 0. Each entry is 0x30 bytes:

```text
0x08003000 size 0x00010000  bootloader
0x08013000 size 0x0010f000  section 0 (patch / data)
0x08122000 size 0x00230000  section 1 (main application)
0x08352000 size 0x000ae000  section 9
0x08400000 size 0x00001000  boot/FOTA flags
0x08401000 size 0x0007d000  section 2 (DSP/audio data)
0x0847e000 size 0x00030000  NVDM backup
0x084ae000 size 0x00010000  NVDM current
0x084be000 size 0x00342000  FOTA staging
```

The normal FOTA package updates the application and DSP sections, not the
bootloader. The bootloader contains the AES key/IV and the FOTA parser:

```text
IV  0x0800BA88  "nt79lw7tpmd70qso"
key 0x0800BB62  "asny5xtsxbvb6ziq"
```

## 2. Where the user settings live

There are two separate key/value systems:

1. **NVDM** (`0x084ae000..0x084be000`) stores records as
   `group\0 key\0 value`, with a header and CRC. The `PANA` group contains
   customer settings (`ANC_LEVEL`, `VOLUPLIM`, `MULTI_NUM`, ...). The `AB15`
   group contains numeric Airoha keys (`F2EA`, `F328`, ...).
2. **PANA RACE commands** (IDs 0..118) expose the customer settings directly.
   They are the practical way to read/write them; the numeric NVDM key in a
   `PANA` record is not accepted by RACE `2560`.

NVDM is log-structured: a setting can appear several times, and the newest
record wins. A full dump is useful for finding names and defaults, but live
PANA reads are the source of truth.

Generic NVDM access uses RACE `2560`/`2561` with the numeric `AB15` keys:

```text
2560 read:  key_u16, max_len_u16
            response: length_u16 + value
2561 write: key_u16, value...
```

Examples from the app: device name key `0x0003`, VA index key `0x00EA`,
keymap key `0xF2E7`, PEQ audio path `0xF233`, PEQ group base `0xF234`.

## 3. Live settings snapshot (1.030, AZ100)

Read with PANA `GET_*` commands:

```text
MODEL_ID             0x00A2 (162)
COLOR                0
LANG                 0
AUTO_PWROFF          5
ASSISTANT            0xFF (none)
A2DP_OPTION          0x11 (AAC + LDAC)
LED_FLASH            1
OUTSIDE_TOGGLE       6
KEY_ENABLE           0
AMBIENT_MODE         0
WEAR_DET             1, 1, 0
JUSTMYVOICE          1
MULTI_POINT          0 (off)
NOISE_REDUCTION      0
NC_ADJUST            0x1C
MUSICVIDEO_BUF       0
CRADLE_BAT           100
DEMO_MODE            0
WEAR_DET3            1, 1, 0, 0
SWITCH_PLAYING       0
RINGTONE_TALK        1
LE_AUDIO             0 (off)
SAFE_MAX_VOL         0x46 (70)
SPATIAL_AUDIO        0
HEADTRACK            0
ADAPTIVE_ANC         1 (on)
```

The model-ID response also carries the capability bits used by the app:

```text
bArr[4] = 0xFA = 11111010
  bit0 hasLeAudio              = 1
  bit1 hasMultiPointBehavior   = 1
  bit2 hasAdditionalConnectedVP = 1
  bit4 hasWearingTest          = 1
  bit5 hasAncCustomise         = 1
  bit6 keyCustomizeOvhPhone    = 1
  bit7 coexistLDACandMulti     = 1

bArr[5] = 0xF9
  bit7 hasSafeMaxVolAvailable  = 1
```

So LE Audio and multipoint are supported by this firmware but disabled by
default.

## 4. PANA RACE command map

GET IDs (SET is normally GET+1 unless noted):

```text
  0/1    MODEL_ID
  2/3    COLOR
  4/5    LANG
  6/7    AUTO_PWROFF
  8/9    ASSISTANT
 10/11   OUTSIDE_CTRL
 12/13   SOUND_MODE
 16/17   A2DP_OPTION
 19/20   LED_FLASH
 21/22   OUTSIDE_TOGGLE
 23/24   KEY_ENABLE
 25/26   KEYMAP
 33/34   AMBIENT_MODE
 35/36   WEARING_DETECTION
 46/45   JUSTMYVOICE (SET is 45)
 50/51   MULTI_POINT
 52/53   NOISE_REDUCTION
 56/57   NOISE_CANCELING_ADJUST
 58/59   MUSICVIDEO_BUFFER
 64      CRADLE_BATTERY
 67      VP_SETTINGS
 74/75   DEMO_MODE
 77/78   WEARING_DETECTION3
 85/86   SWITCH_WHILE_PLAYING
 87/88   RINGTONE_WHILE_TALKING
 89/90   LE_AUDIO
 92/93   SAFE_MAX_VOL
 97      CRADLE_VERSION
 99/100  SPATIAL_AUDIO
103/104  ADAPTIVE_ANC
105      VP_SETTINGS2
110/111  VOLUME_BALANCE
116/117  LEAKAGE_PREVENTION
118      NC_BUTTON_COUNT
```

Raw examples (SPP, no FOTA flag):

```text
GET SAFE_MAX_VOL  05 5A 02 00 5C 00
                  05 5B 04 00 5C 00 00 46
SET SAFE_MAX_VOL  05 5A 03 00 5D 00 46
                  05 5B 03 00 5D 00 00

GET MULTI_POINT   05 5A 02 00 32 00
SET MULTI_POINT   05 5A 03 00 33 00 01

GET LE_AUDIO      05 5A 02 00 59 00
SET LE_AUDIO      05 5A 03 00 5A 00 01
```

`DEMO_MODE` uses SET payload `{left_or_right, mode}`. `SPATIAL_AUDIO` uses
SET payload `{spatial, head_tracking}`.

## 5. Priority list: what is worth changing

### A. Volume cap: `SAFE_MAX_VOL` (tested)

Current value is 70 (`0x46`). This is the likely regional/AVLS volume limit.

```text
SET 93 payload 0x64  -> GET 92 returns 0x64 (100)
SET 93 payload 0x46  -> restored
```

This was tested with 0x47 and restored to 0x46. It is the lowest-risk,
highest-value change. It may not override a phone-side absolute volume limit.

### B. Multipoint: `MULTI_POINT` (tested)

Current value is 0. Capability bit `hasMultiPointBehavior` and
`coexistLDACandMulti` are both set.

```text
SET 51 payload 0x01  -> GET 50 returns 1
                       device disconnects/reconnects to apply
SET 51 payload 0x00  -> GET 50 returns 0
                       device disconnects/reconnects again
```

This was tested and restored. Enabling it should allow two simultaneous source
devices; the app may need a reconnect/repair before showing the new state.

### C. LE Audio: `LE_AUDIO` (tested, use with care)

Current value is 0, capability bit `hasLeAudio` is 1.

```text
SET 90 payload 0x01
```

After the write the device switched to LE Audio mode:

- It advertised the LE Audio services `0x184E`, `0x184F`, `0x1850`, `0x1844`,
  `0x184D`.
- Classic SPP stopped answering.
- The proprietary RACE GATT service
  `5052494d-2dab-0341-6972-6f6861424c45` remained available.

The setting was reverted through that GATT service:

```text
SET 90 payload 0x00  -> GET 89 returns 0
```

SPP did not return until the earbuds were power-cycled. This is a real LE Audio
mode switch, not just a flag; changing SET 90 clears the headset pairing. Do
not enable it if you cannot recover through BLE GATT.

Follow-up (2026-12-11/15): firmware 1.040 stores this as NVDM key `0xF346`
(mode `2` -> GET 89 returns `1`). Mode `1` supports both classic and LE Audio;
the headset still advertises LE Audio UUIDs and exposes RACE GATT while
connected to a phone over classic LDAC. Keeping PANA at `1` and switching only
the phone's Bluetooth profile (`LE_AUDIO`/CSIP/A2DP policy) via the LSPosed
module allows LDAC <-> LC3 without writing SET 90 or re-pairing. The first peer
pairing is auto-confirmed once; after both bonds exist, switches reuse them.
The app reads GET 89 and writes SET 90=1 only when the headset is still in
classic-only mode.

### D. Spatial audio / head tracking: `SPATIAL_AUDIO` (candidate)

Current value is 0/0. The app and firmware contain spatial-audio and
head-tracking handlers, and the NVDM has `SPATIAL`, `HEADTRACK` and `HRTF`
records. Enabling may require the Dolby/spatial license and valid HRTF data;
this was not tested. Test with:

```text
SET 100 payload 01 01   (spatial on, head tracking on)
SET 100 payload 00 00   (restore)
```

### E. Demo / exhibit mode: `DEMO_MODE` (candidate, low value)

Current value is 0. Values are 0=off, 1=on, 2=exhibit. The setter takes
`{left_or_right, mode}`. This is intended for retail demonstration and can
change auto-power-off, LED and pairing behavior. Not useful for normal use.

### F. Auto power off: `AUTO_PWROFF` (candidate)

Current raw value is 5. The setter takes one byte. The app exposes the timer;
changing it through PANA is equivalent to using the app. No firmware patch is
needed.

### G. Codec options: `A2DP_OPTION` (already enabled)

Current value `0x11` is LDAC priority (AAC + LDAC); this is the value that
keeps LDAC selectable. `0x00` forces SBC. Writing `0x10` alone made the phone
fall back to SBC on hardware, so it is not a usable LDAC-only setting. `aptX`
bits are 2/4/8, but this model/firmware does not advertise aptX; adding bits is
unlikely to enable a codec that is not licensed/implemented.

### H. Assistant, key mapping, noise reduction, video buffer

`ASSISTANT` is `0xFF` (none); `KEY_ENABLE` is 0; `NOISE_REDUCTION` is 0;
`MUSICVIDEO_BUF` is 0. These are normal app settings. They are only worth
changing if the app UI exposes them; the PANA commands bypass the UI but do not
add missing firmware capability.

### I. Model ID / region (do not change)

`MODEL_ID` is `0x00A2` for AZ100. It controls app feature gates, display name
and the FOTA tag. Changing it can make the app apply the wrong feature set or
request the wrong firmware. The regional `E/G/P` variants use the same
firmware; the volume cap is the main regional difference.

### J. Calibration and factory keys (do not touch)

These are per-unit or board-specific and can degrade ANC, sensors or charging:

```text
GYRCALIB, ACCCALIB, ANC_CAL_GAIN, FBC_ADJUST, PASSBIT1/2,
WEAR_PARAM, EXTIMU_*, DLB_*, BOARD_INFO, OUTGAIN_ADJUST,
SHIPPING_STATE, INIT_ROOT, PANADATA_REV, EXTDSP_UPDATE
```

Changing them is not reversible without a full NVDM/flash backup.

## 6. Firmware-level targets

The container has no RSA/ECDSA signature; it carries SHA-256 section hashes.
With the recovered key/IV it is possible to decrypt, patch, recompress,
re-encrypt and recompute the header hashes. One modified app-only image was
flashed on 2026-11-30 and did not boot. The likely cause is the non-stock LZMA
property byte used during repacking; the image is quarantined and bootloader
behavior for modified images remains unproven. See
`docs/postmortem-az100-lhdc-flash.md`.

Potentially interesting code/data targets:

- **Application model/capability tables** around the model strings at
  `0x2C020B` (`EAH-AZ100`, `EAH-AZ100E/G/P`). Patching these could change app
  feature gates, but the PANA settings already expose the useful features.
- **PANA handlers** around `0x2ADF58` (`race_Set_*` strings). These are the
  firmware-side setters for the settings above. Patching them is unnecessary
  unless a setter rejects a value.
- **Battery/FOTA thresholds** in the app and FOTA library. Lowering them could
  allow updates at low battery, but that increases brick risk.
- **DSP/ANC/PEQ data** in sections 2/9. This is the place for custom ANC or EQ
  tuning, but it needs the DSP toolchain and acoustic measurement; a bad image
  can brick or produce unsafe output. For EQ specifically, firmware patching is
  not needed: the runtime PEQ accepts up to 15 parametric bands, and custom
  coefficients can be saved to NVDM slots. The app and tools include a FOSS
  coefficient generator. See `docs/eq.md`.
- **Bootloader version/rollback logic**. 1.030 is accepted over 1.040, so a
  rollback check is weak or absent. Keeping 1.030 also keeps `0x1680` and full
  `1027` reads; patching 1.040 to restore them is possible but not worth it.
- **Voice guidance** is a separate FOTA package. It can be decrypted/replaced
  with the same tooling, but it does not add functionality.

For normal use, NVDM/PANA settings are the right layer. Firmware patching is
only justified for a feature that has no setter, and should be treated as
experimental.

## 7. Recovery notes

- A full 8 MiB flash dump and a 1.030 package are cached locally. The flash
  dump and `work/recovery` NVDM snapshots were captured from the original unit;
  the vendor firmware package is model-generic, while the replacement unit has
  distinct NVDM and calibration data.
- NVDM is small (`0x10000` current + `0x30000` backup); dump it before any
  calibration write.
- The FOTA path can restore stock 1.030/1.040 while the bootloader and SPP are
  reachable. It cannot recover a unit that no longer exposes SPP/BLE, and it
  cannot restore a damaged bootloader.
- Do not interrupt a commit. Keep the earbuds charged and disconnect phones
  and other audio links first.
