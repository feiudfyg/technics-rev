<!-- SPDX-License-Identifier: AGPL-3.0-or-later -->
<!-- Copyright (C) 2026 feiudfyg -->

# EAH-AZ100 recovery preparation

This is the recovery material prepared for the original EAH-AZ100 on firmware
1.030. The stock images, flash dump, bootloader, partition table and NVDM
images remain the valid baseline.

> **Status 2026-12-18:** on 2026-11-30 an app-only LHDC test image was flashed
> and committed on the original unit (`BC:3E:0B:20:46:3C`). The headset did
> not boot afterward; SPP and BLE did not return and power cycles did not
> recover it. It was sent to Panasonic service under warranty and was replaced.
> The current headset is the replacement unit at `BC:3E:0B:35:AD:61` (CSIP peer
> `BC:3E:0B:35:AD:52`) on stock 1.040. Do not flash the quarantined test image;
> see `docs/postmortem-az100-lhdc-flash.md`.

## Pre-test good state

2026-11-29 readout on the original unit:

```text
agent:        right
left:         JNZ1ZD 1.030, battery 99%
right:        JNZ1ZD 1.030, battery 99%
TWS state:    257 / 257 (idle)
FOTA staging: storage 0, 0x004BE000 / 0x341000 on both sides
phone codec:  LDAC 96 kHz / 32-bit
```

The original unit had stock 1.030 application and bootloader before the
modified-image test. Its customer NVDM settings had been restored after the
earlier LHDC experiments.

## Local recovery kit

| File | Bytes | SHA-256 |
|---|---:|---|
| `firmware/EAH-AZ100_SW1.030_market_release.bin` | 2,194,640 | `794901209e56f9ec55504ba6da0518f26a7b663608d32d36f0b79d2bd0baaa39` |
| `firmware/EAH-AZ100_SW1.040_market_release.bin` | 2,195,232 | `e89e4880849d2d93d028642c7d364567ae64f4603e2b31c831be5cd81157f583` |
| `work/recovery/flash_1.030_full.bin` | 8,388,608 | `6c31b1a993075bbc6c5324076ff4a3c9a4a492fcc33eb81a3d2efd461b3d74bb` |
| `work/recovery/bootloader_1.030.bin` | 65,536 | `176f3948df69f2a41f1a0a2be653b43b6a96fb0c42571cc643f1cfa8705e0d6c` |
| `work/recovery/partition_table_1.030.bin` | 4,096 | `87a34f387abe8ee30b0f0cf4d61880e35adadaaa523775789cc54929c8416299` |
| `work/recovery/nvdm_current_20261129.bin` | 65,536 | `f71436e97f096db802dd3451c09c78e49ed7688d1fed1f064b36d9e811f99a59` |
| `work/recovery/nvdm_backup_20261129.bin` | 196,608 | `8f3b47538f936cd27f0f4d7db330e1f4cdbd352b40e5ff3fb0ea1f2ba30a9e75` |

`tools/recovery_check.py` verifies the two stock containers (size, whole-file
SHA-256, CRC32, header SHA-256), the full flash dump, bootloader, partition
table and NVDM images:

```powershell
python tools\recovery_check.py
```

The expected output ends with `recovery kit OK`.

The full flash dump is an archival image. The current OTA tool does not restore
raw flash; it only sends a stock FOTA container through the bootloader. A raw
flash restore requires a hardware programmer.

The 1.030 bootloader contains `bl_fota_process`,
`fota_first_bootup_flag_is_set`, `Begin FOTA upgrade` and
`FOTA upgrade complete`; the staged-package path is in the bootloader before
jumping to the application. That is the intended recovery layer. Do not modify
the bootloader or its flags during app-section tests.

## Bootloader write guard

`fw_package.py` and `win_ota.py` reject any package whose `MOVER_INFO`
destination overlaps the partition table or bootloader. The blocked ranges are:

```text
0x00000000..0x00013000
0x08000000..0x08013000
```

The normal 1.030/1.040 packages target `0x13000`, `0x122000` and `0x401000`,
so they pass. `win_ota.py update --preflight` prints the targets and fails
before connecting to the headset if a target is in the boot area. The live
FOTA partition reported by the headset is also checked before any erase or
program command. The deliberately corrupted test package is rejected:

```text
ERRORS:
  - MOVER_INFO section 0 targets protected boot area 0x00003000..0x000e7000
    (blocked range 0x00000000..0x00013000)
```

## Before flashing a modified image

Only applicable if a new test is ever attempted after a recovery path is
available.

1. Run `python tools\recovery_check.py`.
2. Disconnect the phone from the headset and close other Bluetooth apps; leave
   Windows as the only SPP client.
3. Keep the headset out of the case and close to the PC, with both earbuds
   powered. Charge both sides to at least 80%.
4. Run the stock package command in preflight mode first, using the current
   headset MAC (the old `BC:3E:0B:20:46:3C` is historical):

```powershell
python tools\win_ota.py update `
  --mac <headset-mac> `
  --file firmware\EAH-AZ100_SW1.030_market_release.bin `
  --crc 245b7819 --model EAH-AZ100 --expect-version 1.030 `
  --min-battery 70 --preflight
```

5. Only after the stock preflight succeeds, flash the patched image. Never
   interrupt the transfer, close the terminal, sleep the PC or let Bluetooth
   disconnect during erase/program/commit.

## If a test image does not boot or A2DP breaks

1. Power-cycle both earbuds and put them near the PC.
2. If SPP still comes up, reconnect on Windows and run the stock 1.030 or 1.040
   command without `--preflight` (add `--yes` once the checks pass):

```powershell
python tools\win_ota.py update `
  --mac <headset-mac> `
  --file firmware\EAH-AZ100_SW1.030_market_release.bin `
  --crc 245b7819 --model EAH-AZ100 --expect-version 1.030 `
  --min-battery 70 --yes
```

3. Allow the TWS role switch and reconnect. Success requires both sides to
   report the expected version and state `257/257`:

```powershell
python tools\win_ota.py query --mac <headset-mac>
```

4. If SPP and BLE do not return, OTA recovery is not possible. This is what
   happened after the 2026-11-30 modified-image test: the device never
   re-advertised SPP or BLE, so no host-side tool could reach the bootloader.
   Only a hardware flash using the full dump can recover such a unit, and that
   requires UART/SPI access and is not supported by the current tools.

The app section is the only intended patch target. The bootloader, partition
table and NVDM regions must not be touched by an OTA test.
