<!-- SPDX-License-Identifier: AGPL-3.0-or-later -->
<!-- Copyright (C) 2026 feiudfyg -->

# EAH-AZ100 1.030 downgrade and AES key recovery

Date: 2026-11-22

Hardware: the original Technics EAH-AZ100 (`BC:3E:0B:20:46:3C`), both earbuds,
over Classic Bluetooth SPP. Initial firmware: `JNZ1ZE 1.040`. The old MAC is
historical; the current replacement unit is `BC:3E:0B:35:AD:61` on stock 1.040.

This test was done on owned hardware. The downgrade and the read probes are
safe only if the transfer is not interrupted; a failed commit can brick the
headset.

## 1. Obtain 1.030

The metadata endpoint still returns 1.040, but the download server keeps the
older package under the versioned path:

```text
https://appsdmfdl.svrpf.jp/dl/EAH-AZ100/BT_00103000/EAH-AZ100_SW1.030_market_release.bin
```

The same HTTP Digest credentials and User-Agent rules as 1.040 are required.

```text
bytes:        2,194,640 (0x217cd0)
sha256:       794901209e56f9ec55504ba6da0518f26a7b663608d32d36f0b79d2bd0baaa39
crc32:        245b7819
header SHA:   5b9108fdcbe345a11df4fb46d74a41ed2a935f7a03a6caf0fa127c296c2c44cf
firmware:     offset=0x1000 size=0x216cd0
sections:     3 (same layout as 1.040)
device:       ab158x / earbuds_ref_design
```

## 2. Downgrade

Preflight and update:

```powershell
python tools\win_ota.py update `
  --mac <headset-mac> `
  --file firmware\EAH-AZ100_SW1.030_market_release.bin `
  --model EAH-AZ100 --expect-version 1.030 --crc 245b7819 `
  --min-battery 70 --yes
```

The device accepted the older image; there was no visible rollback rejection.
The transfer took the same two-pass path as the 1.040 test (partner integrity
needed a role switch). After commit and reboot:

```text
left:  JNZ1ZD 1.030
right: JNZ1ZD 1.030
state: 257/257 (idle)
```

The version prefix changed from `JNZ1ZE` to `JNZ1ZD`, matching a real 1.030
build.

## 3. Read interfaces on 1.030

1.040 blocks both useful primitives:

- `0x1680` (read address / RAM read) returns no frame.
- `1027` (storage page read) only works on the FOTA staging area.

On 1.030 both work:

- `0x1680` payload `00 00 + u32 address` returns
  `status:u16 + address:u32 + value:u32` and can read RAM.
- `1027` payload `{0, 1, addr_u32}` returns status 0 and 256 bytes for the full
  `0x00000000..0x007ff000` flash range.
- `0x00000000` and `0x08000000` are aliases of the same flash.

The flash partition table at offset 0 is also readable. Relevant entries:

```text
0x08003000 size 0x00010000   bootloader (contains the crypto strings)
0x08013000 size 0x0010f000   patch/data section
0x08122000 size 0x00230000   main application
0x084be000 size 0x00342000   FOTA staging
```

## 4. Key location

The bootloader contains two adjacent 16-byte ASCII strings:

```text
flash 0x0800BA88: 6e 74 37 39 6c 77 37 74 70 6d 64 37 30 71 73 6f
                  "nt79lw7tpmd70qso"          (IV)

flash 0x0800BB62: 61 73 6e 79 35 78 74 73 78 62 76 62 36 7a 69 71
                  "asny5xtsxbvb6ziq"          (AES-128 key)
```

The FOTA payload at 0x1000 is AES-128-CBC, so the first decryption attempt was:

```text
key = asny5xtsxbvb6ziq
IV  = nt79lw7tpmd70qso
```

It produced a valid LZMA-alone stream:

```text
5d 00 40 00 00 00 e0 38 00 00 00 00 00
props=0x5D  dict=0x00400000  unpacked=0x38e000
```

Full decryption gives 3,727,360 bytes (0x38e000), and all three section
SHA-256 values match the container's `INTEGRITY_VERIFY_INFO`.

The same key/IV decrypts the 1.040 package as well; the key did not rotate
between builds. The bootloader itself is not part of the normal FOTA package,
which is why the key survives version changes.

## 5. Reproduce

```powershell
python tools\fw_package.py firmware\EAH-AZ100_SW1.040_market_release.bin `
  --decrypt --key 61736e793578747378627662367a6971 `
  --iv 6e7437396c773774706d64373071736f `
  --out work\EAH-AZ100_1.040.dec.bin --extract work\EAH-AZ100_1.040.sections
```

The extraction subtracts `firmware_offset` from each MOVER_INFO
`source_offset`, because the LZMA stream starts at the firmware blob and not
at the beginning of the logical image.

## 6. Security implications

- The 1.040 RACE hardening removed `0x1680` and narrowed `1027`; it did not
  change the firmware encryption key.
- A user who can flash 1.030 can read the bootloader and recover the key.
- The container has no RSA/ECDSA signature. With the key it is possible to
  decrypt, modify, recompress, re-encrypt and update the header hashes.
- One modified app-only image was later committed and did not boot. The likely
  cause is that repacking changed the LZMA properties from stock `0x5d` to
  `0x2d`; the exact boot-time rejection is unconfirmed. The image is
  quarantined. See `docs/postmortem-az100-lhdc-flash.md`.
- Rollback, secure-boot and image-format checks may exist outside the
  container. Do not flash a modified image without a recovery path.
