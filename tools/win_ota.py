#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-or-later
# Copyright (C) 2026 feiudfyg

"""Windows OTA PoC for Panasonic/Technics Airoha-based headphones.

This is a clean-room reimplementation of the update flow found in the
Technics Audio Connect APK. It talks RACE over Bluetooth Classic SPP using a
small WinRT RFCOMM bridge (RfcommBridge).

Read-only queries and a full TWS reflash of EAH-AZ100 1.040 have been verified
on hardware, including the partner role-switch recovery path. Flashing firmware
can still brick a headset if interrupted. Use at your own risk.

Examples:
  python tools/win_ota.py list   --mac AA:BB:CC:DD:EE:FF
  python tools/win_ota.py query  --mac AA:BB:CC:DD:EE:FF
  python tools/win_ota.py plan   --file firmware/EAH-AZ100_SW1.040_market_release.bin \
                                 --storage 0 --agent 0x08000000 --partner 0x08000000
  python tools/win_ota.py update --mac AA:BB:CC:DD:EE:FF \
                                 --file firmware/EAH-AZ100_SW1.040_market_release.bin
"""
from __future__ import annotations

import argparse
import hashlib
import os
import re
import subprocess
import sys
import threading
import time
import zlib
from dataclasses import dataclass
from pathlib import Path

import fw_package
import race_proto as rp

HERE = os.path.dirname(os.path.abspath(__file__))
BRIDGE_DLL = os.path.join(
    HERE, "RfcommBridge", "bin", "Release",
    "net11.0-windows10.0.19041.0", "RfcommBridge.dll")
DEFAULT_UUID = "00000000-0000-0000-0099-AABBCCDDEEFF"
MAX_CHUNK = 512

# Firmware state values (libfota1568 StageEnum)
APP_ERASE_START = 512
APP_ERASE_COMPLETE = 513
APP_WRITE_START = 528
APP_INTEGRITY_CHECK_SUCCESS = 529
APP_TWS_ERASE_START = 768
APP_TWS_ERASE_COMPLETE = 769
APP_TWS_WRITE_START = 784
APP_TWS_INTEGRITY_CHECK_SUCCESS = 785

# Storage type used by the app for the FOTA staging partition.
STORAGE_FOTA = 0
STORAGE_FS = 1


class RaceError(RuntimeError):
    pass


class BridgeClosed(RuntimeError):
    pass


class BridgeTransport:
    """Spawns the C# RFCOMM bridge and exposes a frame-oriented transport."""

    def __init__(self, mac: str, uuid: str = DEFAULT_UUID, verbose: bool = True):
        self.mac = mac
        self.uuid = uuid
        self.verbose = verbose
        self.proc: subprocess.Popen | None = None
        self.buf = bytearray()
        self.cv = threading.Condition()
        self.closed = False
        self._generation = 0
        self._reader: threading.Thread | None = None
        self._stderr: threading.Thread | None = None

    def _log(self, msg: str):
        if self.verbose:
            print(msg, file=sys.stderr, flush=True)

    def open(self, timeout: float = 20.0):
        if not os.path.exists(BRIDGE_DLL):
            raise FileNotFoundError(
                f"{BRIDGE_DLL} not found; run: dotnet build -c Release in RfcommBridge")
        self.closed = False
        self.buf.clear()
        self.proc = subprocess.Popen(
            ["dotnet", BRIDGE_DLL, "bridge", self.mac, self.uuid],
            stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
            bufsize=0)
        self._generation += 1
        generation = self._generation
        self._reader = threading.Thread(
            target=self._read_loop, args=(self.proc, generation), daemon=True)
        self._reader.start()
        self._stderr = threading.Thread(target=self._stderr_loop, daemon=True)
        self._stderr.start()
        # Wait until the bridge reports "connected" on stderr or produces data.
        # The C# bridge writes diagnostics to stderr asynchronously; we simply
        # give it a moment and let the first request time out if it failed.
        time.sleep(0.5)
        if self.proc.poll() is not None:
            raise BridgeClosed("RFCOMM bridge exited during connect")

    def _stderr_loop(self):
        assert self.proc and self.proc.stderr
        for line in iter(self.proc.stderr.readline, b""):
            text = line.decode("utf-8", "replace").rstrip()
            if text:
                self._log(f"[bridge] {text}")

    def _read_loop(self, proc: subprocess.Popen, generation: int):
        assert proc.stdout
        fd = proc.stdout.fileno()
        while True:
            try:
                chunk = os.read(fd, 4096)
            except OSError:
                break
            if not chunk:
                break
            with self.cv:
                self.buf.extend(chunk)
                self.cv.notify_all()
        with self.cv:
            if generation == self._generation:
                self.closed = True
            self.cv.notify_all()

    def write(self, data: bytes):
        assert self.proc and self.proc.stdin
        try:
            self.proc.stdin.write(data)
            self.proc.stdin.flush()
        except (BrokenPipeError, OSError) as e:
            raise BridgeClosed(str(e)) from e

    def send_frame(self, data: bytes):
        # The Android app chunks RACE frames at the link MTU (512 default).
        for i in range(0, len(data), MAX_CHUNK):
            self.write(data[i:i + MAX_CHUNK])

    def read_frame(self, timeout: float = 10.0) -> rp.Frame:
        deadline = time.monotonic() + timeout
        while True:
            with self.cv:
                while True:
                    frame = rp.take_frame(self.buf)
                    if frame is not None:
                        return frame
                    remaining = deadline - time.monotonic()
                    if remaining <= 0:
                        raise TimeoutError("RACE response timeout")
                    if self.closed:
                        raise BridgeClosed("RFCOMM bridge closed")
                    self.cv.wait(min(remaining, 0.2))

    def drain(self, seconds: float = 0.2):
        """Discard spontaneous frames (for example unsolicited battery events)."""
        end = time.monotonic() + seconds
        while True:
            try:
                f = self.read_frame(max(0.02, end - time.monotonic()))
            except TimeoutError:
                return
            self._log(f"  [drain] type=0x{f.frame_type:02X} "
                      f"id=0x{f.race_id:04X} status={f.status}")

    def close(self):
        self._generation += 1
        self.closed = True
        with self.cv:
            self.cv.notify_all()
        if self.proc:
            try:
                self.proc.terminate()
            except Exception:
                pass
            try:
                self.proc.wait(timeout=2)
            except Exception:
                try:
                    self.proc.kill()
                except Exception:
                    pass
        self.proc = None
        self.closed = True


@dataclass
class Partition:
    storage_type: int
    agent_addr: int
    agent_len: int
    partner_addr: int
    partner_len: int


PACKAGE_OFFSET = 0x100
ERASE_SIZE = 4096
PAGE_SIZE = 256

STATE_NAMES = {
    256: "move-work-area-start",
    257: "move-work-area-complete/idle",
    258: "move-work-area-fail",
    512: "single-erase-start",
    513: "single-erase-complete",
    528: "single-write-start",
    529: "single-integrity-success",
    768: "tws-erase-start",
    769: "tws-erase-complete",
    784: "tws-write-start",
    785: "tws-integrity-success",
    65535: "no staged image/unknown",
}


def fmt_state(value: int) -> str:
    return f"{value} ({STATE_NAMES.get(value, 'unknown')})"


def verify_package(data: bytes, expected_crc: str | None = None) -> tuple[str, str]:
    """Validate the vendor package header and optional metadata CRC32."""
    if len(data) <= PACKAGE_OFFSET:
        raise RaceError("firmware file is too short")
    stored = data[:32]
    actual = hashlib.sha256(data[PACKAGE_OFFSET:]).digest()
    if stored != actual:
        raise RaceError(
            f"package SHA256 header mismatch: stored={stored.hex()} "
            f"actual={actual.hex()}")
    if any(b != 0xFF for b in data[32:PACKAGE_OFFSET]):
        raise RaceError("package padding 32..255 is not all 0xFF")
    crc = format(zlib.crc32(data) & 0xFFFFFFFF, "08x")
    if expected_crc and crc.lower() != expected_crc.lower():
        raise RaceError(f"package CRC32 mismatch: actual={crc} expected={expected_crc}")
    return actual.hex(), crc


def verify_safe_write_targets(path: str):
    p = fw_package.parse(Path(path))
    errors = fw_package.protected_target_errors(p)
    print("MOVER targets: " + ", ".join(
        f"0x{s.dest_offset:08x}+0x{s.decompressed_size:x}" for s in p.sections))
    if errors:
        raise RaceError("refusing package that writes the protected boot area: "
                        + "; ".join(errors))
    return p


def version_from_filename(path: str) -> str | None:
    m = re.search(r"(?:SW|FW)[_-]?(\d+\.\d+)", os.path.basename(path), re.I)
    return m.group(1) if m else None


def model_from_filename(path: str) -> str | None:
    m = re.match(r"([A-Za-z0-9-]+?)(?:_SW|_FW|_market|\.bin$)",
                 os.path.basename(path), re.I)
    return m.group(1) if m else None


def reopen_transport(t: BridgeTransport, attempts: int = 8,
                     delay: float = 4.0) -> None:
    last: Exception | None = None
    for attempt in range(1, attempts + 1):
        try:
            t.close()
            time.sleep(delay)
            t.open()
            time.sleep(1.0)
            return
        except Exception as e:
            last = e
            print(f"  reconnect attempt {attempt}/{attempts} failed: {e}",
                  file=sys.stderr, flush=True)
    raise RaceError(f"could not reconnect after update: {last}")


def verify_after_commit(t: BridgeTransport, expected_version: str | None,
                        attempts: int = 8) -> tuple[bool, str, str]:
    last_v0 = last_v1 = ""
    for attempt in range(1, attempts + 1):
        time.sleep(5.0)
        try:
            t.close()
            t.open()
            time.sleep(1.0)
            c = OtaClient(t)
            c.t.drain(0.3)
            v0 = c.get_version(0)
            v1 = c.get_version(1)
            last_v0, last_v1 = v0, v1
            state = c.query_state_tws()
            print(f"  verify {attempt}/{attempts}: left={v0!r} right={v1!r} "
                  f"state={fmt_state(state[0])}/{fmt_state(state[1])}",
                  flush=True)
            if expected_version and (
                    expected_version not in v0 or expected_version not in v1):
                continue
            if state == (257, 257):
                return True, v0, v1
        except (TimeoutError, RaceError, BridgeClosed, OSError) as e:
            print(f"  verify {attempt}/{attempts} failed: {e}",
                  file=sys.stderr, flush=True)
    return False, last_v0, last_v1


class OtaClient:
    def __init__(self, transport: BridgeTransport, verbose: bool = True):
        self.t = transport
        self.verbose = verbose
        self.fota_started = False

    def log(self, msg: str):
        if self.verbose:
            print(msg, flush=True)

    def _send(self, race_id: int, payload: bytes = b"", *, need_response: bool = True):
        data = rp.frame(race_id, payload, fota=self.fota_started,
                        frame_type=rp.CMD_NEED_RESP if need_response else rp.CMD_NO_RESP)
        self.t.send_frame(data)
        return data

    def request(self, race_id: int, payload: bytes = b"",
                expected=(rp.RESPONSE, rp.INDICATION),
                timeout: float = 10.0, retries: int = 3,
                accept_ack: bool = False) -> rp.Frame:
        """Send a command and wait for the real reply.

        Airoha devices normally answer a command with a bare 0x5B ACK and then
        send the payload as a 0x5D indication. Do not treat the ACK as the
        result when an indication is expected, unless the command's app-side
        stage also accepts an empty ACK.
        """
        last: Exception | None = None
        for attempt in range(1, retries + 1):
            try:
                self._send(race_id, payload)
                deadline = time.monotonic() + timeout
                while True:
                    f = self.t.read_frame(max(0.1, deadline - time.monotonic()))
                    if f.race_id != race_id:
                        self.log(f"  [skip] type=0x{f.frame_type:02X} "
                                 f"id=0x{f.race_id:04X} status={f.status}")
                        continue
                    if f.frame_type not in expected:
                        if not (f.frame_type == rp.RESPONSE and not f.data):
                            self.log(f"  [skip] type=0x{f.frame_type:02X} "
                                     f"id=0x{f.race_id:04X} status={f.status}")
                        continue
                    if (f.frame_type == rp.RESPONSE and not f.data
                            and rp.INDICATION in expected and not accept_ack):
                        continue
                    if f.status not in (0, None):
                        raise RaceError(
                            f"race 0x{race_id:04X} status 0x{f.status:02X} "
                            f"raw={f.raw.hex()}")
                    return f
            except (TimeoutError, BridgeClosed) as e:
                last = e
                if isinstance(e, BridgeClosed):
                    raise
                self.log(f"  timeout race 0x{race_id:04X} attempt {attempt}/{retries}")
        raise TimeoutError(str(last))

    # ---- queries ---------------------------------------------------------
    def check_agent(self) -> bool:
        f = self.request(rp.RACE_CHECK_AGENT, expected=(rp.RESPONSE,))
        return bool(f.data[0]) if f.data else False

    def get_battery(self, role: int = 0) -> int:
        f = self.request(rp.RACE_GET_BATTERY, bytes([role]),
                         expected=(rp.INDICATION,))
        return f.data[1] if len(f.data) >= 2 else -1

    def get_version(self, role: int = 0) -> str:
        f = self.request(rp.RACE_FOTA_GET_VERSION, bytes([role]),
                         expected=(rp.INDICATION,))
        if len(f.data) < 2:
            return ""
        n = f.data[1]
        return f.data[2:2 + n].decode("ascii", "replace").rstrip("\x00")

    def query_state_tws(self) -> tuple[int, int]:
        f = self.request(rp.RACE_FOTA_TWS_QUERY_STATE,
                         expected=(rp.INDICATION,))
        if len(f.data) < 4:
            raise RaceError("short TWS query state response")
        return rp.read_u16(f.data, 0), rp.read_u16(f.data, 2)

    def query_state_single(self) -> int:
        f = self.request(rp.RACE_FOTA_QUERY_STATE, expected=(rp.RESPONSE,))
        return rp.read_u16(f.data, 0) if len(f.data) >= 2 else -1

    def query_partition_tws(self) -> Partition:
        f = self.request(rp.RACE_FOTA_TWS_QUERY_PARTITION, b"\x00",
                         expected=(rp.INDICATION,))
        d = f.data
        if len(d) < 19:
            raise RaceError(f"short partition response: {d.hex()}")
        return Partition(
            storage_type=d[1],
            agent_addr=rp.read_u32(d, 2),
            agent_len=rp.read_u32(d, 6),
            partner_addr=rp.read_u32(d, 11),
            partner_len=rp.read_u32(d, 15),
        )

    def query_partition_single(self) -> Partition:
        f = self.request(rp.RACE_FOTA_PARTITION_INFO, b"\x00",
                         expected=(rp.RESPONSE,))
        d = f.data
        if len(d) < 10:
            raise RaceError(f"short partition response: {d.hex()}")
        return Partition(storage_type=d[1], agent_addr=rp.read_u32(d, 2),
                         agent_len=rp.read_u32(d, 6), partner_addr=0,
                         partner_len=0)

    # ---- commands --------------------------------------------------------
    def start_tws(self):
        self.fota_started = True
        # recipient 3 (Twin), mode 1 (Active)
        f = self.request(rp.RACE_FOTA_START, bytes([3, 1]),
                         expected=(rp.INDICATION,), timeout=15.0)
        self.log(f"  start: type=0x{f.frame_type:02X} data={f.data.hex()}")

    def start_single(self):
        self.fota_started = True
        # recipient 1 (agent), mode 1 (Active)
        f = self.request(rp.RACE_FOTA_START, bytes([1, 1]),
                         expected=(rp.INDICATION,), timeout=15.0)
        self.log(f"  start: type=0x{f.frame_type:02X} data={f.data.hex()}")

    def query_interval(self, role: int = 0):
        # The app treats a timeout here as non-fatal and continues.
        try:
            f = self.request(rp.RACE_FOTA_QUERY_TRANSMIT_INTERVAL,
                             bytes([1, role]), expected=(rp.INDICATION,),
                             timeout=3.0, retries=1)
            self.log(f"  interval: type=0x{f.frame_type:02X} "
                     f"data={f.data.hex()}")
        except TimeoutError:
            self.log("  transmit interval query timed out; continuing")

    def write_state(self, state: int):
        # The 7174 stage accepts the 0x5B ACK; the TWS 7187 stage expects 0x5D.
        self.request(rp.RACE_FOTA_WRITE_STATE, rp.u16(state),
                     expected=(rp.RESPONSE, rp.INDICATION), accept_ack=True)

    def tws_write_state(self, state: int):
        self.request(rp.RACE_FOTA_TWS_WRITE_STATE,
                     rp.u16(state) + rp.u16(state),
                     expected=(rp.INDICATION,))

    def start_transaction(self):
        # libfota1568's single start-transaction stage accepts the 0x5B ACK
        # directly; there is no 0x5D payload for this command.
        f = self.request(rp.RACE_FOTA_START_TRANSACTION,
                         expected=(rp.RESPONSE, rp.INDICATION),
                         accept_ack=True)
        self.log(f"  start transaction: type=0x{f.frame_type:02X} "
                 f"data={f.data.hex()}")

    def tws_start_transaction(self):
        f = self.request(rp.RACE_FOTA_TWS_START_TRANSACTION,
                         expected=(rp.INDICATION,))
        self.log(f"  TWS start transaction: type=0x{f.frame_type:02X} "
                 f"data={f.data.hex()}")

    def erase_tws(self, storage: int, agent_addr: int, agent_len: int,
                  partner_addr: int = 0, partner_len: int = 0):
        payload = (bytes([storage]) + rp.u32(agent_len) + rp.u32(agent_addr) +
                   bytes([storage]) + rp.u32(partner_len) + rp.u32(partner_addr))
        f = self.request(rp.RACE_TWS_STORAGE_PARTITION_ERASE, payload,
                         expected=(rp.INDICATION,))
        # The reply carries the addresses; log a mismatch but do not fail on a
        # shorter/vendor-specific payload.
        if len(f.data) >= 18:
            got_agent = rp.read_u32(f.data, 5)
            got_partner = rp.read_u32(f.data, 14)
            if got_agent != agent_addr or got_partner != partner_addr:
                self.log(f"  erase reply addr mismatch: agent=0x{got_agent:08X} "
                         f"partner=0x{got_partner:08X}")

    def erase_single(self, storage: int, addr: int, length: int):
        payload = bytes([storage]) + rp.u32(addr) + rp.u32(length)
        self.request(rp.RACE_STORAGE_PARTITION_ERASE, payload,
                     expected=(rp.INDICATION,))

    def program(self, storage: int, pages: list[tuple[int, bytes]]):
        payload = bytearray([storage, len(pages)])
        for addr, data in pages:
            payload.append(rp.crc8(data))
            payload += rp.u32(addr)
            payload += data
        f = self.request(rp.RACE_STORAGE_PAGE_PROGRAM, bytes(payload),
                         expected=(rp.RESPONSE, rp.INDICATION),
                         accept_ack=True)
        if len(f.data) >= 2:
            count = f.data[1]
            if count not in (0, len(pages)):
                self.log(f"  program reply page count {count}, sent {len(pages)}")

    def integrity(self, role: int, storage: int):
        self.request(rp.RACE_FOTA_INTEGRITY_CHECK, bytes([1, role, storage]),
                     expected=(rp.INDICATION,), timeout=15.0)

    def role_switch(self):
        self.request(rp.RACE_ROLE_SWITCH, expected=(rp.INDICATION,),
                     timeout=15.0, retries=1)

    def stop(self, reason: int = 0):
        self.fota_started = True
        self.request(rp.RACE_FOTA_STOP, bytes([7, 3, reason]),
                     expected=(rp.RESPONSE, rp.INDICATION),
                     timeout=5.0, retries=1)
        self.fota_started = False
        self.log(f"  sent FOTA stop (reason={reason})")

    def abort(self, reason: int = 1):
        """Best-effort FOTA stop; ignore failures when the link is already gone."""
        try:
            self.stop(reason)
        except (BridgeClosed, TimeoutError, RaceError, OSError) as e:
            self.log(f"  FOTA stop failed: {e}")
            self.fota_started = False

    def commit_tws(self, timeout: float = 20.0) -> bool:
        self._send(rp.RACE_FOTA_TWS_COMMIT)
        return self._wait_disconnect(timeout)

    def commit_single(self, timeout: float = 20.0) -> bool:
        self._send(rp.RACE_FOTA_COMMIT, b"\x00")
        return self._wait_disconnect(timeout)

    def _wait_disconnect(self, timeout: float) -> bool:
        deadline = time.monotonic() + timeout
        while time.monotonic() < deadline:
            try:
                f = self.t.read_frame(max(0.2, deadline - time.monotonic()))
                self.log(f"  commit rx type=0x{f.frame_type:02X} id=0x{f.race_id:04X} "
                         f"status={f.status}")
            except BridgeClosed:
                self.log("  device disconnected after commit (expected)")
                return True
            except TimeoutError:
                continue
        self.log("  no disconnect after commit")
        return False


def build_pages(data: bytes, start_addr: int, page_size: int = 256,
                skip_ff: bool = True):
    pages = []
    for off in range(0, len(data), page_size):
        chunk = data[off:off + page_size]
        if len(chunk) < page_size:
            chunk = chunk + b"\xFF" * (page_size - len(chunk))
        if skip_ff and all(b == 0xFF for b in chunk):
            continue
        pages.append((start_addr + off, chunk))
    return pages


def plan(args):
    data = open(args.file, "rb").read()
    verify_safe_write_targets(args.file)
    target_errors = fw_package.protected_range_errors(
        args.agent, len(data), "plan agent area")
    if args.partner:
        target_errors.extend(fw_package.protected_range_errors(
            args.partner, len(data), "plan partner area"))
    if target_errors:
        raise RaceError("refusing plan that writes the protected boot area: "
                        + "; ".join(target_errors))
    pages = build_pages(data, args.agent)
    print(f"# file={args.file} bytes={len(data)} storage={args.storage}")
    print(f"# agent=0x{args.agent:08X} partner=0x{args.partner:08X} pages={len(pages)}")
    print("# 1) query partition (before FOTA start, channel byte 0x05)")
    print(rp.frame(rp.RACE_FOTA_TWS_QUERY_PARTITION, b"\x00", fota=False).hex())
    print("# 2) start (twin, active)")
    print(rp.frame(rp.RACE_FOTA_START, bytes([3, 1])).hex())
    print("# 3) query interval")
    print(rp.frame(rp.RACE_FOTA_QUERY_TRANSMIT_INTERVAL, bytes([1, 0])).hex())
    print("# 4) start transactions")
    print(rp.frame(rp.RACE_FOTA_START_TRANSACTION).hex())
    print(rp.frame(rp.RACE_FOTA_TWS_START_TRANSACTION).hex())
    print("# 5) erase 0x300")
    print(rp.frame(rp.RACE_FOTA_WRITE_STATE, rp.u16(APP_TWS_ERASE_START)).hex())
    print(rp.frame(rp.RACE_FOTA_TWS_WRITE_STATE,
                   rp.u16(APP_TWS_ERASE_START) * 2).hex())
    print("# 6) erase each 4K page")
    for off in range(0, len(data), 4096):
        cmd = (bytes([args.storage]) + rp.u32(0x1000) +
               rp.u32(args.agent + off) + bytes([args.storage]) +
               rp.u32(0x1000) + rp.u32(args.partner + off))
        print(rp.frame(rp.RACE_TWS_STORAGE_PARTITION_ERASE, cmd).hex())
    print("# 7) erase complete 0x301")
    print(rp.frame(rp.RACE_FOTA_WRITE_STATE, rp.u16(APP_TWS_ERASE_COMPLETE)).hex())
    print(rp.frame(rp.RACE_FOTA_TWS_WRITE_STATE,
                   rp.u16(APP_TWS_ERASE_COMPLETE) * 2).hex())
    print("# 8) write start 0x310")
    print(rp.frame(rp.RACE_FOTA_WRITE_STATE, rp.u16(APP_TWS_WRITE_START)).hex())
    print("# 9) program pages, 2 pages per command")
    for i in range(0, len(pages), 2):
        group = pages[i:i + 2]
        payload = bytearray([args.storage, len(group)])
        for addr, chunk in group:
            payload.append(rp.crc8(chunk))
            payload += rp.u32(addr)
            payload += chunk
        print(rp.frame(rp.RACE_STORAGE_PAGE_PROGRAM, bytes(payload)).hex())
    print("# 10) integrity agent + partner, state 0x311")
    print(rp.frame(rp.RACE_FOTA_INTEGRITY_CHECK,
                   bytes([1, 0, args.storage])).hex())
    print(rp.frame(rp.RACE_FOTA_WRITE_STATE,
                   rp.u16(APP_TWS_INTEGRITY_CHECK_SUCCESS)).hex())
    print(rp.frame(rp.RACE_FOTA_INTEGRITY_CHECK,
                   bytes([1, 1, args.storage])).hex())
    print(rp.frame(rp.RACE_FOTA_TWS_WRITE_STATE,
                   rp.u16(APP_TWS_INTEGRITY_CHECK_SUCCESS) * 2).hex())
    print("# 11) query state / commit")
    print(rp.frame(rp.RACE_FOTA_TWS_QUERY_STATE).hex())
    print(rp.frame(rp.RACE_FOTA_TWS_COMMIT).hex())


def do_query(t: BridgeTransport):
    c = OtaClient(t)
    is_right = c.check_agent()
    print(f"agent_is_right={is_right} (agent={('right' if is_right else 'left')})")
    for role in (0, 1):
        print(f"battery(role={role})={c.get_battery(role)}")
        print(f"version(role={role})={c.get_version(role)!r}")
    try:
        print(f"tws_state={c.query_state_tws()}")
        p = c.query_partition_tws()
        print(f"partition: storage={p.storage_type} agent=0x{p.agent_addr:08X}/"
              f"0x{p.agent_len:X} partner=0x{p.partner_addr:08X}/0x{p.partner_len:X}")
    except (TimeoutError, RaceError) as e:
        print(f"tws query failed ({e}); trying single")
        print(f"single_state={c.query_state_single()}")
        p = c.query_partition_single()
        print(f"partition: storage={p.storage_type} agent=0x{p.agent_addr:08X}/"
              f"0x{p.agent_len:X}")


def do_update(args, t: BridgeTransport):
    data = open(args.file, "rb").read()
    sha, crc = verify_package(data, args.crc)
    model_guess = model_from_filename(args.file)
    expected_version = args.expect_version or version_from_filename(args.file)
    print(f"file={args.file} bytes={len(data)} sha256_header={sha} crc32={crc}")
    print(f"model_guess={model_guess!r} target_version={expected_version!r}")

    if args.model and model_guess and args.model.upper() not in model_guess.upper():
        raise RaceError(f"file model {model_guess!r} does not match --model {args.model!r}")

    c = OtaClient(t)
    c.t.drain(0.2)
    is_right = c.check_agent()
    v0, v1 = c.get_version(0), c.get_version(1)
    b0, b1 = c.get_battery(0), c.get_battery(1)
    print(f"agent={'right' if is_right else 'left'} "
          f"left_battery={b0} right_battery={b1} "
          f"left_version={v0!r} right_version={v1!r}")

    if min(b0, b1) < args.min_battery:
        raise RaceError(
            f"battery too low: {b0}/{b1} < {args.min_battery}%")

    state = c.query_state_tws()
    print(f"initial state: {fmt_state(state[0])} / {fmt_state(state[1])}")
    if state not in ((257, 257), (65535, 65535)):
        raise RaceError(
            "device has a non-idle FOTA state; refusing to start a new "
            f"transfer on top of {state}")

    p = c.query_partition_tws()
    print(f"partition: storage={p.storage_type} "
          f"agent=0x{p.agent_addr:08X}/0x{p.agent_len:X} "
          f"partner=0x{p.partner_addr:08X}/0x{p.partner_len:X}")
    if p.agent_addr == 0 or p.agent_len == 0:
        raise RaceError("invalid agent partition")
    if p.partner_addr == 0 or p.partner_len == 0:
        raise RaceError("this PoC only supports TWS partition reports")
    partition_errors = fw_package.protected_range_errors(
        p.agent_addr, p.agent_len, "agent FOTA partition")
    partition_errors.extend(fw_package.protected_range_errors(
        p.partner_addr, p.partner_len, "partner FOTA partition"))
    if partition_errors:
        raise RaceError("refusing write to protected boot area: "
                        + "; ".join(partition_errors))
    if len(data) > p.agent_len - ERASE_SIZE:
        raise RaceError(f"firmware too large: {len(data)} > {p.agent_len - ERASE_SIZE}")

    erase_pages = (len(data) + ERASE_SIZE - 1) // ERASE_SIZE
    pages = build_pages(data, p.agent_addr)
    print(f"erase_pages={erase_pages} program_pages={len(pages)} "
          f"program_commands={(len(pages) + 1) // 2}")

    if args.preflight:
        print("preflight OK; no data written")
        return

    if not args.yes:
        print("WARNING: this writes the firmware staging area and commits it.")
        print("Type FLASH to continue: ", end="", flush=True)
        if input().strip() != "FLASH":
            print("aborted")
            return

    try:
        for attempt in range(1, 4):
            print(f"=== pass {attempt} ===", flush=True)
            if attempt > 1:
                print("reconnecting after role switch...", flush=True)
                reopen_transport(t, attempts=8, delay=3.0)
                c = OtaClient(t)
                c.t.drain(0.2)
                p = c.query_partition_tws()
                print(f"partition: storage={p.storage_type} "
                      f"agent=0x{p.agent_addr:08X}/0x{p.agent_len:X} "
                      f"partner=0x{p.partner_addr:08X}/0x{p.partner_len:X}",
                      flush=True)

            c.start_tws()
            c.query_interval(0)
            c.start_transaction()
            c.tws_start_transaction()
            c.write_state(APP_TWS_ERASE_START)
            c.tws_write_state(APP_TWS_ERASE_START)

            # Pass 1: erase both sides (the app's normal path).
            # Later passes: erase only the current agent, otherwise we would
            # erase the side that was already programmed in the previous pass.
            print(f"erasing {erase_pages} pages...", flush=True)
            started = time.monotonic()
            for idx, off in enumerate(range(0, len(data), ERASE_SIZE)):
                if attempt == 1 and off + ERASE_SIZE <= p.partner_len:
                    c.erase_tws(p.storage_type, p.agent_addr + off, ERASE_SIZE,
                                p.partner_addr + off, ERASE_SIZE)
                else:
                    c.erase_tws(p.storage_type, p.agent_addr + off, ERASE_SIZE,
                                0, 0)
                if idx % 50 == 0 or idx + 1 == erase_pages:
                    elapsed = time.monotonic() - started
                    print(f"  erase {idx + 1}/{erase_pages} "
                          f"({elapsed:.1f}s)", flush=True)

            c.write_state(APP_TWS_ERASE_COMPLETE)
            c.tws_write_state(APP_TWS_ERASE_COMPLETE)
            erased_state = c.query_state_tws()
            print(f"state after erase: {fmt_state(erased_state[0])} / "
                  f"{fmt_state(erased_state[1])}", flush=True)

            c.write_state(APP_TWS_WRITE_START)
            print(f"programming {len(pages)} pages...", flush=True)
            started = time.monotonic()
            for i in range(0, len(pages), 2):
                c.program(p.storage_type, pages[i:i + 2])
                if (i // 2) % 100 == 0 or i + 2 >= len(pages):
                    elapsed = time.monotonic() - started
                    print(f"  program {min(i + 2, len(pages))}/{len(pages)} "
                          f"({elapsed:.1f}s)", flush=True)

            c.integrity(0, p.storage_type)
            c.write_state(APP_TWS_INTEGRITY_CHECK_SUCCESS)
            partner_ok = True
            try:
                c.integrity(1, p.storage_type)
            except (RaceError, TimeoutError) as e:
                partner_ok = False
                print(f"partner integrity failed: {e} (will try role switch)",
                      flush=True)
            if partner_ok:
                c.tws_write_state(APP_TWS_INTEGRITY_CHECK_SUCCESS)
            else:
                print("skipping TWS 785 state because partner integrity failed",
                      flush=True)

            agent_state, partner_state = c.query_state_tws()
            print(f"state after pass {attempt}: "
                  f"{fmt_state(agent_state)} / {fmt_state(partner_state)}",
                  flush=True)
            if agent_state == APP_TWS_INTEGRITY_CHECK_SUCCESS and \
                    partner_state == APP_TWS_INTEGRITY_CHECK_SUCCESS:
                print("both sides ready; sending commit", flush=True)
                c.commit_tws()
                print("commit sent; waiting for reboot and verifying", flush=True)
                ok, left_version, right_version = verify_after_commit(
                    t, expected_version)
                if ok:
                    print("update verified: device rebooted in idle state",
                          flush=True)
                    print(f"version: left={left_version!r} "
                          f"right={right_version!r}", flush=True)
                    return
                raise RaceError("commit sent but post-update verification failed")
            if agent_state == APP_TWS_INTEGRITY_CHECK_SUCCESS:
                print("agent is ready but partner is not; role switch", flush=True)
                try:
                    c.role_switch()
                except (BridgeClosed, TimeoutError, RaceError) as e:
                    print(f"role switch ended: {e}", flush=True)
                time.sleep(2)
                continue
            raise RaceError(
                f"unexpected state after pass: {agent_state}/{partner_state}")

        raise RaceError("update did not converge after 3 passes")
    except BaseException as e:
        print(f"update failed: {e}", file=sys.stderr, flush=True)
        try:
            c.abort(1)
        except Exception:
            pass
        raise


def main():
    ap = argparse.ArgumentParser(description=__doc__,
                                 formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = ap.add_subparsers(dest="cmd", required=True)

    p = sub.add_parser("list")
    p.add_argument("--mac", required=True)
    p.add_argument("--uuid", default=DEFAULT_UUID)

    p = sub.add_parser("query")
    p.add_argument("--mac", required=True)
    p.add_argument("--uuid", default=DEFAULT_UUID)

    p = sub.add_parser("stop")
    p.add_argument("--mac", required=True)
    p.add_argument("--uuid", default=DEFAULT_UUID)
    p.add_argument("--reason", type=int, default=0)

    p = sub.add_parser("update")
    p.add_argument("--mac", required=True)
    p.add_argument("--uuid", default=DEFAULT_UUID)
    p.add_argument("--file", required=True)
    p.add_argument("--yes", action="store_true",
                   help="do not prompt before writing")
    p.add_argument("--preflight", action="store_true",
                   help="run all checks and print the plan, but do not write")
    p.add_argument("--min-battery", type=int, default=70,
                   help="minimum battery percentage for both sides (default 70)")
    p.add_argument("--expect-version",
                   help="expected version suffix after update, e.g. 1.040")
    p.add_argument("--model", help="expected model in the firmware filename")
    p.add_argument("--crc", help="expected CRC32 of the whole firmware file")

    p = sub.add_parser("plan")
    p.add_argument("--file", required=True)
    p.add_argument("--storage", type=lambda x: int(x, 0), default=0)
    p.add_argument("--agent", type=lambda x: int(x, 0), required=True)
    p.add_argument("--partner", type=lambda x: int(x, 0), default=0)

    args = ap.parse_args()
    if args.cmd == "plan":
        plan(args)
        return
    if args.cmd == "update":
        verify_safe_write_targets(args.file)

    if args.cmd == "list":
        # Run the bridge's service lister directly (no protocol).
        proc = subprocess.run(["dotnet", BRIDGE_DLL, "list", args.mac],
                              capture_output=True, text=True)
        sys.stderr.write(proc.stderr)
        return proc.returncode

    t = BridgeTransport(args.mac, args.uuid)
    try:
        t.open()
        if args.cmd == "query":
            do_query(t)
        elif args.cmd == "stop":
            c = OtaClient(t)
            c.stop(args.reason)
            print(f"state={c.query_state_tws()}")
        else:
            do_update(args, t)
    finally:
        t.close()


if __name__ == "__main__":
    try:
        main()
    except RaceError as exc:
        print(f"error: {exc}", file=sys.stderr)
        raise SystemExit(2)
