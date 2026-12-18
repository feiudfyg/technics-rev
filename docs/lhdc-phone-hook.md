<!-- SPDX-License-Identifier: AGPL-3.0-or-later -->
<!-- Copyright (C) 2026 feiudfyg -->

# Phone-side LHDC hook and current blocker

Date: 2026-11-23 (status updated 2026-12-18)

> **Current status:** the same module package (`org.feiudfyg.az100hook`) now
> also enables LE Audio/LC3; see `docs/leaudio-oneplus.md`. The replacement
> test unit is `BC:3E:0B:35:AD:61` (peer `...AD:52`) on stock 1.040; the LHDC
> MAC below is historical.
>
> Phone-side LHDC initialization works, and a valid LHDC V5 SEP makes the
> phone select LHDC V5, but the headset rejects AVDTP `SET_CONFIG` with
> `0xC1` (INVALID_CODEC_TYPE). No LHDC audio has been decoded. A first modified
> firmware image did not boot and is quarantined; see
> `docs/postmortem-az100-lhdc-flash.md`. The sections below are chronological
> notes from the original unit; earlier conclusions about `0x0423B4BC` were
> corrected by the 2026-11-29 tests.

Hardware:

- Technics EAH-AZ100, firmware `JNZ1ZD 1.030`, MAC `BC:3E:0B:20:46:3C`
- OnePlus Ace 5 `PKG110`, Android 15 / ColorOS 15, KernelSU, Vector/LSPosed

## Vector/LSPosed module

A minimal legacy-Xposed module is at `tools/lsposed_lhdc`:

- package `org.feiudfyg.az100hook` (module `AZ100 Hook`)
- scope `com.android.bluetooth`
- adds the Oplus interop record
  `OplusA2dpEnableLhdcV3Codec` through
  `IOplusBluetoothInteropUtil.interopDatabaseAdd`
- sets `vendor.bluetooth.lhdc_codec.supported=true` at runtime and reconnects
  A2DP

An earlier version patched `oplus_btif_lhdc_codec_is_supported` (`0x79d424`)
to `mov w0, #1; ret` through `/proc/self/mem`. That bypassed the Magisk
mount-namespace problem when run as root, but the module itself gets `EACCES`
on `/proc/self/mem` on Android 15. The current source uses the Java interop API
and `SystemProperties.set("vendor.bluetooth.lhdc_codec.supported", "true")`
instead.

Verified after restarting Bluetooth:

```text
oplus_btif_lhdc_codec_is_supported: platform: a2dp_lhdc_codec.supported = 1
Init: a2dp_offload_enabled_=1, User: a2dp_lhdc_codec.enabled=1,
      Platform: lhdc_codec.supported=1
init: initialized Source codec LHDC V5, idx 19
init: initialized Source codec LHDC V3, idx 18
```

The module does not need YukiHookAPI. YukiHookAPI would only remove Java
boilerplate; the check is a native function.

## Initial 2026-11-23 findings (historical)

With the module active, the phone's local codec list contains LHDC V3/V5 but
`mCodecsSelectableCapabilities` still contains only AAC/SBC (or LDAC/AAC/SBC
when the headset advertises LDAC). The missing half is the headset-side A2DP
SEP capability.

Observed stock AZ100 A2DP record in shared RAM:

```text
0x0423B4BC: ff 01 08 2d 01 00 00 aa 00 3c 07 00   (LDAC)
```

Patching this 10-byte LHDC record changed what the phone reported as remote
SEPs at the time, but the phone did not add LHDC to its selectable list. It was
initially assumed to be an internal Airoha structure rather than the advertised
capability buffer. **Correction:** the 2026-11-29 tests below showed that
`0x0423B4BC` is the advertised SEP record; the 10-byte codec-info form was
rejected by the phone parser, and an 11-byte form with LOSC 13 is required.

Other RAM records:

- `0x082EA980` contains the stock app-section codec table:
  `... 2D 01 00 00 AA 00 A9 08 00 00 01 00 3A 05 00 00 35 4C 00 98 03 25 04 ...`
- `0x082EA991` is the LHDC V5 CIE (`3A 05 00 00 35 4C ...`). This matches the
  earlier IDA finding. The table is a flash alias: writing it through RACE
  `0x1681` caused the headset to reset, and the original bytes returned after
  reconnect. It cannot be used as a safe RAM patch.

The phone parser expects a codec info beginning with `0D 00 FF`; the local
builder is `A2DP_BuildInfoLhdcV5` at app-section `0xA80E7C` and the parser is
`A2DP_ParseInfoLhdcV5` at `0xA7ED00`. The stock headset table is not enough by
itself.

## Failed / reverted experiments

- Magisk system-library overlay: not visible to `com.android.bluetooth` due
  mount namespaces.
- Setting `vendor.bluetooth.lhdc_codec.supported=1`: property read denied in
  the Bluetooth domain; no effect.
- Patching `OplusIsDisableLHDCodec` (`0x82A3B0`) to return 0: no change.
- Patching `0x0423B4BC` to LHDC V3/V5: remote records changed, selectable list
  did not add LHDC.
- Writing the stock app table at `0x082EA980`: headset reset; reverted by
  reconnect/reboot.
- A2DP offload is now reported as `1`; this did not by itself enable LHDC.

## OnePlus LHDC gate follow-up (2026-11-28)

- The headset-side RAM SEP at `0x0423B4BC` was changed to the valid LHDC V5
  record `ff 01 0a 3a 05 00 00 35 4c 30 07 11 40 00 02 00 01 00`.
  HCI confirms the headset sends the expected LHDC V5 CIE
  `0D 00 FF 3A 05 00 00 35 4C 30 07 11 40`.
- The phone nevertheless keeps `mCodecsSelectableCapabilities` at AAC/SBC
  (LDAC returns after restoring the original SEP). `bt_config.conf` does show
  `Codecs = SBC,AAC,LHDC V5`, so the advertisement is parsed and persisted.
- The Bluetooth process was patched in memory at these OnePlus native gates:
  `libbluetooth_jni.so+0x79d424` (platform-supported), `+0x85f96c`
  (selectable predicate), `+0xa97d6c` (`oplus_check_skip_codec` return), the
  global byte `+0xeae2f9`, and the `OPPO Enco` interop string at `+0x41046`.
  Patching these before process initialization did not add LHDC to
  `mCodecsSelectableCapabilities`; no LHDC connection was attempted.
- `lhdcv5BT_enc: lhdcv5BT_get_bitrate: Handle is NULL!` is logged during A2DP
  setup, but the encoder library is present and LHDC V5 is initialized as a
  local source codec.
- Writing `bt_config.conf` from a root shell is blocked by SELinux type
  enforcement on `bluetooth_data_file`; writing as the Bluetooth domain (or
  using the framework's own `setAlias`/config APIs) is required for a clean
  `Aliase`/`SelectedCodecs` experiment.
- All RAM patches were cleared by restarting Bluetooth, and the headset SEP was
  restored to the original LDAC record. The phone reconnected at LDAC
  96 kHz / 32-bit. No firmware was flashed.

## Android package extraction and the exact platform gate (2026-11-29)

Pulling and decompiling the Android package exposed the intended vendor path:

- `/system/app/Bluetooth/Bluetooth.apk` (14,065,549 bytes) was pulled and
  decompiled with jadx to `work/out_bt`.
- The real Oplus code is loaded from
  `/system_ext/framework/oplus_bluetooth_common_ext.jar` (1,710,334 bytes),
  decompiled to `work/out_bt_ext`.
- `OplusBtIotCmd` handles the HFP vendor command `+OESF=<num>,<value>`.
  Value bit 32 adds the interop record `OplusA2dpEnableLhdcCodec`; the Oplus
  company id is 224. This is the normal way an Oplus earbud whitelists itself.
- The native A2DP path actually checks `OplusA2dpEnableLhdcV3Codec` in the
  interop database and rejects devices in `OplusA2dpDisableLhdcV5Codec`.
- A valid record was added through the Java API
  `IOplusBluetoothInteropUtil.interopDatabaseAdd`; the native log confirmed
  `interop_oplus_match_addr:[OplusA2dpEnableLhdcV3Codec] ... return 1`.
- Disassembly of `libbluetooth_jni.so+0x79d424` shows that
  `oplus_btif_lhdc_codec_is_supported` reads
  `vendor.bluetooth.lhdc_codec.supported` and returns true only when the value
  is exactly `"true"`. The value `"1"` is evaluated as false.
- Setting the property from the LSPosed module with `SystemProperties.set`
  reports `true` inside the process but the native code still logs
  `platform: a2dp_lhdc_codec.supported = 0`; the property write is not visible
  before native A2DP initialization. A boot `system.prop` KernelSU module did
  not take effect and was removed.
- The headset still needs a valid LHDC SEP. With the original LDAC SEP the
  selectable list remains LDAC/AAC/SBC.

This narrows the phone side to two requirements: the interop whitelist (now
proven) and a platform support value visible before `btif_av` initialization.
The remaining work is either setting the property early enough (init/boot
property, before Bluetooth starts) or patching the native check before A2DP
init; neither was left active.

## Direct interop test and the remaining headset blocker (2026-11-29)

- `OplusBtInteropUtil` was called directly (not through the factory default)
  and the native log confirmed:
  `OplusA2dpEnableLhdcV3Codec ... return 1`.
- The native `bta_av_co` path then logged:
  `3rd.lhdcv5 is support: true, and device is in isLhdcWhitelist 1`
  but continued with `First codec entry SBC` / `Next codec entry SBC,AAC`.
- The live headset record at `0x0423B4BC` was changed to the LHDC V5 record
  `ff 01 0a 3a 05 00 00 35 4c 30 07 11 40 00 02 00 01 00` and verified by
  readback. During the next A2DP connection the phone's selectable list still
  contained only AAC/SBC (LHDC was not advertised as a usable remote SEP).
  Restoring `0x0423B4BC` to LDAC immediately restored LDAC selectability.
- At this point the 10-byte LHDC record was still not accepted as a usable
  remote SEP. Later HCI captures (2026-11-29 evening, below) showed that
  `0x0423B4BC` is the advertised SEP source and that the correct 11-byte
  LHDC V5 codec-info form is accepted by the phone. The remaining blocker is
  the headset's `SET_CONFIG` validation/decoder path, not the OnePlus gate.

## Later findings and current state (2026-12-18)

- The phone-side whitelist and platform gate are working: the module adds the
  interop record and sets `vendor.bluetooth.lhdc_codec.supported=true`, and the
  phone initializes its local LHDC V3/V5 codecs.
- With the 11-byte LHDC V5 SEP at `0x0423B4BC`
  (`ff 01 0b 3a 05 00 00 35 4c ...`), HCI showed the headset advertising
  `0D 00 FF 3A 05 00 00 35 4C ...`; the phone selected LHDC V5 and sent
  `AVDTP_SET_CONFIGURATION`. The headset answered with error `0xC1`
  (INVALID_CODEC_TYPE) and closed the stream.
- Static analysis found the ARM validation stubs that produce `0xC1`:
  `0x08226F38` dispatches vendor codecs, and `0x0817F3CC` / `0x0817F3E8`
  return 0 for unknown vendor IDs. The stock firmware contains LHDC helper
  functions and an exploratory DSP-side `0x4C35` branch, but decoding is not
  proven. See `docs/a2dp-lhdc-analysis.md`.
- An app-only 1.030 image that replaced LDAC with LHDC V5 was flashed and did
  not boot. The likely cause is the repacked LZMA property byte; the image is
  quarantined and must not be flashed.
- Temporary KernelSU property modules were removed. RAM patches are reverted
  by reconnecting or restarting Bluetooth. The current replacement headset is
  on stock 1.040 and the phone is back on classic LDAC.
- No LHDC audio has been produced end-to-end.

## Next work

1. Determine whether the ARM `0x0817F3CC` / `0x0817F3E8` validation and
   `SET_CONFIG` copy can be patched at runtime or in a recoverable image, and
   whether the DSP `0x4C35` branch feeds a real decoder or only logging.
2. If a firmware test is attempted again, first repack the unmodified stock
   image with the exact pipeline and verify that it boots. Keep the stock LZMA
   properties (`0x5d`) and test one patch at a time with a hardware recovery
   path available.
3. Use a phone-side parser patch only as a last resort; it can make the phone
   select LHDC but cannot make the headset decode it.

Safety: modified firmware can brick the headset or break A2DP. Keep the stock
1.030/1.040 images, never flash the quarantined test image, and do not
interrupt a transfer.
