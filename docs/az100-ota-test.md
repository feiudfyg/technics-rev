<!-- SPDX-License-Identifier: AGPL-3.0-or-later -->
<!-- Copyright (C) 2026 feiudfyg -->

# EAH-AZ100 1.040 OTA test

Date: 2026-11-22

Hardware: the original Technics EAH-AZ100 (`BC:3E:0B:20:46:3C`), both earbuds,
connected to Windows over Classic Bluetooth SPP. The current replacement unit
is `BC:3E:0B:35:AD:61` on stock 1.040.

Firmware:

```text
file:   firmware/EAH-AZ100_SW1.040_market_release.bin
bytes:  2,195,232
sha256: e89e4880849d2d93d028642c7d364567ae64f4603e2b31c831be5cd81157f583
crc32:  2be1eadc
```

Command:

```powershell
python tools\win_ota.py update `
  --mac <headset-mac> `
  --file firmware\EAH-AZ100_SW1.040_market_release.bin `
  --crc 2be1eadc --model EAH-AZ100 --expect-version 1.040 --min-battery 70 --yes
```

## Result

The update completed and the headset rebooted. Post-update readout:

```text
left:  JNZ1ZE 1.040
right: JNZ1ZE 1.040
state: 257/257 (move-work-area-complete/idle)
```

## Sequence observed

1. Preflight: file header SHA256 and CRC32 matched; both batteries above 70%;
   initial FOTA state was `65535/65535` (no staged image) and partition was
   `storage=0`, both sides `0x004BE000` / `0x341000`.
2. Start: `7176 {3,1}` -> `0x5D 03 01`; transmit interval -> `0x5D`; `7178` ->
   `0x5B` ACK; `7184` -> `0x5D`.
3. Erase both sides: 536 x `1074`, about 55 s in the first pass.
4. Program 8,562 pages (4,281 commands of two pages), about 120 s.
5. Agent integrity passed; partner integrity returned status `1` and partner
   stayed at `769` while agent reached `785`.
6. Role switch was sent; the SPP link dropped and was reopened.
7. Second pass erased only the new agent and reprogrammed the image, about
   132 s total.
8. Both sides reached `785`; `7185` commit was sent. The device disconnected
   (expected).
9. After reboot, both versions were `JNZ1ZE 1.040` and state was `257/257`.

## Notes

- `7174` (write state), `7178` (start transaction) and `1026` (page program)
  return a bare `0x5B` ACK; waiting for a `0x5D` indication here times out.
- `7176`, `7196`, `7184`, `1074`, `7169`, `7187` and `7186` use `0x5D`
  indications.
- The normal "program agent, agent mirrors to partner" path did not make the
  partner ready in this run. The role-switch fallback handled it correctly.
- Reflashing the same version was accepted by the device.
- The first attempt before the ACK fixes failed at `7178`; it did not erase or
  program anything. Power-cycling both earbuds cleared the state.
