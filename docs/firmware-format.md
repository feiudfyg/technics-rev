<!-- SPDX-License-Identifier: AGPL-3.0-or-later -->
<!-- Copyright (C) 2026 feiudfyg -->

# Technics / Airoha firmware container format and modding feasibility

This note covers offline container analysis and read-only experiments. The
1.030 downgrade and live key recovery are documented in
`docs/az100-downgrade-key.md`; the one modified-image test and its failure are
documented in `docs/postmortem-az100-lhdc-flash.md`. Writing modified firmware
can brick a headset.

## 1. Summary

- A downloaded `.bin` is not a raw firmware image. It is an Airoha FOTA Package
  Tool container with a `0x100`-byte header, TLV metadata, and a firmware blob.
- All current Technics packages examined (AZ70, A800, AZ60, AZ40, AZ80,
  AZ60M2, AZ40M2, AZ100, A1000) use:
  - `compression_type = 2` (`LZMA_AES`)
  - `integrity_check_type = 1` (`SHA256`)
- The firmware blob starts at `0x1000` and is **AES-CBC encrypted LZMA data**,
  not directly disassemblable code.
- The container has a SHA-256 header and per-section SHA-256 values in
  `INTEGRITY_VERIFY_INFO`. It has **no RSA/ECDSA signature**.
- The stock app verifies `sha256(file[0x100:]) == file[0:32]` when downloading;
  it does not decrypt the image or verify a firmware signature. This
  repository's downloader, verifier and Android updater additionally check the
  expected size, CRC32 and whole-file SHA-256 before writing.
- The default Airoha ATK AES key/IV (`000102...0f` / `bc66c890c4cd287c`) does
  not decrypt Technics packages.
- The vendor AES-128 key/IV was recovered from the 1.030 bootloader and works
  for both 1.030 and 1.040:
  - IV: `nt79lw7tpmd70qso` (flash `0x0800BA88`)
  - key: `asny5xtsxbvb6ziq` (flash `0x0800BB62`)
- 1.040 removes RACE `0x1680` (RAM read) and restricts `1027` (storage page
  read) to the FOTA staging area. It does not rotate the firmware key, and the
  bootloader is not updated by a normal FOTA package. See
  `docs/az100-downgrade-key.md`.
- Decryption, unpacking, modification, repacking and re-encryption are possible
  offline. One modified app-only image was flashed and did not boot; the likely
  cause is a changed LZMA property byte in the repacked stream. The image is
  quarantined. Do not treat repacking as validated.

## 2. Container layout

```text
0x0000  32 bytes   SHA-256(file[0x100:])
0x0020  224 bytes  0xFF padding
0x0100  TLV header
0x1000  firmware blob (length = BASIC_INFO.firmware_size)
EOF
```

The 32 bytes at `0x0000` must equal `SHA-256(file[0x100:])`; bytes
`0x0020..0x00FF` must all be `0xFF`.

### TLVs

All integers are little-endian.

| Type | Name | Payload |
|---|---|---|
| `0x0011` | BASIC_INFO | `u8 compression`, `u8 integrity`, `u32 firmware_offset`, `u32 firmware_size` |
| `0x0012` | MOVER_INFO | `u32 count`, then `count` entries of `{u32 source_offset, u32 decompressed_size, u32 dest_offset}` |
| `0x0013` | VERSION_INFO | container format string, e.g. `v1.0.0` or `verion_string` (sic) |
| `0x0014` | INTEGRITY_VERIFY_INFO | `u32 count`, then `count` 32-byte SHA-256 values of decompressed sections |
| `0x0020` | DEVICE_NAME_INFO | e.g. `ab158x`, `AB1565` |
| `0x0021` | DEVICE_TYPE_INFO | e.g. `earbuds_ref_design` |
| `0x00F0` | IS_NVDM_INCOMPATIBLE_FLAG | 1-byte flag |
| `0xFFFF` | end marker | none |

`MOVER_INFO.source_offset` is an offset in the complete decompressed image. The
LZMA stream starts at `BASIC_INFO.firmware_offset` (usually `0x1000`), so the
offset within the decompressed stream is
`raw_offset = source_offset - firmware_offset`. Adjacent sections satisfy:

```text
section[i].source_offset + section[i].decompressed_size == section[i+1].source_offset
```

### AZ100 1.040 example

```text
file size       0x217f20 (2,195,232)
header SHA256   59590aba8975a42fcfe4dfa071ee53c4b1b5091d833184a1059e37c414f2c655
CRC32           2be1eadc
compression     2 (LZMA_AES)
integrity       1 (SHA256)
firmware        offset=0x1000 size=0x216f20
version         v1.0.0
device          ab158x / earbuds_ref_design
sections        3
  [0] src=0x001000 size=0x0e4000 dst=0x013000
  [1] src=0x0e5000 size=0x230000 dst=0x122000
  [2] src=0x315000 size=0x07a000 dst=0x401000
```

The decompressed logical layout extends to `0x38f000`, while the container is
about 2.19 MB. The FOTA staging partition is `0x004be000`, length `0x341000`,
which holds the container, not the fully decompressed image.

## 3. Encryption and compression

Public analysis such as `ramikg/airoha-firmware-parser` agrees with the
observations here:

- `compression_type == 2`: decrypt from `firmware_offset` with AES-128-CBC,
  then decompress as LZMA1-alone.
- The LZMA header is 13 bytes: 5 property bytes plus 8 bytes of unpacked size.
  Airoha packages may store the real size; Python's `lzma` module needs the
  size changed to `0xFFFFFFFFFFFFFFFF` before decompression.
- The default ATK key/IV works for test samples but not for these Technics
  packages. The vendor key is not stored in the app or container.
- The container header has no key field and no RSA public key/signature.
  `INTEGRITY_VERIFY_INFO` contains only SHA-256 values of decompressed sections.
- Stock streams use LZMA properties `0x5d` (`lc=3, lp=0, pb=2`, dictionary
  4 MiB). The failed test image changed the properties to `0x2d`
  (`lc=0, lp=0, pb=1`) and did not boot. Keep the stock property byte unless a
  successful repack test proves otherwise.

### Read-only probe results

RACE `1027` (storage page read) on 1.040 can read:

- `0x004be000..0x007ff000` (the FOTA staging partition, erased and all `0xFF`)
  and the final config page at `0x007ff000`;
- addresses such as `0x00000000`, `0x00001000` and `0x08000000` return
  status 3.

On 1.030:

- `0x00000000..0x007ff000` is readable, including the bootloader and current
  running image. `0x00000000` and `0x08000000` alias the same flash.
- RACE `0x1680` (read address, payload `00 00 + u32 addr`) returns
  `status:u16 + address:u32 + value:u32` and can read RAM. 1.040 returns no
  frame for this command.

The key/IV are at bootloader flash offsets `0x0800BA88` and `0x0800BB62` as two
16-byte ASCII strings. Reading them through `1027` after a 1.030 downgrade is
how they were recovered.

## 4. App-side and device-side verification

Stock app (Technics Audio Connect 5.0.1):

- verifies the container header SHA-256
  (`SHA256(file[0x100:]) == file[0:32]`);
- does not verify the XML CRC32 during download and does not parse the TLV,
  decrypt the blob, or check a firmware signature;
- writes the entire container into the FOTA staging partition, then sends
  `7169` integrity check and `7185`/`7170` commit.

This repository's Android app and tools also check expected size, CRC32 and
whole-file SHA-256 before transfer.

Device side (inferred from FOTA commands and live tests):

- the bootloader parses `BASIC_INFO` and decrypts/decompresses according to
  `compression_type`;
- it writes sections according to `MOVER_INFO`;
- `7169` triggers the integrity check, and the resulting section SHA-256 must
  match `INTEGRITY_VERIFY_INFO`;
- additional version/rollback/secure-boot checks may exist. The failed modified
  image suggests at least that the boot path is sensitive to image packaging or
  content, but the exact check is unconfirmed.

Even if the app-side SHA-256 check is bypassed, the device can still reject an
image because of decryption/decompression failure, a section hash mismatch, or
another boot-time check.

## 5. Modding feasibility

### 5.1 Direct byte patching

Not viable. The firmware blob is AES-CBC ciphertext; changing bytes corrupts
plaintext blocks and breaks LZMA decompression. Updating only the container
header SHA-256 can fool the app but not device decryption.

### 5.2 Repacking with the recovered key/IV

Offline flow:

1. Read the ciphertext from `firmware_offset` and decrypt with AES-128-CBC.
2. Decompress LZMA to the logical image laid out by `MOVER_INFO`.
3. Modify the target section (code, resources or configuration).
4. Recompress each section with the **stock LZMA properties**; update
   `MOVER_INFO` `decompressed_size` and later `source_offset` values if sizes
   change.
5. Recompute each decompressed section SHA-256 and update
   `INTEGRITY_VERIFY_INFO`.
6. Encrypt with the vendor key/IV and place the result at `firmware_offset`.
7. Rebuild the TLVs (`0x11` size, `0x12`, `0x14`) and recompute the container
   header SHA-256.
8. For the stock app/server path, also recompute the XML CRC32; a custom FOTA
   tool can skip that.

Risks and unknowns:

- The container must fit in the `0x341000` staging partition.
- Section size changes alter the decompressed layout; do not change destination
  addresses casually or the bootloader may write the wrong partition.
- Device-side version, rollback, chip-model and NVDM-compatibility checks are
  not fully characterized.
- Without a hardware programmer or recovery path, a failed image can leave the
  headset unable to boot or enter FOTA.
- **A modified image was tested once:** an app-only LHDC 1.030 image passed
  offline container checks and preflight, was committed, and did not boot.
  The likely cause is the changed LZMA property byte (`0x2d` instead of
  `0x5d`). The image is quarantined; see
  `docs/postmortem-az100-lhdc-flash.md`.

If modification is attempted again, first repack the unmodified stock 1.030
image with the exact repack pipeline and verify that it boots before changing
code. Keep the stock LZMA properties and solve AES block alignment without
changing the codec parameters.

### 5.3 Unencrypted containers (`compression_type=0/1`)

The Airoha toolchain supports `NONE` and `LZMA`, but whether Technics devices
accept an unencrypted container is unknown. Even if accepted, the decompressed
image and section hashes must still be correct. Do not try this without a
recovery path.

### 5.4 More practical directions

- Runtime RACE/PANA tuning covers EQ, ANC, prompts, keys, LE Audio and most
  customer settings without modifying firmware.
- Voice-guidance packages use the same encrypted container and can be
  decrypted/repacked with the recovered key, but they do not add features.
- 1.030 exposes `0x1680` RAM reads and full `1027` flash reads for offline
  analysis; 1.040 does not.
- Keep firmware modification as a last-resort, high-risk experiment.

## 6. Tools

`tools/fw_package.py` parses and validates a container:

```powershell
python tools\fw_package.py firmware\EAH-AZ100_SW1.040_market_release.bin --crc32 2be1eadc
```

Decrypt with the recovered key/IV:

```powershell
python tools\fw_package.py firmware\EAH-AZ100_SW1.040_market_release.bin `
  --decrypt --key 61736e793578747378627662367a6971 `
  --iv 6e7437396c773774706d64373071736f `
  --out work\az100.raw --extract work\az100_sections
```

`--extract` validates each decompressed section against
`INTEGRITY_VERIFY_INFO`, reading the decompressed stream at
`source_offset - firmware_offset`. The parser also rejects any `MOVER_INFO`
destination that overlaps the partition table or bootloader ranges.

## 7. References

- `ramikg/airoha-firmware-parser` — Airoha container layout, AES-CBC/LZMA
  decryption and a 010 Editor template.
- Airoha AB1565/AB158x EVK documentation — FOTA Package Tool, `LZMA_AES`,
  SHA-256 integrity.
- `docs/protocol.md` — RACE/FOTA transfer and verification commands.
- `docs/postmortem-az100-lhdc-flash.md` — failed modified-image test.
