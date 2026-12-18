<!-- SPDX-License-Identifier: AGPL-3.0-or-later -->
<!-- Copyright (C) 2026 feiudfyg -->

# Custom parametric EQ on Technics / Panasonic Airoha headsets

Date: 2026-11-22 (updated 2026-12-18)

Initial hardware: the original Technics EAH-AZ100
(`BC:3E:0B:20:46:3C`), both earbuds, firmware `JNZ1ZD 1.030`. The 15-band
limit, measured presets and app behavior were verified on the replacement unit
(`BC:3E:0B:35:AD:61` / peer `...AD:52`, stock 1.040).

The stock app exposes 8 graphic sliders, but the firmware PEQ is a parametric
EQ. There is no need to patch the firmware: the app already sends parametric
coefficients over RACE, and the device accepts more bands than the UI shows.
A 10-band EQ was generated, sent over SPP, saved to a custom slot, made
audible, and restored on the original unit. Later tests confirmed a practical
limit of 15 bands.

## 1. Why the app only shows 8 bands

`DeviceMmiAiroha5.genRealTimeUiData` maps the 8 UI gains to 9 bands:

```text
20 Hz    peaking      gain = -0.5 * UI[0]
110 Hz   low shelf    gain = UI[0]
250 Hz   peaking      UI[1]
500 Hz   peaking      UI[2]
1 kHz    peaking      UI[3]
2.5 kHz  peaking      UI[4]
4 kHz    peaking      UI[5]
8 kHz    peaking      UI[6]
12 kHz   peaking      UI[7]
```

Q values are `1, 1, 3, 3, 3, 3.5, 3.5, 3.5, 3.5`, and the default master gain
is -7.5 dB. The 8 sliders are only a UI simplification; the native PEQ library
and the RACE command accept a variable number of parametric bands. Nine and
ten bands were verified first; later tests showed 11-15 bands are accepted and
16 bands time out (section 3).

## 2. Data path

```text
Android app
  DeviceMmiAiroha5 / AirohaPeqMgr
    RACE 3587 (realtime PEQ)
      SPP RFCOMM 00000000-0000-0000-0099-AABBCCDDEEFF
        headset firmware PEQ
```

The stock app used the vendor `libnative-peq.so` to compute the fixed-point
coefficients. This repository replaces it with the FOSS implementation in
`tools/peq_math.py` and the app's `PeqEngine.kt`, which reproduces the vendor
payloads byte-for-byte for the peaking and shelf filters used by the app. The
headset only receives the coefficient package; custom EQ does not require a
modified firmware image or a DSP toolchain.

The same package can be persisted in NVDM, so it survives a power cycle.

## 3. RACE 3587 payload

```text
u8   phase            normally 0
u16  rate_count       4 (44.1k, 48k, 88.2k, 96k)
u8[2] reserved        0, 0
repeat rate_count:
  u16 rate_id         44100=1, 48000=2, 88200=5, 96000=6
  u16 coefficient_count
  u16 coefficients[coefficient_count]
```

The coefficient block is:

```text
u16 band_count
repeat band_count:
  5 x 32-bit signed words, each stored high 16 bits first, then low 16 bits:
    b0   Q23 (signed 24-bit, shifted left 8)
    b1   Q22 (signed 24-bit, shifted left 8)
    b2   Q23
    a1   Q22
    a2   Q23
u16 trailing_high
u16 trailing_low             signed Q18 scalar, shifted left 8 (Q26 word)
```

The biquad uses `a0 = 1`. The trailing word applies the master gain and the
automatic rescaling compensation. It is not a pair of fixed header constants:
`27536, 8704` in a payload is the first band's `b0` word `0x6B902200`
(`0.840336084...`, the normalized value `1 / 1.19`) when that band is the
first band of the cascade.

So `coefficient_count = 1 + 10 * bands + 2 = 10 * bands + 3`:

| bands | coeff shorts | coeff bytes | RACE frame |
|------:|-------------:|------------:|-----------:|
| 3     | 33           | 66          | 291        |
| 9     | 93           | 186         | 771        |
| 10    | 103          | 206         | 851        |
| 15    | 153          | 306         | 1251       |

For each band the standard RBJ biquad is computed at each rate, with
`M = max(|b0|, |b1|/2, |b2|)`. The first band's numerator is divided by
`1.19 * S * M`, the remaining bands by their own `M`. `S = peak / 4` when the
peak magnitude `|H(f)|` of the full cascade is above 4 (otherwise `S = 1`),
evaluated on integer Hz from 0 to `fs/2`. The trailing scalar is
`master * 1.19 * product(M) * S * min(peak, 8) / peak`, keeping the cascade in
range; the master gain is limited so the total peak stays at or below about
18.06 dB (and at or below 0 dB when `peak > 8`). This reproduces the vendor
payloads byte-for-byte for the app's peaking and shelf filters.

The response is a `0x5B` RACE response. Status `0` means the device accepted
the coefficients. A payload with `rate_count=0` (sometimes used as "bypass")
is rejected with status `1` on this firmware; use a flat 9-band EQ with master
0 dB instead.

Band-limit test on firmware 1.040: realtime 3587 accepted 11, 12, 13, 14 and
15 bands (status 0); 16 bands (1325-byte payload) timed out. NVDM 2561 writes
also accepted up to 15 bands (persisted value `44 + 80*N` bytes, 1244 bytes at
N=15) and timed out at 16 (1324 bytes). The practical limit is therefore
15 bands. A 2560 read returns at most 1000 value bytes; requesting a larger
`max_len` is clamped to 1000, extra offset-like bytes are ignored, and repeated
reads return the same first 1000 bytes with no chunk/offset continuation. The
tail of a 15-band blob therefore cannot be read back through RACE 2560.

## 4. Persistent custom slots

NVDM keys for the three custom EQ slots:

| slot | coefficient key | UI data key |
|-----:|----------------:|------------:|
| 1    | `0xE42C`        | `0xEF00`    |
| 2    | `0xE42D`        | `0xEF01`    |
| 3    | `0xE42E`        | `0xEF02`    |

The coefficient value is the RACE 3587 payload without the phase byte:

```text
u32 rate_header (rate_count + reserved)
repeat: u16 rate_id, u16 count, u16 coefficients[count]
```

9-band value: 764 bytes; 10-band value: 844 bytes; 15-band value: 1244 bytes
(`44 + 80*N`). The relay command 3329 could not carry a 1244-byte NVDM write
to the partner earbud (it timed out), while a direct 2561 write worked. For
blobs larger than 1000 bytes, write the current agent, send RACE 3287 role
switch + reconnect, write the other side through 2561, then role-switch back.
Realtime 3587 is sent directly to the agent and accepts 15 bands.

The UI value is what the app shows in the custom-EQ editor:

```text
u8  keep_rescale
u8[4] rescale
repeat bands:
  u8  enable        1 = enabled
  u8  type          2 peaking, 3 low shelf, 4 high shelf, 0/1 XPF
  i32 freq * 100
  i32 gain * 100
  i32 bw * 100      bw = freq / Q
  i32 q * 100
```

9-band value: 167 bytes; 10-band value: 185 bytes; 15-band value: 275 bytes.
All integers are little-endian.

Generic NVDM access over RACE:

```text
2560 read:   key_u16, max_len_u16
             response: length_u16 at raw[6:8], value at raw[8:8+length]

2561 write:  key_u16, value...
             response: 0x5B, status 0
```

On AB158x (`setChipType` in `AirohaPeqMgr`), the PEQ NVDM layout is:

| key | role |
|----:|------|
| `0xE401` | A2DP audio path table (paths point to `0xE402`/`0xE403`) |
| `0xE402` | A2DP PEQ group table (11 entries; group index = entry + 1) |
| `0xE410` | coefficient base; custom slots start at `0xE410 + 28 = 0xE42C` |

The stock `0xE402` table maps factory groups to NVDM coefficient keys:

| group | stock mode | coefficient key | stock bands |
|------:|------------|----------------:|------------:|
| 1 | Bass enhancer | `0xE410` | 4 |
| 2 | Clear voice | `0xE411` | 4 |
| 4 | Bass enhancer 2 | `0xE412` | 5 |
| 5 | Clear voice 2 | `0xE413` | 8 |
| 9 | Super bass | `0xE417` | 5 |

The table also contains `0xE414` (7 bands) and `0xE415` (6 bands) at groups
6/7, but RACE 2304 group 6/7 falls back to 0 on the AZ100; the group 8 entry
is `0`. Factory coefficient values use the same format as custom slots. On
the project's AZ100, `0xE410` (group 1, labeled ANC on) and `0xE411` (group 2,
labeled ANC off) were overwritten with the measured bilateral Harman 15-band
fits (1244 bytes each) on both earbuds. They are written with direct 2561
writes using role switch 3287 to reach the partner (relay 3329 accepted the
earlier 844-byte 10-band values but timed out on 1244 bytes). Both groups 1
and 2 were selected and verified. The original factory 4-band backup is
`work/nv_backup_factory_20261215_233704.json`; the pre-15-band backup is
`work/nv_backup_factory15_20261216_000730.json`. These December factory
backups and writes were made on the current replacement unit
(`BC:3E:0B:35:AD:61`, stock 1.040); the November 2026 slot backups belong to
the original unit.

15-band fit results (20-12 kHz, LS + 13 peaking + HS, master -7.5 dB):
- ANC on: fit RMS 0.039 dB / max 0.142 dB; predicted left/right RMS 0.229 /
  0.232 dB.
- ANC off: fit RMS 0.030 dB / max 0.106 dB; predicted left/right RMS 0.213 /
  0.196 dB.

The same 15-band curves are stored in the Android app (`BuiltInPresets.kt`)
for the read-only response previews.
`0xE403`..`0xE407` also reference `0xE412`/`0xE413`, so overwriting those two
affects other audio paths too. Backup all keys before modifying them. Do not
touch `0xE401`, `0xE402`, calibration keys (`GYRCALIB`, `ACCCALIB`,
`ANC_CAL_GAIN`, `FBC_ADJUST`, `PASSBIT*`) or `MODEL_ID` without a backup.

## 5. Selecting a custom EQ

RACE 2305 reads the current PEQ group index; RACE 2304 selects it:

```text
2305 request: 00 00
     response: raw[9] = index

2304 request: 00 00 index
```

Mappings observed on the AZ100:

| sound mode       | group index | notes |
|------------------|------------:|-------|
| Original/Normal  | 0           | original response |
| ANC on           | 1           | `0xE410` custom 15-band fit |
| ANC off          | 2           | `0xE411` custom 15-band fit |
| Custom 1         | 3           | stored in `E42C`/`EF00` |
| Bass enhancer 2  | 4           | app label Treble |
| Clear voice 2    | 5           | app label Dynamic |
| Super bass       | 9           | factory built-in |
| Custom 2         | 10          | stored in `E42D`/`EF01` |
| Custom 3         | 11          | stored in `E42E`/`EF02` |

Probing 0..15 on firmware 1.040: 0,1,2,3,4,5,9,10,11 read back as accepted;
6,7,8 fall back to 0; 12..15 clamp to 11. Groups 1 and 2 use the measured
15-band coefficients described above; the remaining factory groups still use
the stock firmware coefficients. They are independent of the three writable
custom slots.

## 6. Tooling

### 6.1 `tools/peq_gen.py`

Generates a RACE 3587 payload with the pure-Python FOSS math in
`tools/peq_math.py`. No vendor library, emulator, or third-party package is
required; any recent Python 3 works.

Examples:

```powershell
python tools\peq_gen.py `
  --bands '[["peaking",1000,6,2.0]]' `
  --out work\payload.bin --log work\payload.log
```

Band tuple format: `[type, freq_hz, gain_db, q]`. Types: `xpf_lpf`,
`xpf_hpf`, `peaking`, `low_shelf`, `high_shelf` (numeric 0..4 also accepted).
`--master` defaults to -7.5 dB.

The generator computes the RBJ biquads, normalizes and quantizes them, and
builds the same 44.1, 48, 88.2 and 96 kHz payload as the vendor implementation.
The Android app uses the equivalent Kotlin implementation in `PeqEngine.kt`.

### 6.2 `tools/win_eq.py`

Sends the payload over SPP and optionally saves it. It uses the same
`BridgeTransport` as the OTA tool; the C# RFCOMM bridge must be built and the
headset paired in Windows.

Realtime only (volatile):

```powershell
python tools\win_eq.py --mac <headset-mac> `
  --bands '[["low_shelf",100, -6, 0.7], ["peaking",1000,6,2.0], ["high_shelf",4000,4,0.7]]'
```

10-band, save to custom 3, and switch to it:

```powershell
python tools\win_eq.py --mac <headset-mac> `
  --save-slot 3 --activate `
  --bands '[["low_shelf",80,4,0.7], ["peaking",160,-3,1.2],
            ["peaking",320,2,1.5], ["peaking",640,-2,2.0],
            ["peaking",1000,6,2.0], ["peaking",2000,-4,2.5],
            ["peaking",4000,3,2.5], ["peaking",8000,2,3.0],
            ["peaking",12000,-2,3.0], ["high_shelf",16000,1,0.8]]'
```

Flat / reset the realtime EQ:

```powershell
python tools\win_eq.py --mac <headset-mac> --bypass
```

Dry run (prints the RACE frame and NVDM values, no connection):

```powershell
python tools\win_eq.py --dry-run --bands '[["peaking",1000,6,2.0]]'
```

Before writing a slot, `win_eq.py` backs up the old coefficient and UI data to
`work/nv_backup_slotN_YYYYMMDD_HHMMSS.json`, writes both keys, and verifies by
reading them back. If verification fails, it restores the backup. `--activate`
then selects the corresponding group index.

To restore a slot and its original group index:

```powershell
python work\nv_restore_backup.py <headset-mac> work\nv_backup_slot3_20261122_221839.json
```

## 7. Hardware test record

On the original EAH-AZ100, firmware `JNZ1ZD 1.030`:

- 3-band realtime EQ (low shelf 100 Hz -6 dB, peaking 1 kHz +6 dB Q2, high
  shelf 4 kHz +4 dB) -> RACE 3587 status 0.
- 10-band realtime EQ -> status 0, coefficient count 103 per rate.
- `rate_count=0` -> status 1; flat 9-band 0 dB with master 0 works as a reset.
- `2560` read of `0xE42C` returned 764 bytes; `0xEF00` returned 167 bytes.
- Slot 3, 9-band: wrote `0xE42E` 764 bytes and `0xEF02` 167 bytes; readback
  identical.
- Slot 3, 10-band: wrote 844 + 185 bytes; readback identical.
- Group index was 3. Set to 11, read back 11, restored to 3.
- Final 10-band test was clearly audible to the user.
- Restored slot 3 and group index 3 from
  `work/nv_backup_slot3_20261122_221839.json` (764/167 bytes, index 3).
- Realtime EQ was then restored from the untouched custom-1 coefficients
  (`0xE42C`, 764 bytes) with phase 0; RACE 3587 status 0, group 3.

On the replacement unit, firmware `JNZ1ZE 1.040`:

- realtime 3587 accepted up to 15 bands and rejected 16 by timeout;
- NVDM 2561 accepted coefficient values up to 15 bands (1244 bytes) and timed
  out at 16 (1324 bytes);
- 15-band Harman fits were saved to factory groups 1/2 and custom slots, and
  the app's bilateral save path was verified.

The firmware-level PEQ accepts up to 15 bands. Larger payloads increase
transfer time and should be validated incrementally.

## 8. Practical notes and risks

- Realtime EQ is volatile. A power cycle restores the stored preset/slot.
- Saving a custom slot overwrites that slot. Keep the backup JSON; it contains
  the original coefficients, UI data and group index.
- The device may reject `rate_count=0`; use a flat EQ instead.
- Boosting bands can clip. Keep `--master` negative (the app uses -7.5 dB) or
  reduce positive gains.
- SPP requires the phone app and LE Audio connection to be disconnected first.
  If the headset is in LE Audio mode, power-cycle it and connect over classic
  Bluetooth before running the tool.
- Do not write calibration or model keys. The custom-EQ keys are a reversible
  settings layer; calibration writes may not be recoverable without a full
  NVDM/flash backup.
- The Android app gates real-time Apply to 1.030. Saved-slot writes (NVDM
  `0xE42D`/`0xEF01` and `0xE42E`/`0xEF02`, group selection) work on 1.040;
  both earbuds must be updated and verified (use prefix verification for the
  1000-byte RACE read limit, and role switch for coefficient blobs over 1000
  bytes).
- The app offers `Original`, read-only measured `ANC on`/`ANC off` factory
  presets, and writable `C1`-`C3` custom slots with 1-15 bands. Factory preset
  writes and group selection were validated on the replacement 1.040 unit;
  custom-slot writes were validated on both tested firmware versions.
- The response chart draws the filter magnitude and the measured reference
  curves; keep master gain negative to preserve headroom.

## 9. References

- `tools/peq_math.py` — FOSS biquad, normalization and fixed-point generator
- `tools/peq_gen.py` — payload generator and CLI
- `tools/win_eq.py` — SPP sender, slot backup/restore, group selection
- `docs/protocol.md` — RACE framing and general FOTA protocol
- `docs/az100-modding.md` — NVDM/PANA settings, including PEQ keys
- `android/app/src/main/java/org/feiudfyg/az100control/PeqEngine.kt` — Kotlin
  coefficient generator used by the app
