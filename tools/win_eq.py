#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-or-later
# Copyright (C) 2026 feiudfyg

"""Send/save a custom parametric EQ on Technics/Panasonic Airoha headsets.

The stock app exposes only 8 graphic sliders, but the firmware PEQ is
parametric. `libnative-peq.so` supports an arbitrary number of bands; a
10-band payload is accepted by EAH-AZ100 firmware 1.030 (status 0).

Realtime update (volatile):
  py -3.12 tools/win_eq.py --mac BC:3E:0B:20:46:3C \\
      --bands '[["peaking",1000,6,2.0]]'

Save to a custom-EQ slot (persistent NVDM E42C/D/E + EF00/01/02):
  py -3.12 tools/win_eq.py --mac BC:3E:0B:20:46:3C --save-slot 3 \\
      --bands '[["peaking",1000,6,2.0]]'

The old slot contents are backed up to work/nv_backup_*.json before writing.
Realtime EQ is volatile; a power cycle restores the stored preset.
"""
from __future__ import annotations

import argparse
import base64
import json
import os
import struct
import subprocess
import sys
import tempfile
import time
from pathlib import Path

import race_proto as rp
from win_ota import BridgeTransport, RaceError, DEFAULT_UUID

HERE = Path(__file__).resolve().parent
ROOT = HERE.parent
RACE_PEQ_REALTIME = 3587
RACE_PEQ_SET_GROUP = 2304
RACE_PEQ_GET_GROUP = 2305
RACE_NV_READ = 2560
RACE_NV_WRITE = 2561
DEFAULT_MAC = os.environ.get("TECHNICS_MAC", "")

TYPE_BY_NAME = {
    "xpf_lpf": 0, "xpf_hpf": 1, "peaking": 2, "low_shelf": 3, "high_shelf": 4,
}
TYPE_BY_NUM = {0: "xpf_lpf", 1: "xpf_hpf", 2: "peaking",
               3: "low_shelf", 4: "high_shelf"}
SLOT_KEYS = {
    1: (0xE42C, 0xEF00),
    2: (0xE42D, 0xEF01),
    3: (0xE42E, 0xEF02),
}
FLAT_BANDS = [
    {"type": 2, "freq": 20.0, "gain": 0.0, "q": 1.0},
    {"type": 2, "freq": 110.0, "gain": 0.0, "q": 1.0},
    {"type": 2, "freq": 250.0, "gain": 0.0, "q": 3.0},
    {"type": 2, "freq": 500.0, "gain": 0.0, "q": 3.0},
    {"type": 2, "freq": 1000.0, "gain": 0.0, "q": 3.0},
    {"type": 2, "freq": 2500.0, "gain": 0.0, "q": 3.5},
    {"type": 2, "freq": 4000.0, "gain": 0.0, "q": 3.5},
    {"type": 2, "freq": 8000.0, "gain": 0.0, "q": 3.5},
    {"type": 2, "freq": 12000.0, "gain": 0.0, "q": 3.5},
]


def parse_bands(raw: str) -> list[dict]:
    obj = json.loads(raw)
    out = []
    for item in obj:
        if isinstance(item, dict):
            t = item.get("type", "peaking")
            t = TYPE_BY_NAME[t] if isinstance(t, str) else int(t)
            if not item.get("enabled", True):
                continue
            out.append({"type": t, "freq": float(item["freq"]),
                        "gain": float(item.get("gain", 0.0)),
                        "q": float(item.get("q", 1.0))})
        else:
            if len(item) >= 5 and not item[4]:
                continue
            t = item[0]
            t = TYPE_BY_NAME[t] if isinstance(t, str) else int(t)
            out.append({"type": t, "freq": float(item[1]),
                        "gain": float(item[2]), "q": float(item[3])})
    return out


def quantize(bands: list[dict]) -> list[dict]:
    q = []
    for b in bands:
        freq = round(b["freq"] * 100.0) / 100.0
        gain = round(b["gain"] * 100.0) / 100.0
        qv = round(max(b["q"], 0.01) * 100.0) / 100.0
        q.append({"type": b["type"], "freq": freq, "gain": gain, "q": qv})
    return q


def build_ui_data(bands: list[dict]) -> bytes:
    # PeqUiDataStru.getRaw(): keepRescale + 4 rescale bytes + 18 bytes/band
    out = bytearray([0, 0, 0, 0, 0])
    for b in bands:
        typ = b["type"]
        freq = b["freq"]
        gain = b["gain"]
        q = b["q"]
        bw = freq / q if q else freq
        out += bytes([1, typ])
        out += struct.pack("<iiii", int(freq * 100), int(gain * 100),
                           int(bw * 100), int(q * 100))
    return bytes(out)


def generate_payload(bands: list[dict], out: Path, master: float) -> None:
    gen = ROOT / "tools" / "peq_gen.py"
    bands_json = json.dumps([[TYPE_BY_NUM[b["type"]], b["freq"], b["gain"], b["q"]]
                             for b in bands])
    cmd = [sys.executable, str(gen), "--bands", bands_json,
           "--master", str(master), "--out", str(out)]
    print("generating coefficients:", " ".join(cmd), file=sys.stderr)
    subprocess.run(cmd, check=True)


def request(t: BridgeTransport, race_id: int, payload: bytes,
            timeout: float = 10.0) -> rp.Frame:
    t.send_frame(rp.frame(race_id, payload, fota=False))
    deadline = time.monotonic() + timeout
    while True:
        f = t.read_frame(max(0.1, deadline - time.monotonic()))
        if f.race_id == race_id:
            return f


def nv_read(t: BridgeTransport, key: int, max_len: int = 1000) -> bytes:
    f = request(t, RACE_NV_READ, rp.u16(key) + rp.u16(max_len), 6.0)
    n = f.raw[6] | (f.raw[7] << 8)
    return bytes(f.raw[8:8 + n])


def nv_write(t: BridgeTransport, key: int, value: bytes) -> None:
    f = request(t, RACE_NV_WRITE, rp.u16(key) + value, 6.0)
    if f.status not in (0, None):
        raise RaceError(f"NVDM write key {key:#06x} failed: status={f.status}")


def backup_slot(t: BridgeTransport, slot: int) -> Path:
    coef_key, ui_key = SLOT_KEYS[slot]
    data = {
        "slot": slot,
        "coef_key": f"0x{coef_key:04X}",
        "ui_key": f"0x{ui_key:04X}",
        "peq_index": get_peq_index(t),
        "coef": base64.b64encode(nv_read(t, coef_key)).decode(),
        "ui": base64.b64encode(nv_read(t, ui_key)).decode(),
    }
    out = ROOT / "work" / f"nv_backup_slot{slot}_{time.strftime('%Y%m%d_%H%M%S')}.json"
    out.parent.mkdir(parents=True, exist_ok=True)
    out.write_text(json.dumps(data, indent=2))
    return out


def save_slot(t: BridgeTransport, slot: int, payload: bytes,
              bands: list[dict]) -> None:
    coef_key, ui_key = SLOT_KEYS[slot]
    coef_value = payload[1:]  # remove realtime phase byte
    ui_value = build_ui_data(bands)
    backup = backup_slot(t, slot)
    print(f"backup: {backup}")
    print(f"writing slot {slot}: coef {len(coef_value)} bytes, ui {len(ui_value)} bytes")
    try:
        nv_write(t, coef_key, coef_value)
        nv_write(t, ui_key, ui_value)
        got_coef = nv_read(t, coef_key)
        got_ui = nv_read(t, ui_key)
        if got_coef != coef_value or got_ui != ui_value:
            raise RaceError("readback mismatch after NVDM write")
        print("NVDM verify: OK")
    except Exception:
        print("restore original slot after failure", file=sys.stderr)
        try:
            old = json.loads(backup.read_text())
            nv_write(t, coef_key, base64.b64decode(old["coef"]))
            nv_write(t, ui_key, base64.b64decode(old["ui"]))
        finally:
            raise


def get_peq_index(t: BridgeTransport) -> int:
    f = request(t, RACE_PEQ_GET_GROUP, b"\x00\x00", 6.0)
    return f.raw[9] if len(f.raw) > 9 else -1


def set_peq_index(t: BridgeTransport, index: int) -> None:
    f = request(t, RACE_PEQ_SET_GROUP, bytes([0, 0, index & 0xFF]), 6.0)
    if f.status not in (0, None):
        raise RaceError(f"PEQ group select failed: status={f.status}")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--mac", default=DEFAULT_MAC,
                    help="headset BR/EDR address (or set TECHNICS_MAC)")
    ap.add_argument("--uuid", default=DEFAULT_UUID)
    ap.add_argument("--bands", help="JSON band list")
    ap.add_argument("--payload", help="pre-generated RACE 3587 payload")
    ap.add_argument("--bypass", action="store_true",
                    help="send a flat 9-band 0 dB EQ (this firmware rejects 0-rate payloads)")
    ap.add_argument("--save-slot", type=int, choices=(1, 2, 3),
                    help="persist to custom EQ slot 1/2/3")
    ap.add_argument("--activate", action="store_true",
                    help="with --save-slot, switch the headset to that custom EQ")
    ap.add_argument("--master", type=float, default=-7.5)
    ap.add_argument("--dry-run", action="store_true")
    ap.add_argument("--timeout", type=float, default=10.0)
    args = ap.parse_args()
    if not args.mac and not args.dry_run:
        raise SystemExit("--mac or TECHNICS_MAC is required")
    if args.save_slot and not args.bands:
        raise SystemExit("--save-slot requires --bands")
    if args.activate and not args.save_slot:
        raise SystemExit("--activate requires --save-slot")

    bands = parse_bands(args.bands) if args.bands else []
    if args.bypass:
        bands = [dict(b) for b in FLAT_BANDS]
        if args.master == -7.5:
            args.master = 0.0

    tmp = None
    if args.payload:
        payload = Path(args.payload).read_bytes()
    elif bands:
        bands = quantize(bands)
        tmp = Path(tempfile.gettempdir()) / "technics_peq_payload.bin"
        generate_payload(bands, tmp, args.master)
        payload = tmp.read_bytes()
    else:
        raise SystemExit("choose --bands, --payload, or --bypass")

    print(f"PEQ payload: {len(payload)} bytes", file=sys.stderr)
    if args.dry_run:
        print(rp.frame(RACE_PEQ_REALTIME, payload, fota=False).hex())
        if args.save_slot:
            print(f"coef={payload[1:].hex()}")
            print(f"ui={build_ui_data(bands).hex()}")
        return

    t = BridgeTransport(args.mac, args.uuid, verbose=True)
    try:
        t.open()
        t.drain(0.2)
        f = request(t, RACE_PEQ_REALTIME, payload, args.timeout)
        print(f"realtime response type=0x{f.frame_type:02X} status={f.status}")
        if f.status not in (0, None):
            raise RaceError(f"device rejected PEQ update: status={f.status}")
        if args.save_slot:
            save_slot(t, args.save_slot, payload, bands)
            if args.activate:
                old = get_peq_index(t)
                new = {1: 3, 2: 10, 3: 11}[args.save_slot]
                set_peq_index(t, new)
                print(f"PEQ group: {old} -> {new} (custom {args.save_slot})")
    finally:
        t.close()


if __name__ == "__main__":
    main()
