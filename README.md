# Technics Audio Connect reverse engineering

Research project for the firmware acquisition and OTA flow used by the
Panasonic/Technics Audio Connect Android app (`com.panasonic.technicsaudioconnect`)
with Airoha-based headphones.

Status: read-only RACE queries and a full TWS reflash of EAH-AZ100 1.040 have
been verified on real hardware. The first transfer needed the partner
role-switch recovery path; the second pass committed successfully. See
`docs/az100-ota-test.md`.

## Layout

```text
docs/                       reverse-engineering and protocol notes
  protocol.md               RACE framing, FOTA state machine, TWS flow
  firmware.md               metadata server, download and verification
  firmware-format.md        Airoha container, encryption, modding feasibility
  security.md               security observations
firmware/                   local firmware cache (binaries ignored by git)
  MANIFEST.md               sizes and hashes of the local cache
tools/
  fota_client.py            metadata query/download CLI
  fw_package.py             Airoha firmware container parser/validator
  race_proto.py             RACE framing, IDs, CRC8
  win_ota.py                Windows RFCOMM query/update PoC
  probe_live.py             raw RACE reply dumper
  RfcommBridge/             C# WinRT Bluetooth RFCOMM bridge
  certs/sdmcacert.pem       Panasonic appliance CA used by the app
artifacts/                  local APK, decompiled work, packet plans (ignored)
work/                       raw APK extraction and decompilation (ignored)
```

The original APK and extracted/decompiled files are intentionally not tracked.
Firmware binaries are also excluded from git; `firmware/MANIFEST.md` records
their hashes.

## Requirements

- Windows 10/11 with a Bluetooth adapter
- .NET SDK 11 (for `RfcommBridge`)
- Python 3.11+ and `requests`

## Build the RFCOMM bridge

```powershell
dotnet build tools\RfcommBridge\RfcommBridge.csproj -c Release
```

The bridge must be paired with the headphones in Windows first. It exposes:

```text
RfcommBridge list <mac>
RfcommBridge bridge <mac> [uuid]
```

`win_ota.py` starts the bridge in `bridge` mode automatically.

## Read the headset

```powershell
python tools\win_ota.py list  --mac <headset-mac>
python tools\win_ota.py query --mac <headset-mac>
```

`query` reads the agent side, both battery levels, both firmware versions, the
TWS FOTA state and the staging partition. It does not write to the device.

## Query/download vendor firmware metadata

The vendor endpoint uses HTTP Digest credentials that are hardcoded in the APK.
They are **not** committed here. Create a local credentials file:

```powershell
Copy-Item tools\credentials.example.json tools\local_credentials.json
# fill in the V1..V5 digest user/password values
```

Alternatively set `TECHNICS_FOTA_CREDS` to the path of a JSON file with the
same shape. Then:

```powershell
python tools\fota_client.py list
python tools\fota_client.py fw EAH-AZ100G --no-download
python tools\fota_client.py fw EAH-AZ100G
```

`tools/local_credentials.json` is ignored by git.

## OTA PoC

```powershell
python tools\win_ota.py plan `
  --file firmware\EAH-AZ100_SW1.040_market_release.bin `
  --agent 0x08000000 --partner 0x08000000
```

`plan` only prints the RACE byte stream. The real command is:

```powershell
python tools\win_ota.py update `
  --mac <headset-mac> `
  --file firmware\EAH-AZ100_SW1.040_market_release.bin
```

The update command queries the real partition addresses, erases/programs the
agent, runs integrity checks and commits. If the partner does not reach state
785, it performs a role switch, reconnects and repeats the write for the other
side. This path has been exercised on an EAH-AZ100.

Use `--preflight` first to validate the file, model, battery, idle state and
partition without writing anything.

## Firmware container

The downloaded `.bin` is an Airoha FOTA container: a 0x100-byte header, TLV
metadata, and an AES-CBC encrypted LZMA blob. All current Technics packages use
`LZMA_AES` with SHA-256 integrity. The container has no RSA signature, but the
vendor AES key/IV is not present in the app or metadata; the default Airoha ATK
key does not work. See `docs/firmware-format.md` for the format and the
limitations of modifying it.

Inspect a package:

```powershell
python tools\fw_package.py firmware\EAH-AZ100_SW1.040_market_release.bin `
  --crc32 2be1eadc
```

The parser validates the header SHA-256, padding, TLV layout, section chain and
optionally the XML CRC32. It does not need the AES key. `--decrypt` is available
if a key/IV is supplied later.

## Safety

- Do not interrupt an update once it starts.
- Use a charged headset and a stable Bluetooth link.
- Disconnect the phone app and other audio links first.
- Verify the firmware model and version before writing.
- Treat the update command as capable of bricking the device.
