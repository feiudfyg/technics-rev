<!-- SPDX-License-Identifier: AGPL-3.0-or-later -->
<!-- Copyright (C) 2026 feiudfyg -->

# Airoha RACE / FOTA protocol

The app talks to Airoha-based Technics/Panasonic headphones with the RACE
protocol. Firmware updates use the same link as normal MMI commands.

## Transports

### Bluetooth Classic SPP

- RFCOMM UUID: `00000000-0000-0000-0099-AABBCCDDEEFF`
- This is the practical path on Windows and the path the app switches to before
  an OTA even when LE Audio is connected.
- RACE frames are written as-is. The Android `H4Transport` only splits a frame
  into chunks of the link MTU; it does not add an H4 header.

### Bluetooth LE GATT

- Service: `5052494D-2DAB-0341-6972-6F6861424C45`
- TX: `43484152-2DAB-3241-6972-6F6861424C45`
- RX: `43484152-2DAB-3141-6972-6F6861424C45`
- Requested MTU: 512; max packet is `MTU - 3`.

V3+ devices use GATT when LE Audio is connected and SPP otherwise. Before an
OTA the app calls `reconnectSpp()` and uses the Classic address.

## Frame format

```text
+---------+--------+--------+--------+---------+---------+---------+
| channel | type   | len_lo | len_hi | id_lo   | id_hi   | payload |
+---------+--------+--------+--------+---------+---------+---------+
```

- `channel`: `0x05` normally; `0x15` (`0x05 | 0x10`) after FOTA start.
- `len`: payload length + 2 (the 16-bit RACE id is included).
- `type`:
  - `0x5A` command, response required
  - `0x5B` response
  - `0x5C` command, no response
  - `0x5D` indication
- For responses/indications, byte `raw[6]` is the status and `raw[7:]` is data.
- Live devices commonly send a bare `0x5B` ACK first and the real payload as a
  `0x5D` indication. Query code must wait for the indication where applicable.

Example: battery query for role 0.

```text
TX  05 5a 03 00 d6 0c 00
RX  05 5b 03 00 d6 0c 00                 # ACK, no data
RX  05 5d 05 00 d6 0c 00 00 5d           # status=0, role=0, battery=0x5d
```

## Response types that matter

The device does not use `0x5B` and `0x5D` consistently. The observed behavior
for the commands used by this project is:

| Command | Real response |
|---|---|
| 3284 check agent right | `0x5B` with data |
| 3286 battery | `0x5D` |
| 7175 version | `0x5D` |
| 7172 single state | `0x5B` with data |
| 7168 single partition | `0x5B` with data |
| 7186 TWS state | `0x5D` |
| 7188 TWS partition | `0x5D` |
| 7176 start | `0x5D` |
| 7196 transmit interval | `0x5D` |
| 7178 start transaction | bare `0x5B` ACK |
| 7184 TWS start transaction | `0x5D` |
| 7174 write state | bare `0x5B` ACK |
| 7187 TWS write state | `0x5D` |
| 1074 / 1028 erase | `0x5D` |
| 1026 page program | bare `0x5B` ACK |
| 7169 integrity | `0x5D` |
| 7185 TWS commit | `0x5B` ACK, then disconnect |

Treating an empty `0x5B` ACK as the result when a `0x5D` payload is expected
will make the transfer advance before the device is ready. Conversely, waiting
for `0x5D` after `7178`, `7174` or `1026` will time out.

## Important RACE ids

| ID | Name | Purpose |
|---:|---|---|
| 3284 | check agent right | Returns whether the connected agent is the right earbud |
| 3286 | get battery | Payload `{role}`; indication data `{role, percent}` |
| 3287 | role switch | RHO; device disconnects |
| 7168 | partition info | Single-FOTA partition address/length |
| 7169 | integrity check | Payload `{1, role, storage}` |
| 7170 | commit | Single commit |
| 7171 | stop | Cancel/abort |
| 7172 | query state | Single FOTA state |
| 7174 | write state | Single FOTA state transition |
| 7175 | get version | Indication data `{role, len, ascii version}` |
| 7176 | start | Payload `{recipient, mode}` |
| 7178 | start transaction | Single/agent |
| 7183 | internal flash SHA256 | Compare internal image |
| 7184 | TWS start transaction | Twin |
| 7185 | TWS commit | Twin |
| 7186 | TWS query state | Indication `{agent u16, partner u16}` |
| 7187 | TWS write state | Payload `{agent u16, partner u16}` |
| 7188 | TWS query partition | Indication with both addresses |
| 7189 | TWS cancel | Abort |
| 7190 | FOTA erase status | Erased bitmap per 256 KB |
| 7193 | active preparation | Optional |
| 7195 | ping | Keepalive |
| 7196 | transmit interval | Payload `{1, role}` |
| 1026 | storage page program | 256-byte pages |
| 1027 | storage page read | Read back |
| 1028 | storage partition erase | Single |
| 1072 | storage lock/unlock | Optional |
| 1073 | storage SHA256 | Compare staging content |
| 1074 | TWS storage partition erase | Both sides in one command |
| 1075 | erased status | 4 KB page bitmap |
| 1794 | flash protect | Optional |
| 1796 | flash sector erase | Single flash path |
| 1799 | flash page program | Alternate program path |
| 1807 | TWS flash erase | Both sides |
| 2561 | NV write | Post-update NV |

## Stage values

| Value | Meaning |
|---:|---|
| 256 | FW_MOVE_WORKING_AREA_START |
| 257 | FW_MOVE_WORKING_AREA_COMPLETE (normal/idle) |
| 258 | FW_MOVE_WORKING_AREA_FAIL |
| 512 | single erase start |
| 513 | single erase complete |
| 528 | single write start |
| 529 | single integrity success |
| 768 | TWS erase start |
| 769 | TWS erase complete |
| 784 | TWS write start |
| 785 | TWS integrity success |
| 800 | TWS filesystem erase start |
| 801 | TWS filesystem restore needed |
| 802 | TWS filesystem update complete |
| 816 | TWS NV key update start |
| 832 | TWS NV success |
| 833 | TWS filesystem NV success |
| 834 | TWS filesystem restore failure |

A fresh device normally reports `257 / 257`. Both `785` means the staged image
is ready to commit.

## Initial query and decision

```text
3284                                  check agent side
3286 {0} / {1}                        battery agent/partner
7175 {0} / {1}                        version agent/partner
7186                                  TWS state (or 7172 for single)
```

If both sides are `785`, the app goes straight to commit. If the agent is `785`
but the partner is not, it performs a role switch. Otherwise it starts a new
transfer.

## Partition query

Single (`7168`) payload `{0}` response data:

```text
storage_type u8 | address u32 | length u32
```

TWS (`7188`) payload `{0}` indication data:

```text
storage_type u8
agent_addr u32 | agent_len u32
partner_addr u32 | partner_len u32
```

Live AZ100 example: `storage=0`, both sides `0x004BE000`, length `0x00341000`.

## Transfer sequence

1. `7176 {3, 1}` for TWS (`{1,1}` for single), mode `1` = active.
2. `7196 {1, 0}` query transmit interval.
3. `7178` / `7184` start transactions.
4. `7174` state `0x300`; `7187` TWS state `0x300/0x300`.
5. Query erase status (`1075` / `7190`) per 256 KB chunk.
6. Optional SHA256 compare (`1073` / `7183`) per 256 KB or 4 KB chunk.
7. Erase both partitions with `1074` (18-byte payload):

   ```text
   agent_storage u8 | agent_len u32 | agent_addr u32
   partner_storage u8 | partner_len u32 | partner_addr u32
   ```

   Each command erases one 4 KB page; a zero address/length means "skip".
   Single erase uses `1028 {storage, addr, length}`.
8. `7174` state `0x301`; `7187` state `0x301/0x301`.
9. `7174` state `0x310`; `7187` TWS state `0x310/0x310`.
10. Program pages with `1026`:

    ```text
    storage u8 | page_count u8 |
      [crc8 u8 | address u32 | 256 bytes] * page_count
    ```

    Active mode uses two pages per command. Addresses are
    `partition_start + file_offset`. The app skips all-`0xFF` pages.
11. `7169 {1, 0, storage}` integrity for agent, then `7169 {1, 1, storage}`
    for partner. `7174` state `0x311`; `7187` state `0x311/0x311`.
12. `7186` query state. Both `785` -> `7185` TWS commit or `7170 {0}` single
    commit. The device disconnects/reboots. A disconnect during commit is
    treated as success.
13. If only the agent reaches `785`, send `3287` role switch. The device
    disconnects; reconnect to the same SPP address and repeat for the other
    side. The app allows up to three role switches.

The normal TWS path erases both sides but programs only the agent. The agent
mirrors the writes to the partner; role switch is the fallback/recovery path.

## CRC8

Page CRC8 matches `com.airoha.libutils.CRC8`:

- polynomial `0x31`, MSB-first, initial value 0;
- after the loop, reverse the bits of each nibble and swap the nibbles.

`tools/race_proto.py` implements this as `crc8(data)`.

## Erase-status bitmap

`1075` / `7190` payload:

```text
storage_type u8 | role u8 | address u32 | length u32
```

Response data:

```text
role u8 | address u32 | length u32 | bitmap_len u16 | bitmap
```

The bitmap has one bit per 4 KB page, MSB first. `1` means erased.

## SHA256 comparison

`1073` / `7183` payload:

```text
storage_type u8 | role u8 | address u32 | length u32
```

Response data contains the SHA256 at `data[10:42]`. The app compares this with
the corresponding chunk of the firmware package to skip identical regions.

## Battery and timing

- App warning thresholds: 40% AZ70/A1000, 60% A800, 70% other models.
- Library flash thresholds: 40% AZ70 only; commit thresholds 20% AZ70,
  30% A800/A1000, 40% others.
- Response timeout 9 s; commit/role-switch timeout 15 s; three retries.
- Active mode: two pages per command, no deliberate delay.
- Background/adaptive: one or three pages with roughly 200 ms spacing.

## Cancel/stop

`7171` payload:

```text
7 | recipient (3 TWS, 1 single) | reason
```

Reasons: `0` cancel, `1` fail, `2` timeout, `3` partner lost, `4` not allowed.

## Error names

`RESPONSE_TIMEOUT`, `BATTERY_LEVEL_LOW`, `FOTA_BIN_FILE_SIZE_TOO_LARGE`,
`PING_FAIL`, `RHO_FAIL`, `COMMIT_FAIL`, `CMD_RETRY_FAIL`, `FOTA_START_FAIL`,
`UNEXPECTED_RHO`, `USER_CANCELED`, `DEVICE_CANCELLED`,
`ABNORMALLY_DISCONNECTED`.
