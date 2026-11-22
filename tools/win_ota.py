#!/usr/bin/env python3
"""Windows OTA PoC for Panasonic/Technics Airoha-based headphones.

This is a clean-room reimplementation of the update flow found in the
Technics Audio Connect APK. It talks RACE over Bluetooth Classic SPP using a
small WinRT RFCOMM bridge (RfcommBridge).

Read-only queries have been verified on an EAH-AZ100. The write path is a PoC
and has NOT been validated on hardware. Flashing firmware can brick the
headset. Use at your own risk.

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
import os
import queue
import subprocess
import sys
import threading
import time
from dataclasses import dataclass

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
        self._reader = threading.Thread(target=self._read_loop, daemon=True)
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

    def _read_loop(self):
        assert self.proc and self.proc.stdout
        fd = self.proc.stdout.fileno()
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

    def close(self):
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
                timeout: float = 10.0, retries: int = 3) -> rp.Frame:
        last: Exception | None = None
        for attempt in range(1, retries + 1):
            try:
                self._send(race_id, payload)
                deadline = time.monotonic() + timeout
                while True:
                    f = self.t.read_frame(max(0.1, deadline - time.monotonic()))
                    if f.race_id == race_id and f.frame_type in expected:
                        if f.status not in (0, None):
                            raise RaceError(
                                f"race 0x{race_id:04X} status 0x{f.status:02X}")
                        return f
                    # Ignore unrelated indications/duplicates.
                    self.log(f"  [skip] type=0x{f.frame_type:02X} id=0x{f.race_id:04X} "
                             f"status={f.status}")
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
        f = self.request(rp.RACE_FOTA_QUERY_STATE)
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
        f = self.request(rp.RACE_FOTA_PARTITION_INFO, b"\x00")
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
        self.request(rp.RACE_FOTA_START, bytes([3, 1]))

    def start_single(self):
        self.fota_started = True
        # recipient 1 (agent), mode 1 (Active)
        self.request(rp.RACE_FOTA_START, bytes([1, 1]))

    def query_interval(self, role: int = 0):
        self.request(rp.RACE_FOTA_QUERY_TRANSMIT_INTERVAL, bytes([1, role]))

    def write_state(self, state: int):
        self.request(rp.RACE_FOTA_WRITE_STATE, rp.u16(state), expected=(rp.RESPONSE,))

    def tws_write_state(self, state: int):
        self.request(rp.RACE_FOTA_TWS_WRITE_STATE,
                     rp.u16(state) + rp.u16(state))

    def start_transaction(self):
        self.request(rp.RACE_FOTA_START_TRANSACTION, expected=(rp.RESPONSE,))

    def tws_start_transaction(self):
        self.request(rp.RACE_FOTA_TWS_START_TRANSACTION)

    def erase_tws(self, storage: int, agent_addr: int, agent_len: int,
                  partner_addr: int = 0, partner_len: int = 0):
        payload = (bytes([storage]) + rp.u32(agent_len) + rp.u32(agent_addr) +
                   bytes([storage]) + rp.u32(partner_len) + rp.u32(partner_addr))
        self.request(rp.RACE_TWS_STORAGE_PARTITION_ERASE, payload)

    def erase_single(self, storage: int, addr: int, length: int):
        payload = bytes([storage]) + rp.u32(addr) + rp.u32(length)
        self.request(rp.RACE_STORAGE_PARTITION_ERASE, payload)

    def program(self, storage: int, pages: list[tuple[int, bytes]]):
        payload = bytearray([storage, len(pages)])
        for addr, data in pages:
            payload.append(rp.crc8(data))
            payload += rp.u32(addr)
            payload += data
        self.request(rp.RACE_STORAGE_PAGE_PROGRAM, bytes(payload))

    def integrity(self, role: int, storage: int):
        self.request(rp.RACE_FOTA_INTEGRITY_CHECK, bytes([1, role, storage]))

    def role_switch(self):
        self.request(rp.RACE_ROLE_SWITCH, timeout=20.0)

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
    c = OtaClient(t)
    print(f"agent_is_right={c.check_agent()}")
    print(f"battery={c.get_battery(0)} version={c.get_version(0)!r}")
    p = c.query_partition_tws()
    print(f"partition: storage={p.storage_type} agent=0x{p.agent_addr:08X}/"
          f"0x{p.agent_len:X} partner=0x{p.partner_addr:08X}/0x{p.partner_len:X}")
    if p.storage_type != 1 and p.agent_addr == 0:
        raise RaceError("invalid agent partition address")
    if len(data) > p.agent_len - 4096:
        raise RaceError(f"firmware too large: {len(data)} > {p.agent_len - 4096}")

    for attempt in range(1, 4):
        print(f"=== pass {attempt} ===")
        if attempt > 1:
            print("reconnecting after role switch...")
            time.sleep(3)
            t.close()
            t.open()
            time.sleep(2)
            c = OtaClient(t)
            p = c.query_partition_tws()
            print(f"partition: storage={p.storage_type} agent=0x{p.agent_addr:08X}/"
                  f"0x{p.agent_len:X} partner=0x{p.partner_addr:08X}/0x{p.partner_len:X}")

        c.start_tws()
        c.query_interval(0)
        c.start_transaction()
        c.tws_start_transaction()
        c.write_state(APP_TWS_ERASE_START)
        c.tws_write_state(APP_TWS_ERASE_START)

        # Pass 1: erase both sides (the app's normal path).
        # Later passes: erase only the current agent, otherwise we would erase
        # the side that was already programmed in the previous pass.
        print("erasing...")
        for off in range(0, len(data), 4096):
            if attempt == 1 and off < p.partner_len:
                c.erase_tws(p.storage_type, p.agent_addr + off, 0x1000,
                            p.partner_addr + off, 0x1000)
            else:
                c.erase_tws(p.storage_type, p.agent_addr + off, 0x1000, 0, 0)

        c.write_state(APP_TWS_ERASE_COMPLETE)
        c.tws_write_state(APP_TWS_ERASE_COMPLETE)
        c.write_state(APP_TWS_WRITE_START)

        pages = build_pages(data, p.agent_addr)
        print(f"programming {len(pages)} pages...")
        for i in range(0, len(pages), 2):
            c.program(p.storage_type, pages[i:i + 2])
            if (i // 2) % 100 == 0:
                print(f"  {i}/{len(pages)}", flush=True)

        c.integrity(0, p.storage_type)
        c.write_state(APP_TWS_INTEGRITY_CHECK_SUCCESS)
        try:
            c.integrity(1, p.storage_type)
        except (RaceError, TimeoutError) as e:
            print(f"partner integrity failed: {e} (will try role switch)")
        c.tws_write_state(APP_TWS_INTEGRITY_CHECK_SUCCESS)

        agent_state, partner_state = c.query_state_tws()
        print(f"state after pass {attempt}: agent={agent_state} partner={partner_state}")
        if agent_state == APP_TWS_INTEGRITY_CHECK_SUCCESS and \
                partner_state == APP_TWS_INTEGRITY_CHECK_SUCCESS:
            print("both sides ready; commit")
            c.commit_tws()
            return
        if agent_state == APP_TWS_INTEGRITY_CHECK_SUCCESS:
            print("role switch")
            try:
                c.role_switch()
            except (BridgeClosed, TimeoutError) as e:
                print(f"role switch ended: {e}")
            # Wait for the device to drop the SPP link.
            time.sleep(2)
            continue
        raise RaceError(f"unexpected state agent={agent_state} partner={partner_state}")

    raise RaceError("update did not converge after 3 passes")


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

    p = sub.add_parser("update")
    p.add_argument("--mac", required=True)
    p.add_argument("--uuid", default=DEFAULT_UUID)
    p.add_argument("--file", required=True)

    p = sub.add_parser("plan")
    p.add_argument("--file", required=True)
    p.add_argument("--storage", type=lambda x: int(x, 0), default=0)
    p.add_argument("--agent", type=lambda x: int(x, 0), required=True)
    p.add_argument("--partner", type=lambda x: int(x, 0), default=0)

    args = ap.parse_args()
    if args.cmd == "plan":
        plan(args)
        return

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
        else:
            do_update(args, t)
    finally:
        t.close()


if __name__ == "__main__":
    main()
