#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-or-later
# Copyright (C) 2026 feiudfyg

"""Inspect and validate Airoha/Technics FOTA package containers.

The container is the same format used by Airoha's FOTA Package Tool:
  0x000..0x01f  SHA-256 of the package from 0x100 to EOF
  0x020..0x0ff  0xFF padding
  0x100..       TLV header (0x11 BASIC_INFO, 0x12 MOVER_INFO, ...)
  offset..EOF   firmware blob (LZMA, or AES-128-CBC + LZMA)

Only parsing and read-only validation are implemented.  Decryption needs the
vendor AES key/IV; it is intentionally not hardcoded here.
"""
from __future__ import annotations

import argparse
import hashlib
import lzma
import struct
import sys
import zlib
from dataclasses import dataclass, field
from pathlib import Path

COMPRESSION = {0: "NONE", 1: "LZMA", 2: "LZMA_AES"}
INTEGRITY = {0: "CRC32", 1: "SHA256", 2: "SHA256_RSA"}
PROTECTED_TARGET_RANGES = (
    (0x00000000, 0x00013000),
    (0x08000000, 0x08013000),
)
TLV_NAMES = {
    0x11: "BASIC_INFO",
    0x12: "MOVER_INFO",
    0x13: "VERSION_INFO",
    0x14: "INTEGRITY_VERIFY_INFO",
    0x20: "DEVICE_NAME_INFO",
    0x21: "DEVICE_TYPE_INFO",
    0xF0: "IS_NVDM_INCOMPATIBLE_FLAG",
}


@dataclass
class Section:
    source_offset: int
    decompressed_size: int
    dest_offset: int
    sha256: bytes | None = None


@dataclass
class Package:
    path: Path
    data: bytes
    file_sha256: bytes
    tlv_end: int = 0
    compression: int = 0
    integrity: int = 0
    firmware_offset: int = 0
    firmware_size: int = 0
    version: str = ""
    device_name: str = ""
    device_type: str = ""
    sections: list[Section] = field(default_factory=list)
    section_hashes: list[bytes] = field(default_factory=list)
    nvdm_incompatible: bool = False

    @property
    def firmware(self) -> bytes:
        return self.data[self.firmware_offset:self.firmware_offset + self.firmware_size]

    @property
    def sections_ok(self) -> bool:
        return all(
            a.source_offset + a.decompressed_size == b.source_offset
            for a, b in zip(self.sections, self.sections[1:])
        )

    def check(self, *, crc32: int | None = None, quiet: bool = False) -> list[str]:
        errors: list[str] = []
        if hashlib.sha256(self.data[0x100:]).digest() != self.file_sha256:
            errors.append("header SHA-256 does not match file[0x100:]")
        if any(b != 0xFF for b in self.data[0x20:0x100]):
            errors.append("padding 0x20..0xFF is not 0xFF")
        if self.integrity != 1:
            errors.append(f"unsupported integrity type {self.integrity} ({INTEGRITY.get(self.integrity, '?')})")
        if self.firmware_offset + self.firmware_size != len(self.data):
            errors.append("firmware_offset + firmware_size != file size")
        if not self.sections_ok:
            errors.append("MOVER_INFO section offsets are not contiguous")
        errors.extend(protected_target_errors(self))
        if self.section_hashes and len(self.section_hashes) != len(self.sections):
            errors.append("INTEGRITY_VERIFY_INFO count != MOVER_INFO count")
        if crc32 is not None and (zlib.crc32(self.data) & 0xFFFFFFFF) != crc32:
            errors.append(f"CRC32 mismatch: expected {crc32:08x}")
        if not quiet:
            print(f"file:        {self.path}")
            print(f"size:        {len(self.data):,} (0x{len(self.data):x})")
            print(f"header SHA:  {self.file_sha256.hex()}")
            print(f"compression: {self.compression} ({COMPRESSION.get(self.compression, '?')})")
            print(f"integrity:   {self.integrity} ({INTEGRITY.get(self.integrity, '?')})")
            print(f"firmware:    offset=0x{self.firmware_offset:x} size={self.firmware_size:,} (0x{self.firmware_size:x})")
            print(f"version:     {self.version!r}")
            print(f"device:      {self.device_name!r} / {self.device_type!r}")
            print(f"sections:    {len(self.sections)}")
            for i, s in enumerate(self.sections):
                h = self.section_hashes[i].hex() if i < len(self.section_hashes) else "-"
                print(f"  [{i}] src=0x{s.source_offset:08x} size=0x{s.decompressed_size:08x} "
                      f"dest=0x{s.dest_offset:08x} sha256={h}")
        if errors:
            print("ERRORS:")
            for e in errors:
                print(f"  - {e}")
        elif not quiet:
            print("container checks: OK")
        return errors


def protected_range_errors(address: int, length: int, label: str) -> list[str]:
    errors: list[str] = []
    end = address + length
    for start, limit in PROTECTED_TARGET_RANGES:
        if address < limit and end > start:
            errors.append(
                f"{label} targets protected boot area "
                f"0x{address:08x}..0x{end:08x} (blocked range "
                f"0x{start:08x}..0x{limit:08x})")
    return errors


def protected_target_errors(p: Package) -> list[str]:
    errors: list[str] = []
    for i, s in enumerate(p.sections):
        errors.extend(protected_range_errors(
            s.dest_offset, s.decompressed_size, f"MOVER_INFO section {i}"))
    return errors


def parse(path: Path) -> Package:
    d = path.read_bytes()
    if len(d) < 0x100:
        raise ValueError("file is shorter than the 0x100-byte container header")
    p = Package(path=path, data=d, file_sha256=d[:32])
    off = 0x100
    while off + 4 <= len(d):
        t, n = struct.unpack_from("<HH", d, off)
        if t == 0xFFFF:
            p.tlv_end = off
            break
        if n > len(d) - off - 4:
            raise ValueError(f"TLV 0x{t:04x} at 0x{off:x} overruns file")
        body = d[off + 4:off + 4 + n]
        if t == 0x11 and n >= 10:
            p.compression, p.integrity = body[0], body[1]
            p.firmware_offset, p.firmware_size = struct.unpack_from("<II", body, 2)
        elif t == 0x13:
            p.version = body.split(b"\x00", 1)[0].decode("latin1")
        elif t == 0x12 and n >= 4:
            count = struct.unpack_from("<I", body, 0)[0]
            if n != 4 + count * 12:
                raise ValueError("bad MOVER_INFO length")
            for i in range(count):
                src, size, dst = struct.unpack_from("<III", body, 4 + i * 12)
                p.sections.append(Section(src, size, dst))
        elif t == 0x14 and n >= 4:
            count = struct.unpack_from("<I", body, 0)[0]
            if n != 4 + count * 32:
                raise ValueError("bad INTEGRITY_VERIFY_INFO length")
            p.section_hashes = [body[4 + i * 32:4 + (i + 1) * 32] for i in range(count)]
        elif t == 0x20:
            p.device_name = body.split(b"\x00", 1)[0].decode("latin1")
        elif t == 0x21:
            p.device_type = body.split(b"\x00", 1)[0].decode("latin1")
        elif t == 0xF0:
            p.nvdm_incompatible = bool(body[0]) if body else True
        off += 4 + n
    else:
        p.tlv_end = off
    return p


def decrypt_package(p: Package, key: bytes, iv: bytes, out: Path, decompress: bool = True) -> bytes:
    from cryptography.hazmat.primitives.ciphers import Cipher, algorithms, modes
    ct = p.firmware
    dec = Cipher(algorithms.AES(key), modes.CBC(iv)).decryptor()
    raw = dec.update(ct) + dec.finalize()
    if decompress:
        if len(raw) < 13:
            raise ValueError("decrypted blob is too short for an LZMA header")
        fixed = raw[:5] + struct.pack("<Q", 0xFFFFFFFFFFFFFFFF) + raw[13:]
        raw = lzma.decompress(fixed, format=lzma.FORMAT_ALONE)
    out.write_bytes(raw)
    return raw


def extract_sections(p: Package, raw: bytes, outdir: Path) -> None:
    outdir.mkdir(parents=True, exist_ok=True)
    for i, s in enumerate(p.sections):
        # MOVER_INFO source_offset is relative to the package image, whose
        # beginning is BASIC_INFO.firmware_offset.  The LZMA stream only
        # contains the bytes after that header.
        off = s.source_offset - p.firmware_offset
        chunk = raw[off:off + s.decompressed_size]
        if len(chunk) != s.decompressed_size:
            raise ValueError(f"section {i} is truncated in raw image")
        expected = p.section_hashes[i] if i < len(p.section_hashes) else None
        actual = hashlib.sha256(chunk).digest()
        ok = expected is None or actual == expected
        name = f"section_{i:02d}_src{s.source_offset:08x}_dst{s.dest_offset:08x}.bin"
        (outdir / name).write_bytes(chunk)
        print(f"section {i}: {name} sha256={actual.hex()} {'OK' if ok else 'MISMATCH'}")
        if not ok:
            raise ValueError(f"section {i} SHA-256 mismatch")


def main() -> None:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("file", type=Path)
    ap.add_argument("--crc32", type=lambda s: int(s, 16), help="expected XML CRC32")
    ap.add_argument("--decrypt", action="store_true", help="decrypt/decompress with --key/--iv")
    ap.add_argument("--key", type=lambda s: bytes.fromhex(s))
    ap.add_argument("--iv", type=lambda s: bytes.fromhex(s))
    ap.add_argument("--out", type=Path, help="decrypted/decompressed output")
    ap.add_argument("--extract", type=Path, help="extract sections from a raw decompressed image")
    args = ap.parse_args()

    p = parse(args.file)
    errors = p.check(crc32=args.crc32)
    if errors:
        raise SystemExit(1)
    if args.decrypt:
        if not args.key or not args.iv or not args.out:
            raise SystemExit("--decrypt requires --key, --iv and --out")
        raw = decrypt_package(p, args.key, args.iv, args.out)
        print(f"wrote {len(raw):,} bytes to {args.out}")
        if args.extract:
            extract_sections(p, raw, args.extract)
    elif args.extract:
        raise SystemExit("--extract requires --decrypt and --out")


if __name__ == "__main__":
    main()
