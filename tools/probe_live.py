#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-or-later
# Copyright (C) 2026 feiudfyg

"""Dump raw RACE replies from a live headset."""
import sys, time
import race_proto as rp
from win_ota import BridgeTransport

if len(sys.argv) < 2:
    sys.exit("usage: python tools/probe_live.py <headset-mac>")
MAC = sys.argv[1]


def drain(t, seconds=0.6):
    end = time.monotonic() + seconds
    while True:
        try:
            f = t.read_frame(max(0.05, end - time.monotonic()))
        except TimeoutError:
            return
        print(f"  drain raw={f.raw.hex()} type=0x{f.frame_type:02X} "
              f"id=0x{f.race_id:04X} status={f.status} data={f.data.hex()}")


def ask(t, race_id, payload=b"", wait=2.0, fota=False):
    cmd = rp.frame(race_id, payload, fota=fota)
    print(f"\n>> id=0x{race_id:04X} payload={payload.hex()} frame={cmd.hex()}")
    t.send_frame(cmd)
    end = time.monotonic() + wait
    got = []
    while time.monotonic() < end:
        try:
            f = t.read_frame(max(0.1, end - time.monotonic()))
        except TimeoutError:
            break
        got.append(f)
        print(f"<< raw={f.raw.hex()}")
        print(f"   type=0x{f.frame_type:02X} id=0x{f.race_id:04X} "
              f"status={f.status} data={f.data.hex()} ({len(f.data)} bytes)")
    if not got:
        print("<< (no frame)")
    time.sleep(0.2)


t = BridgeTransport(MAC)
try:
    t.open()
    time.sleep(0.5)
    print("drain after connect:")
    drain(t, 1.0)
    ask(t, rp.RACE_CHECK_AGENT)
    ask(t, rp.RACE_GET_BATTERY, b"\x00")
    ask(t, rp.RACE_GET_BATTERY, b"\x01")
    ask(t, rp.RACE_FOTA_GET_VERSION, b"\x00")
    ask(t, rp.RACE_FOTA_GET_VERSION, b"\x01")
    ask(t, rp.RACE_FOTA_TWS_QUERY_STATE)
    ask(t, rp.RACE_FOTA_QUERY_STATE)
    ask(t, rp.RACE_FOTA_PARTITION_INFO, b"\x00", fota=False)
    ask(t, rp.RACE_FOTA_TWS_QUERY_PARTITION, b"\x00", fota=False)
finally:
    t.close()
