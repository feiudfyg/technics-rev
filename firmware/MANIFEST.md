<!-- SPDX-License-Identifier: AGPL-3.0-or-later -->
<!-- Copyright (C) 2026 feiudfyg -->

# Local firmware cache

The vendor firmware binaries are not tracked by git. This manifest records the
files that were downloaded and verified locally.

Verification rules:

- `sha256(file[0x100:]) == file[0:32]` (vendor header)
- `crc32(file) == metadata XML crc`
- package payload starts at offset `0x100`

| File | Bytes | SHA256 | CRC32 |
|---|---:|---|---|
| A800_SW1.030_market_release.bin | 1330448 | `4de89108b3d6e89d7867bfea39fefb23b647dc8156f73891810f340f160a748c` | `2bf84d13` |
| AZ40_SW1.070_market_release.bin | 1503408 | `ffaa8a345e11e29f44acf560efe89e4e398eca845a6d3913c4e89459213b6a98` | `b038ce9a` |
| AZ60_SW1.070_market_release.bin | 1370560 | `ef4d825fa72e369cc5cdbdf058c0a29b3a5fc8cbaf73d360ba45b2ee51f1b61d` | `f3f3ce56` |
| EAH-A1000_SW_FW1020_marketrelease.bin | 2374560 | `2ef8cc161f719549a47104becc4da0047be607122b263418d025e6d075b23f90` | `8b7fe9c3` |
| EAH-AZ100_SW1.030_market_release.bin | 2194640 | `794901209e56f9ec55504ba6da0518f26a7b663608d32d36f0b79d2bd0baaa39` | `245b7819` |
| EAH-AZ100_SW1.040_market_release.bin | 2195232 | `e89e4880849d2d93d028642c7d364567ae64f4603e2b31c831be5cd81157f583` | `2be1eadc` |
| EAH-AZ100_SW1.030_LHDC_test.bin | 2005344 | `df1c9e4894ae3332fbad8f6383db62e431fd1ac15f53138de2b5ab33a281e3a1` | `c08f70ce` |
| EAH-AZ40M2_SW1.020_market_release.bin | 1603536 | `4e08fdb4fa259a9ea50cab1a5283a2ecb1bdc15106a682ecc82ebae17ccc4be9` | `3027ae24` |
| EAH-AZ60M2_SW1.031_market_release.bin | 1697824 | `53cde5f10d8a9cebcb092555db020a4273021bf4b4888bf37cf401aff77e56dc` | `f3f09585` |
| EAH-AZ80_SW1.031_market_release.bin | 1696976 | `a12bfc4ad7b3c05f7b9cd05a7bd31ba2171d72f0d6fc33ac70fc152a9bfd0e84` | `74aea1a9` |
| TWSSC_FOTA_0260_N9_CM4_DSP0_ROFS_EXTDSP.bin | 1835616 | `dfb51dda61228bc785b16c2988086a69aa5ddeb20c18fefc94681fc2fd330ac8` | `e1907955` |
| VoiceGuidance_AZ100_JA_01.00.bin | 467056 | `124aec11fc292d780ac772a855e9e3dfb0202d6ad612c2359274cc57f60b4fee` | `d3755a22` |

The `VG-AZ100` entry is the Japanese voice-guidance package, not headset
firmware. `EAH-AZ100_SW1.030_LHDC_test.bin` is a locally built app-section
experiment, not a vendor download. It failed to boot after commit and is
quarantined; do not flash it. See
`docs/postmortem-az100-lhdc-flash.md`.
