<!-- SPDX-License-Identifier: AGPL-3.0-or-later -->
<!-- Copyright (C) 2026 feiudfyg -->

# Firmware metadata and download flow

This is the app-side firmware acquisition path reconstructed from the v5.0.1
APK and confirmed against the live vendor endpoints.

## Metadata request

```text
GET https://appsdmvchk.svrpf.jp/pinfo/{FOTA_TAG}/
Authentication: HTTP Digest (MD5, no qop)
User-Agent: {model} BT_00{last 5 digits of current fw}00
x-ID: {headset MAC without colons} or FFFFFFFF... for RED-law models
```

The digest credentials are hardcoded in the APK per hardware generation. They
are not included in this repository; see `tools/credentials.example.json`.

The server validates that the `User-Agent` model matches the path. Regional
variants are normalized: for example `/pinfo/EAH-AZ100G/` returns 404, while
`/pinfo/EAH-AZ100/` with UA `EAH-AZ100 ...` succeeds.

## Response XML

```xml
<PrgRes>
  <ProgramInfo MODEL="EAH-AZ100" ID="BT_00104000"/>
  <Group ID="1">
    <Target name="BT" ver="00104000">
      <URI no="1" crc="2be1eadc" size="00217f20">
        https://appsdmfdl.svrpf.jp/dl/EAH-AZ100/BT_00104000/EAH-AZ100_SW1.040_market_release.bin
      </URI>
    </Target>
  </Group>
</PrgRes>
```

The app selects the first `Target name="BT"` whose URI contains the expected
model name. Version handling:

- `00104000` -> display `10.40`
- last five characters with the dot removed -> integer `1040`
- device display `1.040`

Voice guidance uses a separate tag such as `VG-AZ100` and `Target name="VG"`.

## Download

The stock download client uses the same Digest credentials, `x-ID` and a
`User-Agent` built from the current firmware. The file is saved as
`AirohaFirm{Model}.bin` in the app's private files directory.

The stock app does **not** verify the XML CRC during download; it checks the
SHA-256 stored in the first 32 bytes of the package. This repository's
`fota_client.py` and Android updater additionally verify the expected size,
CRC32 and whole-file SHA-256 before any write. The package layout and the
header/payload relationship are documented in `docs/firmware-format.md`.

## Package verification

```text
file_size            == XML size
crc32(entire file)   == XML crc
sha256(file[0x100:]) == file[0:32]
bytes 32..255        == 0xFF padding
payload starts       at 0x100
```

The package header contains a format string such as `v1.0.0` (and the typo
`verion_string`) plus a chip tag:

- AZ80 package: `AB1565!`
- AZ100 / AZ100 VG package: `ab158x!`

Version strings are not stored as plaintext in the binary. The displayed
version comes from the metadata XML and the device's RACE version query.

## Version decision and cache

`DeviceManager.confirmAirohaFwVersion` caches the last access date, latest
version and URL per model in DataStore. If the server was already checked today
and a forced check was not requested, the cache is reused.

`compareFwVersion` then decides:

- server version greater than device version: download if needed, then transfer;
- downloaded version equals server version and file exists: transfer;
- server version newer than the downloaded file: delete the old file and
  download again;
- server version less than or equal to device version: delete cached file and
  mark as latest.

A separate `FwUpdatePromoteManager` fetches localized change-log XML and can
force a metadata check (`mustCheck=true`).

## Embedded single-FOTA images

The APK contains replacement-earbud images:

- EAH-AZ80 firmware 1.035
- EAH-AZ40M2 firmware 1.026

If one earbud already has the embedded version and the other does not, the app
can use `DeviceSingleFotaAiroha2` and the embedded asset for a single-sided
update instead of downloading the full TWS image.

## Known latest metadata (checked 2026)

| Model | Version | Bytes | File |
|---|---:|---:|---|
| EAH-AZ70 | 00026000 | 1,835,616 | `TWSSC_FOTA_0260_N9_CM4_DSP0_ROFS_EXTDSP.bin` |
| EAH-A800 | 00103000 | 1,330,448 | `A800_SW1.030_market_release.bin` |
| EAH-AZ60 | 00107000 | 1,370,560 | `AZ60_SW1.070_market_release.bin` |
| EAH-AZ40 | 00107000 | 1,503,408 | `AZ40_SW1.070_market_release.bin` |
| EAH-AZ80 | 00103100 | 1,696,976 | `EAH-AZ80_SW1.031_market_release.bin` |
| EAH-AZ60M2 | 00103100 | 1,697,824 | `EAH-AZ60M2_SW1.031_market_release.bin` |
| EAH-AZ40M2 | 00102000 | 1,603,536 | `EAH-AZ40M2_SW1.020_market_release.bin` |
| EAH-AZ100 | 00104000 | 2,195,232 | `EAH-AZ100_SW1.040_market_release.bin` |
| EAH-A1000 | 00102000 | 2,374,560 | `EAH-A1000_SW_FW1020_marketrelease.bin` |

The AZ100 voice-guidance package `VG-AZ100` is version `00010000` (01.00); the
Japanese asset is `VoiceGuidance_AZ100_JA_01.00.bin`, 467,056 bytes. It is a
separate FOTA container targeting the voice partitions, not the main app
sections; its in-app flash path has not been separately validated.

`firmware/MANIFEST.md` records the local SHA-256 and CRC32 values. The binaries
themselves are ignored by git.

## TLS details

The app trusts only `assets/sdmcacert.pem`, a self-signed v1 Panasonic
Appliance Secure CA valid until 2065. The hostname verifier hardcodes
`appsdmvchk.svrpf.jp` and `appsdmfdl.svrpf.jp`.

On Windows/Python, the CA can be loaded with:

```python
ctx = ssl.create_default_context(cafile="tools/certs/sdmcacert.pem")
ctx.verify_flags &= ~ssl.VERIFY_X509_STRICT
```

This is needed because OpenSSL's strict mode rejects the v1 CA even though the
chain is otherwise valid.

## AZ100G note

The retail suffix is not part of the server tag. Use:

```text
model: EAH-AZ100
UA:    EAH-AZ100 BT_00...
path:  /pinfo/EAH-AZ100/
```

Requesting `EAH-AZ100G` directly returns 404.
