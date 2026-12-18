<!-- SPDX-License-Identifier: AGPL-3.0-or-later -->
<!-- Copyright (C) 2026 feiudfyg -->

# Security observations

These are observations from the v5.0.1 APK, the live metadata service and the
EAH-AZ100 hardware. No vendor service credentials are included in this
repository. The firmware AES key recovered from the bootloader is documented
below; it is not a cloud credential.

## Metadata service

- HTTP Digest credentials for firmware metadata are hardcoded in the APK and
  differ by hardware generation.
- The `x-ID` header is not bound to a real device identity; a placeholder value
  is accepted.
- The server does enforce the model in the `User-Agent` and path.
- TLS uses a pinned, self-signed Panasonic appliance CA with a hardcoded
  hostname verifier.

## Firmware package

- The stock app verifies `sha256(file[0x100:])` against the 32-byte header.
  It does not verify the XML CRC32 during download, and it does not parse or
  decrypt the TLV payload. This repository's Android updater and tools
  additionally check expected size, CRC32 and whole-file SHA-256 before
  writing.
- The metadata XML is not signed.
- Neither the stock app nor the device container carries a firmware signature
  that the app verifies before transfer.
- A local MITM with a trusted certificate, or a modified app, could therefore
  serve a different package that passes the header hash/CRC checks.
- All current packages use `LZMA_AES`: the firmware blob is AES-CBC encrypted
  and then LZMA compressed. The app, XML and container header do not contain
  the key. The default Airoha ATK key/IV does not decrypt Technics packages.
- The bootloader is not updated by the normal FOTA package and contains a
  hardcoded AES-128 key/IV:
  - IV: `nt79lw7tpmd70qso` at flash `0x0800BA88`
  - key: `asny5xtsxbvb6ziq` at flash `0x0800BB62`
- The same key decrypts both the 1.030 and 1.040 packages; all section
  SHA-256 values match after decryption.
- The container carries SHA-256 section hashes, not an RSA/ECDSA signature.
  Only the bootloader can confirm whether an image is accepted, and any
  secure-boot/rollback policy is separate from the container hash.
- On 1.040, RACE `1027` reads are restricted to the FOTA staging area and
  RACE `0x1680` (read RAM) is silent. On 1.030, `1027` can read the full flash
  and `0x1680` can read RAM. A 1.030 downgrade followed by `0x1680`/`1027`
  reads is how the key was recovered. See `docs/az100-downgrade-key.md`.
- Downgrading from 1.040 to 1.030 is accepted by the device; the version string
  changes from `JNZ1ZE 1.040` to `JNZ1ZD 1.030`.

This does not imply that the headset bootloader accepts arbitrary images; the
SoC may enforce its own signature, version or image-format checks.

## Embedded material

- `assets/sdmcacert.pem` is a public CA certificate used for pinning.
- `assets/client.pem` contains a private key for a Panasonic cloud client. It
  is not needed for FOTA and is not part of this repository.

## Device settings

- PANA RACE commands (IDs 0..118) expose customer settings with no
  authentication or pairing-bound authorization beyond the Bluetooth link.
- `SAFE_MAX_VOL` (GET 92 / SET 93), `MULTI_POINT` (50/51), `LE_AUDIO` (89/90)
  and the other settings in `docs/az100-modding.md` can be read/written by any
  connected RACE client.
- `LE_AUDIO` 1 switches the device into LE Audio mode, disables classic SPP and
  leaves only the proprietary RACE GATT service for recovery. `LE_AUDIO` 0 can
  be written back over that GATT service.
- NVDM also stores per-unit calibration data. It is not authenticated, so a
  client that can write numeric NVDM keys can damage ANC/sensor calibration.

## Update channel

- The write path is RACE over SPP, not an authenticated secure boot protocol.
- The protocol has stage values and SHA256 chunk comparison, but the app-side
  implementation is not a security boundary.
- Interrupting a transfer can leave the staging area incomplete; the commit
  step is the point of no return.

## Responsible use

Only update hardware you own. Verify model, version, package hashes and battery
state before writing. The unmodified OTA path has been validated on an
EAH-AZ100. One modified app-only test image was committed and did not boot;
it is quarantined and must not be flashed. See
`docs/postmortem-az100-lhdc-flash.md`.
