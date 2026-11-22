# Security observations

These are observations from the v5.0.1 APK and the live metadata service. No
vendor credentials or private keys are included in this repository.

## Metadata service

- HTTP Digest credentials for firmware metadata are hardcoded in the APK and
  differ by hardware generation.
- The `x-ID` header is not bound to a real device identity; a placeholder value
  is accepted.
- The server does enforce the model in the `User-Agent` and path.
- TLS uses a pinned, self-signed Panasonic appliance CA with a hardcoded
  hostname verifier.

## Firmware package

- The app verifies `sha256(file[0x100:])` against the 32-byte header and,
  optionally, CRC32 against the XML.
- The metadata XML is not signed.
- The app does not verify a firmware signature before transfer.
- A local MITM with a trusted certificate, or a modified app, could therefore
  serve a different package that passes the header hash/CRC checks.
- However, all current packages use `LZMA_AES`: the firmware blob is AES-CBC
  encrypted and then LZMA compressed. The vendor AES key/IV is not in the app,
  the XML, or the container header. The default Airoha ATK key/IV does not
  decrypt Technics packages.
- The container carries SHA-256 section hashes, not an RSA/ECDSA signature.
  Only the bootloader can confirm whether an image is accepted, and it is the
  component that holds the decryption key and any secure-boot/rollback policy.
- RACE `1027` read-only probes can read the erased FOTA staging area and the
  last flash page, but not the bootloader or running image, so the key cannot
  be extracted this way.

This does not imply that the headset bootloader accepts arbitrary images; the
SoC may enforce its own signature, encryption, version or image-format checks.

## Embedded material

- `assets/sdmcacert.pem` is a public CA certificate used for pinning.
- `assets/client.pem` contains a private key for a Panasonic cloud client. It
  is not needed for FOTA and is not part of this repository.

## Update channel

- The write path is RACE over SPP, not an authenticated secure boot protocol.
- The protocol has stage values and SHA256 chunk comparison, but the app-side
  implementation is not a security boundary.
- Interrupting a transfer can leave the staging area incomplete; the commit
  step is the point of no return.

## Responsible use

Only update hardware you own. Verify model, version, package hashes and battery
state before writing. The unmodified OTA path has been validated on an
EAH-AZ100; modified containers have not been tested.
