<!-- SPDX-License-Identifier: AGPL-3.0-or-later -->
<!-- Copyright (C) 2026 feiudfyg -->

# EAH-AZ100 LHDC test flash postmortem

Date: 2026-11-30

## Outcome

The headset accepted the FOTA transfer and commit, but did not return to a
bootable state. It is no longer visible over SPP or BLE after power cycling
and was sent to Panasonic service under warranty. No further hardware writes
were attempted. The unit was replaced; the current headset is the replacement
at `BC:3E:0B:35:AD:61` on stock 1.040.

The test image is quarantined:

```text
firmware/EAH-AZ100_SW1.030_LHDC_test.bin
size     2,005,344
sha256   df1c9e4894ae3332fbad8f6383db62e431fd1ac15f53138de2b5ab33a281e3a1
crc32    c08f70ce
```

Do not flash it.

## Timeline

1. Stock 1.030 recovery and bootloader-target guard were validated.
2. Preflight passed: both sides 100%, `JNZ1ZD 1.030`, state `257/257`,
   FOTA partition `0x004BE000 / 0x341000`.
3. The app-only test image was transferred: pass 1 erased/programmed and hit
   the expected partner-integrity path, role switch followed; pass 2 reached
   `785/785`; TWS commit returned success.
4. After commit the device disconnected, but never reappeared. SPP service
   discovery and a BLE scan both found nothing. Multiple case/power cycles
   did not restore it.

## Likely root cause

The repacked image changed the LZMA properties instead of matching the stock
stream:

```text
stock 1.030  5d 00 40 00 00 00 e0 38 ...   # lc=3, lp=0, pb=2, dict=4 MiB
test image   2d 00 40 00 00 00 e0 38 ...   # lc=0, lp=0, pb=1, dict=4 MiB
```

The properties were changed to make the compressed stream length a multiple
of 16 without AES padding. The bootloader may use only the stock LZMA
configuration, so it may have failed to decompress the application image.
This cannot be confirmed without a boot log or hardware access, but it is the
highest-probability cause because the image failed before Bluetooth/SDP
registration.

Secondary possibilities:

- The four app patches were not proven on hardware, and a fault in the
  A2DP/LHDC path could have prevented normal startup.
- The LHDC `SET_CONFIG` fix and the DSP decode path were never validated.
- The image was transferred in one combined change, so no single component
  could be isolated.

## What should have been done

1. Repack the **stock** image with the new pipeline and flash that first. It
   would have tested AES/LZMA/header handling without changing code.
2. Keep the stock LZMA properties and solve the AES block alignment without
   changing the codec parameters.
3. Test one patch at a time, starting with the SEP advertisement only.
4. Keep a hardware recovery path for the app section; a bad app can remove the
   SPP service even when the bootloader itself is intact.
5. Do not treat a successful `commit` response as proof that the new app
   boots; the modified image was accepted by the transfer protocol and still
   failed to start.

## Recovery assets for the original unit

The local recovery kit remains valid for the original unit's 1.030 baseline;
the replacement unit has its own NVDM and calibration data:

- `firmware/EAH-AZ100_SW1.030_market_release.bin`
- `firmware/EAH-AZ100_SW1.040_market_release.bin`
- `work/recovery/flash_1.030_full.bin`
- `work/recovery/bootloader_1.030.bin`
- `work/recovery/partition_table_1.030.bin`
- `work/recovery/nvdm_current_20261129.bin`
- `work/recovery/nvdm_backup_20261129.bin`

The stock app section is in
`work/dump/EAH-AZ100_1.030.sections/section_01_src000e5000_dst00122000.bin`.
Restoring only the app region `0x122000..0x352000` would preserve the
bootloader, partition table, calibration and NVDM, but requires UART/SPI
access; OTA is not available when SPP and BLE do not come up.
