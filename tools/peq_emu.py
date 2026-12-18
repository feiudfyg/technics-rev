# SPDX-License-Identifier: AGPL-3.0-or-later
# Copyright (C) 2026 feiudfyg

from __future__ import annotations

import math
import struct
from pathlib import Path

from capstone import Cs, CS_ARCH_ARM64, CS_MODE_ARM
from elftools.elf.elffile import ELFFile
from unicorn import Uc, UC_ARCH_ARM64, UC_MODE_ARM, UC_HOOK_CODE, UC_HOOK_MEM_UNMAPPED
from unicorn.arm64_const import (
    UC_ARM64_REG_X0,
    UC_ARM64_REG_X1,
    UC_ARM64_REG_X2,
    UC_ARM64_REG_X3,
    UC_ARM64_REG_X4,
    UC_ARM64_REG_X5,
    UC_ARM64_REG_X6,
    UC_ARM64_REG_X7,
    UC_ARM64_REG_X8,
    UC_ARM64_REG_X9,
    UC_ARM64_REG_X10,
    UC_ARM64_REG_X11,
    UC_ARM64_REG_X12,
    UC_ARM64_REG_X13,
    UC_ARM64_REG_X14,
    UC_ARM64_REG_X15,
    UC_ARM64_REG_X16,
    UC_ARM64_REG_X17,
    UC_ARM64_REG_X18,
    UC_ARM64_REG_X19,
    UC_ARM64_REG_X20,
    UC_ARM64_REG_X21,
    UC_ARM64_REG_X22,
    UC_ARM64_REG_X23,
    UC_ARM64_REG_X24,
    UC_ARM64_REG_X25,
    UC_ARM64_REG_X26,
    UC_ARM64_REG_X27,
    UC_ARM64_REG_X28,
    UC_ARM64_REG_X29,
    UC_ARM64_REG_X30,
    UC_ARM64_REG_SP,
    UC_ARM64_REG_PC,
    UC_ARM64_REG_LR,
    UC_ARM64_REG_D0,
    UC_ARM64_REG_D1,
    UC_ARM64_REG_D2,
    UC_ARM64_REG_D3,
    UC_ARM64_REG_D4,
    UC_ARM64_REG_D5,
    UC_ARM64_REG_D6,
    UC_ARM64_REG_D7,
    UC_ARM64_REG_TPIDR_EL0,
)

BASE = 0x10000000
STACK_TOP = 0x20000000
STACK_SIZE = 0x200000
TLS_BASE = 0x21000000
TLS_SIZE = 0x1000
HEAP_BASE = 0x30000000
HEAP_SIZE = 0x1000000
STUB_BASE = 0x40000000
STUB_SIZE = 0x10000
SENTINEL = STUB_BASE + STUB_SIZE - 0x20
CANARY = 0x1122334455667788
LAZY = False

D_REGS = [UC_ARM64_REG_D0, UC_ARM64_REG_D1, UC_ARM64_REG_D2, UC_ARM64_REG_D3,
          UC_ARM64_REG_D4, UC_ARM64_REG_D5, UC_ARM64_REG_D6, UC_ARM64_REG_D7]
X_REGS = [UC_ARM64_REG_X0, UC_ARM64_REG_X1, UC_ARM64_REG_X2, UC_ARM64_REG_X3,
          UC_ARM64_REG_X4, UC_ARM64_REG_X5, UC_ARM64_REG_X6, UC_ARM64_REG_X7]


def f64_bits(x: float) -> int:
    return struct.unpack("<Q", struct.pack("<d", x))[0]


def bits_f64(x: int) -> float:
    return struct.unpack("<d", struct.pack("<Q", x & 0xFFFFFFFFFFFFFFFF))[0]


class Emu:
    def __init__(self, lib_path: str):
        self.lib_path = lib_path
        self.data = Path(lib_path).read_bytes()
        self._file = open(lib_path, "rb")
        self.elf = ELFFile(self._file)
        self.uc = Uc(UC_ARCH_ARM64, UC_MODE_ARM)
        self.stub_names: dict[int, str] = {}
        self.stub_addrs: dict[str, int] = {}
        self.stub_next = STUB_BASE
        self.heap_next = HEAP_BASE
        self.logs: list[str] = []
        self.calls: list[str] = []
        self.lazy_ranges: list[tuple[int, int]] = []
        self._map()
        self._relocate()
        self._install_hooks()
        self._init_cpu()

    def _map(self):
        uc = self.uc
        for seg in self.elf.iter_segments():
            if seg["p_type"] != "PT_LOAD":
                continue
            vaddr = seg["p_vaddr"]
            memsz = seg["p_memsz"]
            filesz = seg["p_filesz"]
            if filesz:
                start = vaddr & ~0xFFF
                end = (vaddr + filesz + 0xFFF) & ~0xFFF
                uc.mem_map(BASE + start, end - start, 7)
                chunk = self.data[seg["p_offset"] : seg["p_offset"] + filesz]
                uc.mem_write(BASE + vaddr, chunk)
            if memsz > filesz:
                if LAZY:
                    self.lazy_ranges.append((BASE + vaddr + filesz, BASE + vaddr + memsz))
                else:
                    start = (vaddr + filesz + 0xFFF) & ~0xFFF
                    end = (vaddr + memsz + 0xFFF) & ~0xFFF
                    if end > start:
                        uc.mem_map(BASE + start, end - start, 7)
        uc.mem_map(STUB_BASE, STUB_SIZE, 7)
        uc.mem_map(STACK_TOP - STACK_SIZE, STACK_SIZE, 7)
        uc.mem_map(TLS_BASE, TLS_SIZE, 7)
        uc.mem_map(HEAP_BASE, HEAP_SIZE, 7)

    def _sym_addr(self, sym) -> int:
        if sym["st_shndx"] == "SHN_UNDEF":
            name = sym.name
            if name not in self.stub_addrs:
                a = self.stub_next
                self.stub_next += 0x20
                if self.stub_next >= SENTINEL:
                    raise RuntimeError("stub overflow")
                self.uc.mem_write(a, b"\xc0\x03\x5f\xd6")  # ret
                self.stub_addrs[name] = a
                self.stub_names[a] = name
            return self.stub_addrs[name]
        return BASE + sym["st_value"]

    def _relocate(self):
        uc = self.uc
        dynsym = self.elf.get_section_by_name(".dynsym")
        for secname in (".rela.dyn", ".rela.plt"):
            sec = self.elf.get_section_by_name(secname)
            if not sec:
                continue
            for r in sec.iter_relocations():
                typ = r["r_info_type"]
                off = BASE + r["r_offset"]
                if typ == 1027:  # R_AARCH64_RELATIVE
                    val = BASE + r["r_addend"]
                elif typ in (257, 1025, 1026):  # ABS64, GLOB_DAT, JUMP_SLOT
                    sym = dynsym.get_symbol(r["r_info_sym"])
                    val = self._sym_addr(sym)
                    if typ == 257:
                        val += r["r_addend"]
                else:
                    continue
                uc.mem_write(off, struct.pack("<Q", val & 0xFFFFFFFFFFFFFFFF))

    def _init_cpu(self):
        uc = self.uc
        uc.reg_write(UC_ARM64_REG_SP, STACK_TOP - 0x100)
        uc.reg_write(UC_ARM64_REG_X29, 0)
        uc.reg_write(UC_ARM64_REG_LR, SENTINEL)
        uc.reg_write(UC_ARM64_REG_TPIDR_EL0, TLS_BASE)
        uc.mem_write(SENTINEL, b"\x20\x01\x1f\xd6")  # br x9: sequencer dispatch
        uc.mem_write(TLS_BASE + 0x28, struct.pack("<Q", CANARY))

    def _install_hooks(self):
        uc = self.uc
        uc.hook_add(UC_HOOK_CODE, self._on_code, begin=STUB_BASE, end=STUB_BASE + STUB_SIZE)
        if LAZY:
            uc.hook_add(UC_HOOK_MEM_UNMAPPED, self._on_unmapped)

    def _on_unmapped(self, uc, access, address, size, value, user_data):
        for lo, hi in self.lazy_ranges:
            if lo <= address < hi:
                page = address & ~0xFFF
                uc.mem_map(page, 0x1000, 7)
                return
        raise RuntimeError(f"unmapped guest access addr={address:#x} size={size}")

    def _x(self, i: int) -> int:
        return self.uc.reg_read(X_REGS[i])

    def _set_x(self, i: int, v: int):
        self.uc.reg_write(X_REGS[i], v & 0xFFFFFFFFFFFFFFFF)

    def _d(self, i: int) -> float:
        return bits_f64(self.uc.reg_read(D_REGS[i]))

    def _set_d(self, i: int, v: float):
        self.uc.reg_write(D_REGS[i], f64_bits(v))

    def _on_code(self, uc, address, size, user_data):
        name = self.stub_names.get(address)
        if name is None:
            return
        self.calls.append(name)
        try:
            self._handle_import(name)
        except Exception as e:
            raise RuntimeError(f"import {name} failed at pc={address:#x}: {e}") from e
        # Let the stub's `ret` instruction return to LR normally.

    def _handle_import(self, name: str):
        uc = self.uc
        if name in ("malloc", "_Znwm", "_Znam", "_ZnwmSt11align_val_t", "_ZnamSt11align_val_t"):
            align = 16
            p = (self.heap_next + align - 1) & ~(align - 1)
            self.heap_next = p + (self._x(0) if name in ("malloc",) else self._x(0))
            self._set_x(0, p)
            return
        if name in ("free", "_ZdlPv", "_ZdaPv", "_ZdlPvSt11align_val_t", "_ZdaPvSt11align_val_t"):
            self._set_x(0, 0)
            return
        if name in ("memset",):
            dst, val, n = self._x(0), self._x(1), self._x(2)
            uc.mem_write(dst, bytes([val & 0xFF]) * n)
            self._set_x(0, dst)
            return
        if name in ("memcpy", "memmove", "__memcpy_chk"):
            dst, src, n = self._x(0), self._x(1), self._x(2)
            b = uc.mem_read(src, n)
            uc.mem_write(dst, bytes(b))
            self._set_x(0, dst)
            return
        if name in ("memcmp",):
            a, b, n = self._x(0), self._x(1), self._x(2)
            da, db = bytes(uc.mem_read(a, n)), bytes(uc.mem_read(b, n))
            self._set_x(0, 0 if da == db else (-1 if da < db else 1))
            return
        if name == "strlen":
            p = self._x(0)
            n = 0
            while uc.mem_read(p + n, 1)[0]:
                n += 1
            self._set_x(0, n)
            return
        if name in ("strcmp", "strncmp"):
            a, b = self._x(0), self._x(1)
            n = self._x(2) if name == "strncmp" else 1 << 30
            da, db = bytes(uc.mem_read(a, n)), bytes(uc.mem_read(b, n))
            self._set_x(0, 0 if da == db else (-1 if da < db else 1))
            return
        if name == "exp":
            try:
                v = math.exp(self._d(0))
            except OverflowError:
                v = float("inf")
            self._set_d(0, v)
            return
        if name == "log":
            x = self._d(0)
            self._set_d(0, float("-inf") if x == 0 else (float("nan") if x < 0 else math.log(x)))
            return
        if name == "log10":
            x = self._d(0)
            self._set_d(0, float("-inf") if x == 0 else (float("nan") if x < 0 else math.log10(x)))
            return
        if name == "hypot":
            self._set_d(0, math.hypot(self._d(0), self._d(1)))
            return
        if name == "atan2":
            self._set_d(0, math.atan2(self._d(0), self._d(1)))
            return
        if name == "pow":
            try:
                v = math.pow(self._d(0), self._d(1))
            except (ValueError, OverflowError):
                v = float("nan")
            self._set_d(0, v)
            return
        if name == "acosh":
            x = self._d(0)
            self._set_d(0, math.acosh(x) if x >= 1 else float("nan"))
            return
        if name == "cosh":
            try:
                v = math.cosh(self._d(0))
            except OverflowError:
                v = float("inf")
            self._set_d(0, v)
            return
        if name == "sincos":
            x = self._d(0)
            sp, cp = self._x(0), self._x(1)
            uc.mem_write(sp, struct.pack("<d", math.sin(x)))
            uc.mem_write(cp, struct.pack("<d", math.cos(x)))
            return
        if name == "__stack_chk_fail":
            raise RuntimeError("stack canary failure")
        if name in ("fopen", "fclose", "fwrite", "fread", "fprintf", "puts", "fflush"):
            self._set_x(0, 0)
            return
        if name == "__vsprintf_chk":
            self._set_x(0, 0)
            return
        if name == "qsort":
            self.logs.append("qsort called")
            self._set_x(0, 0)
            return
        if name in ("pthread_mutex_lock", "pthread_mutex_unlock", "pthread_once", "pthread_key_create",
                    "pthread_key_delete", "pthread_setspecific", "pthread_getspecific",
                    "pthread_rwlock_rdlock", "pthread_rwlock_wrlock", "pthread_rwlock_unlock"):
            self._set_x(0, 0)
            return
        if name in ("__cxa_get_globals", "__cxa_get_globals_fast", "__emutls_get_address", "__errno"):
            self._set_x(0, TLS_BASE + 0x100)
            return
        if name in ("abort", "android_set_abort_message", "syslog", "openlog", "closelog", "vfprintf",
                    "fputc", "vasprintf", "snprintf", "strncmp", "memchr", "realloc"):
            self._set_x(0, 0)
            return
        # Unknown import: return 0
        self.logs.append(f"unhandled import {name}")
        self._set_x(0, 0)

    def read(self, addr: int, n: int) -> bytes:
        return bytes(self.uc.mem_read(addr, n))

    def write(self, addr: int, data: bytes):
        self.uc.mem_write(addr, data)
