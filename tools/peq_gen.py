#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-or-later
# Copyright (C) 2026 feiudfyg

"""Generate an Airoha PEQ realtime payload.

Example:
  python tools/peq_gen.py --bands '[["peaking",1000,6,3.0]]' --out work/payload.bin
"""
from __future__ import annotations

import argparse
import json
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(Path(__file__).resolve().parent))

from peq_math import RATE_IDS, TYPE_BY_NAME, TYPE_NAMES, generate_payload


def parse_bands(raw: str) -> list[dict]:
    obj = json.loads(raw)
    out = []
    for item in obj:
        if isinstance(item, dict):
            kind = item.get("type", "peaking")
            kind = TYPE_BY_NAME[kind.lower()] if isinstance(kind, str) else int(kind)
            if item.get("enabled", True):
                out.append(
                    {
                        "type": kind,
                        "freq": float(item["freq"]),
                        "gain": float(item.get("gain", 0.0)),
                        "q": float(item.get("q", 1.0)),
                    }
                )
        else:
            kind = item[0]
            kind = TYPE_BY_NAME[kind.lower()] if isinstance(kind, str) else int(kind)
            if len(item) >= 5 and not item[4]:
                continue
            out.append(
                {
                    "type": kind,
                    "freq": float(item[1]),
                    "gain": float(item[2]),
                    "q": float(item[3]),
                }
            )
    for band in out:
        if band["type"] not in TYPE_NAMES:
            raise SystemExit(f"bad band type {band['type']}")
        if band["q"] <= 0:
            raise SystemExit("Q must be positive")
    return out


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument(
        "--bands",
        required=True,
        help='JSON list, e.g. [["peaking",1000,6,3.0],["low_shelf",110,-4,1.0]]',
    )
    ap.add_argument("--master", type=float, default=-7.5)
    ap.add_argument("--out", default=str(ROOT / "work" / "peq_payload.bin"))
    ap.add_argument("--log", default="")
    args = ap.parse_args()

    bands = parse_bands(args.bands)
    if not bands:
        raise SystemExit("no enabled bands")

    payload = generate_payload(bands, args.master)
    out_path = Path(args.out)
    out_path.parent.mkdir(parents=True, exist_ok=True)
    out_path.write_bytes(payload)

    log = open(args.log, "w", encoding="utf-8", buffering=1) if args.log else sys.stderr
    try:
        for fs, rate_id in RATE_IDS:
            log.write(f"rate {fs} id {rate_id} count {10 * len(bands) + 3}\n")
        log.write(f"wrote {out_path} {len(payload)} bytes\n")
    finally:
        if args.log:
            log.close()


if __name__ == "__main__":
    main()
