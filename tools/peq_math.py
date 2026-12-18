# SPDX-License-Identifier: AGPL-3.0-or-later
# Copyright (C) 2026 feiudfyg

"""Generate Airoha PEQ fixed-point coefficients without vendor binaries."""

from __future__ import annotations

import math
import struct
from typing import Iterable, Mapping

RATE_IDS = ((44100, 1), (48000, 2), (88200, 5), (96000, 6))

TYPE_BY_NAME = {
    "lowpass": 0,
    "xpf_lpf": 0,
    "highpass": 1,
    "xpf_hpf": 1,
    "peaking": 2,
    "low_shelf": 3,
    "high_shelf": 4,
}
TYPE_NAMES = {0: "lowpass", 1: "highpass", 2: "peaking", 3: "low_shelf", 4: "high_shelf"}


def _band_values(band) -> tuple[int, float, float, float]:
    if isinstance(band, Mapping):
        kind = band.get("type", 2)
        freq = float(band["freq"])
        gain = float(band.get("gain", 0.0))
        q = float(band.get("q", 1.4))
    else:
        kind, freq, gain, q = band
        freq, gain, q = float(freq), float(gain), float(q)
    if isinstance(kind, str):
        kind = TYPE_BY_NAME[kind.lower()]
    return int(kind), freq, gain, q


def _biquad(kind: int, freq: float, gain: float, q: float, fs: int) -> list[float]:
    if q <= 0.0:
        raise ValueError("Q must be positive")
    w0 = 2.0 * math.pi * freq / fs
    cos_w0 = math.cos(w0)
    sin_w0 = math.sin(w0)
    if kind in (0, 1):
        alpha = sin_w0 / (2.0 * q)
        a0 = 1.0 + alpha
        if kind == 0:
            b0 = (1.0 - cos_w0) * 0.5 / a0
            b1 = (1.0 - cos_w0) / a0
            b2 = b0
        else:
            b0 = (1.0 + cos_w0) * 0.5 / a0
            b1 = -(1.0 + cos_w0) / a0
            b2 = b0
        return [b0, b1, b2, -2.0 * cos_w0 / a0, (1.0 - alpha) / a0]

    if kind not in (2, 3, 4):
        raise ValueError(f"unsupported PEQ band type: {kind}")

    a = 10.0 ** (gain / 40.0)
    if kind == 2:
        alpha = sin_w0 / (2.0 * q)
        den = 1.0 + alpha / a
        return [
            (1.0 + alpha * a) / den,
            (-2.0 * cos_w0) / den,
            (1.0 - alpha * a) / den,
            (-2.0 * cos_w0) / den,
            (1.0 - alpha / a) / den,
        ]

    alpha = (sin_w0 / (2.0 * q)) * (2.0 * math.sqrt(a))
    if kind == 3:
        a0 = (a + 1.0) + (a - 1.0) * cos_w0 + alpha
        return [
            a * ((a + 1.0) - (a - 1.0) * cos_w0 + alpha) / a0,
            2.0 * a * ((a - 1.0) - (a + 1.0) * cos_w0) / a0,
            a * ((a + 1.0) - (a - 1.0) * cos_w0 - alpha) / a0,
            -2.0 * ((a - 1.0) + (a + 1.0) * cos_w0) / a0,
            ((a + 1.0) + (a - 1.0) * cos_w0 - alpha) / a0,
        ]

    a0 = (a + 1.0) - (a - 1.0) * cos_w0 + alpha
    return [
        a * ((a + 1.0) + (a - 1.0) * cos_w0 + alpha) / a0,
        -2.0 * a * ((a - 1.0) + (a + 1.0) * cos_w0) / a0,
        a * ((a + 1.0) + (a - 1.0) * cos_w0 - alpha) / a0,
        2.0 * ((a - 1.0) - (a + 1.0) * cos_w0) / a0,
        ((a + 1.0) - (a - 1.0) * cos_w0 - alpha) / a0,
    ]


def _peak_response(coeffs: list[list[float]], fs: int) -> float:
    peak = 0.0
    step = 2.0 * math.pi / fs
    for freq in range(fs // 2 + 1):
        w = freq * step
        cos_w = math.cos(w)
        sin_w = math.sin(w)
        cos_2w = 2.0 * cos_w * cos_w - 1.0
        sin_2w = 2.0 * sin_w * cos_w
        magnitude = 1.0
        for b0, b1, b2, a1, a2 in coeffs:
            num_re = b0 * cos_2w + b1 * cos_w + b2
            num_im = b0 * sin_2w + b1 * sin_w
            den_re = cos_2w + a1 * cos_w + a2
            den_im = sin_2w + a1 * sin_w
            magnitude *= math.hypot(num_re, num_im) / math.hypot(den_re, den_im)
        if magnitude > peak:
            peak = magnitude
    return peak


def _quantize(value: float, fraction_bits: int) -> int:
    scale = 1 << fraction_bits
    raw = math.floor(value * scale + 0.5)
    raw = max(-(1 << 23), min((1 << 23) - 1, raw))
    return (raw << 8) & 0xFFFFFFFF


def _write_word(out: bytearray, word: int) -> None:
    out.extend(struct.pack("<HH", (word >> 16) & 0xFFFF, word & 0xFFFF))


def generate_payload(bands: Iterable, master_gain: float = -7.5) -> bytes:
    items = [_band_values(b) for b in bands]
    if not items:
        raise ValueError("at least one EQ band is required")
    band_count = len(items)
    out = bytearray(b"\x00\x04\x00\x00\x00")
    for fs, rate_id in RATE_IDS:
        coeffs = [_biquad(kind, freq, gain, q, fs) for kind, freq, gain, q in items]
        maxima = [max(abs(c[0]), abs(c[1]) * 0.5, abs(c[2])) for c in coeffs]
        product = math.prod(maxima)
        peak = _peak_response(coeffs, fs)
        scale = peak / 4.0 if peak > 4.0 else 1.0
        cap = 8.0 if peak > 8.0 else peak

        master_db = float(master_gain)
        if peak > 8.0:
            if master_db > 0.0:
                master_db = 0.0
        else:
            limit = 18.0618 - 20.0 * math.log10(peak)
            if master_db > limit:
                master_db = limit
        master_linear = 10.0 ** (master_db / 20.0)
        trailing = master_linear * 1.19 * product * scale * cap / peak

        out.extend(struct.pack("<HH", rate_id, 10 * band_count + 3))
        out.extend(struct.pack("<h", band_count))
        for index, coeff in enumerate(coeffs):
            divisor = maxima[index] * (1.19 * scale if index == 0 else 1.0)
            b0, b1, b2, a1, a2 = coeff
            for value, bits in (
                (b0 / divisor, 23),
                (b1 / divisor, 22),
                (b2 / divisor, 23),
                (a1, 22),
                (a2, 23),
            ):
                _write_word(out, _quantize(value, bits))
        _write_word(out, _quantize(trailing, 18))
    return bytes(out)
