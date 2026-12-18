#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-or-later
# Copyright (C) 2026 feiudfyg

"""Verify the local EAH-AZ100 recovery kit without touching the headset."""
from __future__ import annotations

import argparse
import hashlib
import sys
import zlib
from pathlib import Path

STOCK = {
    "EAH-AZ100_SW1.030_market_release.bin": (
        2194640,
        "794901209e56f9ec55504ba6da0518f26a7b663608d32d36f0b79d2bd0baaa39",
        "245b7819",
    ),
    "EAH-AZ100_SW1.040_market_release.bin": (
        2195232,
        "e89e4880849d2d93d028642c7d364567ae64f4603e2b31c831be5cd81157f583",
        "2be1eadc",
    ),
}

KIT = {
    "flash_1.030_full.bin": (
        8388608,
        "6c31b1a993075bbc6c5324076ff4a3c9a4a492fcc33eb81a3d2efd461b3d74bb",
    ),
    "bootloader_1.030.bin": (
        65536,
        "176f3948df69f2a41f1a0a2be653b43b6a96fb0c42571cc643f1cfa8705e0d6c",
    ),
    "partition_table_1.030.bin": (
        4096,
        "87a34f387abe8ee30b0f0cf4d61880e35adadaaa523775789cc54929c8416299",
    ),
    "nvdm_current_20261129.bin": (
        65536,
        "f71436e97f096db802dd3451c09c78e49ed7688d1fed1f064b36d9e811f99a59",
    ),
    "nvdm_backup_20261129.bin": (
        196608,
        "8f3b47538f936cd27f0f4d7db330e1f4cdbd352b40e5ff3fb0ea1f2ba30a9e75",
    ),
}


def sha256(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--firmware-dir", default="firmware")
    ap.add_argument("--recovery-dir", default="work/recovery")
    args = ap.parse_args()
    firmware_dir = Path(args.firmware_dir)
    recovery_dir = Path(args.recovery_dir)
    errors: list[str] = []

    for name, (size, digest, crc) in STOCK.items():
        path = firmware_dir / name
        print(f"stock {name}: ", end="")
        if not path.is_file():
            print("MISSING")
            errors.append(str(path))
            continue
        data = path.read_bytes()
        got_crc = format(zlib.crc32(data) & 0xFFFFFFFF, "08x")
        checks = [
            ("size", len(data) == size),
            ("sha256", sha256(data) == digest),
            ("crc32", got_crc == crc),
            ("header-sha256", hashlib.sha256(data[0x100:]).digest() == data[:32]),
        ]
        bad = [n for n, ok in checks if not ok]
        if bad:
            print("FAIL " + ", ".join(bad))
            errors.append(str(path))
        else:
            print(f"OK {len(data)} bytes crc32={got_crc}")

    for name, (size, digest) in KIT.items():
        path = recovery_dir / name
        print(f"kit   {name}: ", end="")
        if not path.is_file():
            print("MISSING")
            errors.append(str(path))
            continue
        data = path.read_bytes()
        if len(data) != size:
            print(f"FAIL size {len(data)} != {size}")
            errors.append(str(path))
        elif sha256(data) != digest:
            print("FAIL sha256")
            errors.append(str(path))
        else:
            print(f"OK {len(data)} bytes")

    for name in ("nvdm_current_20261129.bin", "nvdm_backup_20261129.bin"):
        path = recovery_dir / name
        if path.is_file() and path.read_bytes()[:4] != b"NVDM":
            print(f"kit   {name}: FAIL no NVDM magic")
            errors.append(str(path))

    flash_path = recovery_dir / "flash_1.030_full.bin"
    if flash_path.is_file():
        flash = flash_path.read_bytes()
        boot = recovery_dir / "bootloader_1.030.bin"
        part = recovery_dir / "partition_table_1.030.bin"
        if boot.is_file() and flash[0x3000:0x13000] != boot.read_bytes():
            print("kit   bootloader_1.030.bin: FAIL outside full-flash slice")
            errors.append(str(boot))
        if part.is_file() and flash[0:0x1000] != part.read_bytes():
            print("kit   partition_table_1.030.bin: FAIL outside full-flash slice")
            errors.append(str(part))

    if errors:
        print(f"\nrecovery kit FAILED ({len(errors)} problem(s))")
        return 1
    print("\nrecovery kit OK")
    return 0


if __name__ == "__main__":
    sys.exit(main())
