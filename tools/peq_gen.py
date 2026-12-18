#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-or-later
# Copyright (C) 2026 feiudfyg

"""Generate an Airoha PEQ realtime payload with libnative-peq.so.

Requires Python 3.12 (Unicorn 2.1.4 currently crashes on Python 3.14 here),
plus `unicorn` and `pyelftools`.

Example:
  py -3.12 tools/peq_gen.py --bands '[["peaking",1000,6,3.0]]' --out work/payload.bin
"""
from __future__ import annotations

import argparse
import json
import os
import struct
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(Path(__file__).resolve().parent))

from unicorn import UC_HOOK_CODE
from unicorn.arm64_const import (
    UC_ARM64_REG_X0, UC_ARM64_REG_X1, UC_ARM64_REG_X2, UC_ARM64_REG_X3,
    UC_ARM64_REG_X4, UC_ARM64_REG_X9, UC_ARM64_REG_LR,
)
from peq_emu import Emu, BASE, SENTINEL, D_REGS, X_REGS, f64_bits

RATE_IDS = {44100: 1, 48000: 2, 88200: 5, 96000: 6}
TYPE_NAMES = {
    "xpf_lpf": 0, "xpf_hpf": 1, "peaking": 2, "low_shelf": 3, "high_shelf": 4,
    0: 0, 1: 1, 2: 2, 3: 3, 4: 4,
}


def parse_bands(raw: str) -> list[dict]:
    obj = json.loads(raw)
    out = []
    for item in obj:
        if isinstance(item, dict):
            t = TYPE_NAMES[item.get("type", "peaking")]
            freq = float(item["freq"])
            gain = float(item.get("gain", 0.0))
            q = float(item.get("q", 1.0))
            if item.get("enabled", True):
                out.append({"type": t, "freq": freq, "gain": gain, "q": q})
        else:
            t = TYPE_NAMES[item[0]]
            if len(item) >= 5 and not item[4]:
                continue
            freq = float(item[1])
            gain = float(item[2])
            q = float(item[3])
            out.append({"type": t, "freq": freq, "gain": gain, "q": q})
    return out


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--bands", required=True,
                    help='JSON list, e.g. [["peaking",1000,6,3.0],["low_shelf",110,-4,1.0]]')
    ap.add_argument("--master", type=float, default=-7.5)
    ap.add_argument("--out", default=str(ROOT / "work" / "peq_payload.bin"))
    ap.add_argument("--lib", default=str(ROOT / "work" / "lib" / "arm64-v8a" / "libnative-peq.so"))
    ap.add_argument("--log", default="")
    args = ap.parse_args()

    bands = parse_bands(args.bands)
    if not bands:
        raise SystemExit("no enabled bands")
    log = open(args.log, "w", buffering=1) if args.log else sys.stderr

    emu = Emu(args.lib)
    uc = emu.uc
    # sentinel = br x9
    uc.mem_write(SENTINEL, b"\x20\x01\x1f\xd6")
    uc.reg_write(UC_ARM64_REG_LR, SENTINEL)

    results: dict[int, bytes] = {}
    state = {"step": 0, "bi": 0, "rate_i": 0, "count": 0}
    rates = list(RATE_IDS)

    def regs(xargs=(), dargs=()):
        for i, v in enumerate(xargs):
            uc.reg_write(X_REGS[i], v & 0xFFFFFFFFFFFFFFFF)
        for i, v in enumerate(dargs):
            uc.reg_write(D_REGS[i], f64_bits(v))

    def next_call(addr, xargs=(), dargs=()):
        regs(xargs, dargs)
        uc.reg_write(UC_ARM64_REG_X9, addr)
        uc.reg_write(UC_ARM64_REG_LR, SENTINEL)

    def set_band(i):
        b = bands[i]
        t, f, g, q = b["type"], b["freq"], b["gain"], b["q"]
        if t == 2:
            next_call(BASE + 0x1DE3C, (0, i), (f, g, q))
        elif t == 3:
            next_call(BASE + 0x1DE88, (0, i), (f, g, q))
        elif t == 4:
            next_call(BASE + 0x1DEB4, (0, i), (f, g, q))
        elif t in (0, 1):
            next_call(BASE + 0x1DE64, (0, i, 2 if t == 0 else 1), (f, q))
        else:
            raise SystemExit(f"bad type {t}")

    def finish():
        out = bytearray()
        out += b"\x00" + struct.pack("<H", len(results)) + b"\x00\x00"
        for rate in rates:
            data = results[rate]
            out += struct.pack("<HH", RATE_IDS[rate], len(data) // 2) + data
        Path(args.out).write_bytes(out)
        log.write(f"wrote {args.out} {len(out)} bytes\n")
        log.flush()
        os._exit(0)

    def sentinel(uc, address, size, user):
        step = state["step"]
        if step == 0:
            state["step"] = 1
            state["bi"] = 0
            set_band(0)
        elif step == 1:
            state["bi"] += 1
            if state["bi"] < len(bands):
                set_band(state["bi"])
            else:
                state["step"] = 2
                next_call(BASE + 0x1ED94, (0,))
        elif step == 2:
            state["step"] = 3
            next_call(BASE + 0x21010, (0,), (args.master,))
        elif step == 3:
            state["step"] = 4
            next_call(BASE + 0x223F8, (0,))
        elif step == 4:
            state["count"] = uc.reg_read(UC_ARM64_REG_X0) & 0xFFFF
            log.write(f"rate {rates[state['rate_i']]} count {state['count']}\n")
            state["step"] = 5
            next_call(BASE + 0x22774, (0,))
        elif step == 5:
            ptr = uc.reg_read(UC_ARM64_REG_X0)
            results[rates[state["rate_i"]]] = bytes(uc.mem_read(ptr, state["count"] * 2))
            state["rate_i"] += 1
            if state["rate_i"] >= len(rates):
                finish()
            state["step"] = 0
            next_call(BASE + 0x1C364, (0, len(bands), 1, 0, 0), (rates[state["rate_i"]],))

    uc.hook_add(UC_HOOK_CODE, sentinel, begin=SENTINEL, end=SENTINEL + 4)
    next_call(BASE + 0x1C364, (0, len(bands), 1, 0, 0), (rates[0],))
    uc.emu_start(BASE + 0x1C364, 0xFFFFFFFFFFFFFFFF, count=0)
    log.write("emulator returned unexpectedly\n")
    log.flush()
    os._exit(2)


if __name__ == "__main__":
    main()
