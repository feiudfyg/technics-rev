# SPDX-License-Identifier: AGPL-3.0-or-later
# Copyright (C) 2026 feiudfyg

"""RACE/Airoha FOTA framing used by Panasonic/Technics Audio Connect.

Frame (over SPP or BLE GATT):
  0x05 | app_flag(0x10 after FOTA start) | type | len_lo | len_hi | id_lo | id_hi | payload
  len = len(payload) + 2 (the race id is included in the length)

Command type: 0x5A (need response)
Response:     0x5B
No-response:  0x5C
Indication:   0x5D

Responses/indications carry a status byte at raw[6], then command-specific data.
"""
from __future__ import annotations

import struct
from dataclasses import dataclass

CHANNEL = 0x05
FOTA_FLAG = 0x10
CMD_NEED_RESP = 0x5A
RESPONSE = 0x5B
CMD_NO_RESP = 0x5C
INDICATION = 0x5D

# RACE ids used by the FOTA flow.
RACE_CHECK_AGENT = 3284
RACE_GET_BATTERY = 3286
RACE_ROLE_SWITCH = 3287
RACE_FOTA_GET_VERSION = 7175
RACE_FOTA_QUERY_STATE = 7172
RACE_FOTA_WRITE_STATE = 7174
RACE_FOTA_START = 7176
RACE_FOTA_START_TRANSACTION = 7178
RACE_FOTA_STOP = 7171
RACE_FOTA_INTEGRITY_CHECK = 7169
RACE_FOTA_PARTITION_INFO = 7168
RACE_FOTA_TWS_QUERY_PARTITION = 7188
RACE_FOTA_TWS_QUERY_STATE = 7186
RACE_FOTA_TWS_WRITE_STATE = 7187
RACE_FOTA_TWS_START_TRANSACTION = 7184
RACE_FOTA_TWS_COMMIT = 7185
RACE_FOTA_QUERY_TRANSMIT_INTERVAL = 7196
RACE_FOTA_PING = 7195
RACE_FOTA_COMMIT = 7170
RACE_STORAGE_GET_PARTITION_ERASED = 1075
RACE_STORAGE_GET_SHA256 = 1073
RACE_STORAGE_PARTITION_ERASE = 1028
RACE_STORAGE_PAGE_PROGRAM = 1026
RACE_TWS_STORAGE_PARTITION_ERASE = 1074
RACE_TWS_FLASH_PARTITION_ERASE = 1807

BITREV4 = [0, 8, 4, 12, 2, 10, 6, 14, 1, 9, 5, 13, 3, 11, 7, 15]


def _make_crc8_table() -> list[int]:
    table = []
    for i in range(256):
        crc = i
        for _ in range(8):
            crc = ((crc << 1) ^ 0x31) & 0xFF if crc & 0x80 else (crc << 1) & 0xFF
        table.append(crc)
    return table


CRC8_TABLE = _make_crc8_table()


def crc8(data: bytes, init: int = 0) -> int:
    """Match com.airoha.libutils.CRC8: CRC-8/ATM, then reverse each nibble."""
    crc = init & 0xFF
    for b in data:
        crc = CRC8_TABLE[crc ^ b]
    return BITREV4[crc >> 4] | (BITREV4[crc & 0x0F] << 4)


def frame(race_id: int, payload: bytes = b"", *, fota: bool = True,
          frame_type: int = CMD_NEED_RESP) -> bytes:
    payload = bytes(payload)
    length = len(payload) + 2
    channel = CHANNEL | (FOTA_FLAG if fota else 0)
    return struct.pack("<BBBBH", channel, frame_type, length & 0xFF,
                       (length >> 8) & 0xFF, race_id) + payload


def u16(v: int) -> bytes:
    return struct.pack("<H", v & 0xFFFF)


def u32(v: int) -> bytes:
    return struct.pack("<I", v & 0xFFFFFFFF)


def read_u16(b: bytes, off: int = 0) -> int:
    return struct.unpack_from("<H", b, off)[0]


def read_u32(b: bytes, off: int = 0) -> int:
    return struct.unpack_from("<I", b, off)[0]


@dataclass
class Frame:
    raw: bytes
    channel: int
    frame_type: int
    race_id: int
    payload: bytes

    @property
    def fota(self) -> bool:
        return bool(self.channel & FOTA_FLAG)

    @property
    def status(self) -> int | None:
        return self.raw[6] if self.frame_type in (RESPONSE, INDICATION) and len(self.raw) > 6 else None

    @property
    def data(self) -> bytes:
        """Response/indication data after the status byte."""
        if self.frame_type in (RESPONSE, INDICATION):
            return self.raw[7:]
        return self.payload


def take_frame(buf: bytearray) -> Frame | None:
    while len(buf) >= 1 and buf[0] not in (CHANNEL, CHANNEL | FOTA_FLAG, 0x07):
        del buf[0]
    if len(buf) < 4:
        return None
    length = buf[2] | (buf[3] << 8)
    total = 4 + length
    if length < 2 or length > 8192:
        del buf[0]
        return None
    if len(buf) < total:
        return None
    raw = bytes(buf[:total])
    del buf[:total]
    return Frame(raw=raw, channel=raw[0], frame_type=raw[1],
                 race_id=raw[4] | (raw[5] << 8), payload=raw[6:])
