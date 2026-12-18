#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-or-later
# Copyright (C) 2026 feiudfyg

"""Panasonic/Technics Audio Connect FOTA client (research PoC).

Reimplements the firmware metadata + download logic from the Android app:
  GET https://appsdmvchk.svrpf.jp/pinfo/<tag>/   (HTTP Digest, x-ID, UA)
  GET https://appsdmfdl.svrpf.jp/dl/<tag>/<ver>/<file>

Only read-only vendor endpoints are used. Files are verified with the SHA-256
stored in bytes 0..31 and the XML CRC32.
"""
import argparse
import hashlib
import json
import os
import re
import ssl
import sys
import xml.etree.ElementTree as ET
import zlib

import requests
from requests.adapters import HTTPAdapter
from requests.auth import HTTPDigestAuth

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
CA = os.path.join(HERE, "certs", "sdmcacert.pem")
CHK = "https://appsdmvchk.svrpf.jp"
DL = "https://appsdmfdl.svrpf.jp"

# UnitVersion -> (digest user, digest password). The vendor credentials are
# not distributed with this repository; point TECHNICS_FOTA_CREDS at a JSON
# file (or create tools/local_credentials.json) with the same shape as
# tools/credentials.example.json.
def _load_creds():
    path = os.environ.get("TECHNICS_FOTA_CREDS",
                          os.path.join(HERE, "local_credentials.json"))
    if not os.path.isfile(path):
        return {}
    with open(path, "r", encoding="utf-8") as f:
        return {k: tuple(v) for k, v in json.load(f).items()}

CREDS = _load_creds()

# server tag -> (unit version, voice guidance tag)
MODELS = {
    "EAH-AZ70": ("V1", "VG-AZ70"),
    "EAH-A800": ("V2", "VG-A800"),
    "EAH-AZ60": ("V2", "VG-AZ60"),
    "EAH-AZ40": ("V2", "VG-AZ40"),
    "EAH-AZ80": ("V3", "VG-AZ80"),
    "EAH-AZ60M2": ("V3", "VG-AZ60M2"),
    "EAH-AZ40M2": ("V3", "VG-AZ40M2"),
    "EAH-AZ100": ("V4", "VG-AZ100"),
    "EAH-A1000": ("V5", "VG-A1000"),
}

# The app maps regional variants (E/G/P/...) to one server model tag.
ALIASES = {
    "EAH-AZ100G": "EAH-AZ100",
    "EAH-AZ100E": "EAH-AZ100",
    "EAH-AZ100P": "EAH-AZ100",
    "EAH-AZ80G": "EAH-AZ80",
    "EAH-AZ80E": "EAH-AZ80",
    "EAH-AZ60M2G": "EAH-AZ60M2",
    "EAH-AZ40M2G": "EAH-AZ40M2",
    "EAH-A1000G": "EAH-A1000",
}


def normalize(model):
    model = model.upper()
    return ALIASES.get(model, model)


def session():
    ctx = ssl.create_default_context(cafile=CA)
    # The bundled Panasonic CA is a v1 certificate; OpenSSL's strict mode
    # rejects it even though the chain is otherwise valid.
    ctx.verify_flags &= ~ssl.VERIFY_X509_STRICT

    class Adapter(HTTPAdapter):
        def init_poolmanager(self, *a, **k):
            k["ssl_context"] = ctx
            return super().init_poolmanager(*a, **k)

    s = requests.Session()
    s.mount("https://", Adapter())
    return s


def ua_fw(tag, fw="000000000"):
    """<MODEL> BT_00 + last 5 digits of version + 00."""
    tail = fw[-5:].replace(".", "")
    if not tail.isdigit():
        tail = "0000"
    return f"{tag} BT_00{tail}00"


def ua_vg(tag, vg="000000000"):
    tail = vg[-5:].replace(".", "")
    if not tail.isdigit():
        tail = "0000"
    return f"{tag} VG_00{tail}00"


def _get(s, url, tag, ua, ver):
    if ver not in CREDS:
        raise RuntimeError(
            f"missing digest credentials for {ver}; set TECHNICS_FOTA_CREDS "
            "or create tools/local_credentials.json")
    user, pw = CREDS[ver]
    r = s.get(
        url,
        headers={"User-Agent": ua, "x-ID": "FFFFFFFFFFFF"},
        auth=HTTPDigestAuth(user, pw),
        timeout=60,
    )
    r.raise_for_status()
    return r


def query_fw(s, model, fw="000000000"):
    model = normalize(model)
    ver = MODELS[model][0]
    r = _get(s, f"{CHK}/pinfo/{model}/", model, ua_fw(model, fw), ver)
    root = ET.fromstring(r.text)
    for t in root.iter():
        if t.tag.endswith("Target") and t.attrib.get("name") == "BT":
            uri = next(c for c in t if c.tag.endswith("URI"))
            return {
                "model": model,
                "version": t.attrib["ver"],
                "uri": uri.text.strip(),
                "crc": uri.attrib.get("crc"),
                "size": int(uri.attrib["size"], 16),
            }
    raise ValueError("no BT target")


def query_vg(s, model):
    model = normalize(model)
    ver = MODELS[model][0]
    tag = MODELS[model][1]
    r = _get(s, f"{CHK}/pinfo/{tag}/", tag, ua_vg(tag), ver)
    root = ET.fromstring(r.text)
    for t in root.iter():
        if t.tag.endswith("Target") and t.attrib.get("name") == "VG":
            out = {"model": tag, "version": t.attrib["ver"], "langs": {}}
            for uri in t:
                if uri.tag.endswith("URI"):
                    out["langs"][uri.attrib["no"]] = {
                        "uri": uri.text.strip(),
                        "crc": uri.attrib.get("crc"),
                        "size": int(uri.attrib["size"], 16),
                    }
            return out
    raise ValueError("no VG target")


def download(s, model, uri, ua, ver, outdir):
    r = _get(s, uri, model, ua, ver)
    data = r.content
    name = os.path.basename(uri)
    os.makedirs(outdir, exist_ok=True)
    path = os.path.join(outdir, name)
    with open(path, "wb") as f:
        f.write(data)
    return path, data


def verify(data, crc=None):
    sha_ok = hashlib.sha256(data[256:]).hexdigest() == data[:32].hex()
    crc_ok = crc is None or format(zlib.crc32(data), "08x") == crc
    return sha_ok, crc_ok


def pkg_strings(data):
    out = {}
    m = re.search(rb"v\d+\.\d+\.\d+\x00", data[0x100:0x200])
    out["package_format"] = m.group(0)[:-1].decode() if m else None
    m = re.search(rb"[a-z0-9]{4,8}!", data[0x100:0x300])
    out["chip_tag"] = m.group(0)[:-1].decode() if m else None
    return out


def cmd_list(args):
    s = session()
    for model in MODELS:
        try:
            info = query_fw(s, model)
            print(f"{model:12} {info['version']}  {info['size']:>8}  {info['uri']}")
        except Exception as e:
            print(f"{model:12} ERROR {type(e).__name__}: {e}")


def cmd_fw(args):
    s = session()
    info = query_fw(s, args.model, args.fw)
    print(f"model={info['model']} ver={info['version']} size={info['size']} crc={info['crc']}")
    print(info["uri"])
    if args.no_download:
        return
    tag = normalize(args.model)
    path, data = download(s, tag, info["uri"], ua_fw(tag, info["version"]), MODELS[tag][0], args.out)
    sha_ok, crc_ok = verify(data, info["crc"])
    print(f"saved={path} bytes={len(data)} sha256_header={sha_ok} crc32={crc_ok}")
    print("sha256:", hashlib.sha256(data).hexdigest())
    print("package:", pkg_strings(data))


def cmd_vg(args):
    s = session()
    info = query_vg(s, args.model)
    print(f"model={info['model']} latest={info['version']}")
    for lang, e in info["langs"].items():
        print(f"  {lang:6} {e['size']:>7} crc={e['crc']} {e['uri']}")
    if args.lang:
        e = info["langs"][args.lang.upper()]
        tag = info["model"]
        path, data = download(s, tag, e["uri"], ua_vg(tag), MODELS[normalize(args.model)][0], args.out)
        sha_ok, crc_ok = verify(data, e["crc"])
        print(f"saved={path} bytes={len(data)} sha256_header={sha_ok} crc32={crc_ok}")
        print("sha256:", hashlib.sha256(data).hexdigest())
        print("package:", pkg_strings(data))


def main():
    ap = argparse.ArgumentParser(description=__doc__)
    sub = ap.add_subparsers(dest="cmd", required=True)

    p = sub.add_parser("list", help="list latest firmware for all known models")
    p.set_defaults(func=cmd_list)

    p = sub.add_parser("fw", help="query/download firmware")
    p.add_argument("model", help="e.g. EAH-AZ80 or EAH-AZ100G (aliases are normalized)")
    p.add_argument("--fw", default="000000000", help="current firmware version for User-Agent")
    p.add_argument("--out", default=os.path.join(ROOT, "firmware"))
    p.add_argument("--no-download", action="store_true")
    p.set_defaults(func=cmd_fw)

    p = sub.add_parser("vg", help="query/download voice guidance")
    p.add_argument("model")
    p.add_argument("--lang", help="DE/EN/ES/FR/FR-CA/IT/JA/PL/RU/UK/CMN/YUE")
    p.add_argument("--out", default=os.path.join(ROOT, "firmware"))
    p.set_defaults(func=cmd_vg)

    args = ap.parse_args()
    args.func(args)


if __name__ == "__main__":
    main()
