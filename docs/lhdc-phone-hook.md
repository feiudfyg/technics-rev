# Phone-side LHDC hook and current blocker

Date: 2026-11-23

Hardware:

- Technics EAH-AZ100, firmware `JNZ1ZD 1.030`, MAC `BC:3E:0B:20:46:3C`
- OnePlus Ace 5 `PKG110`, Android 15 / ColorOS 15, KernelSU, Vector/LSPosed

## Vector/LSPosed module

A minimal legacy-Xposed module is at `tools/lsposed_lhdc`:

- package `dev.local.lhdchook`
- scope `com.android.bluetooth`
- finds `libbluetooth_jni.so` through `/proc/self/maps`
- patches `oplus_btif_lhdc_codec_is_supported` (`0x79d424`) to
  `mov w0, #1; ret` through `/proc/self/mem`

This bypasses the Magisk mount-namespace problem: a patched
`/system/lib64/libbluetooth_jni.so` overlay was visible in the mount namespace
but the running Bluetooth process kept the original mapping.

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

## Why LHDC is still not selectable

With the module active, the phone's local codec list contains LHDC V3/V5 but
`mCodecsSelectableCapabilities` still contains only AAC/SBC (or LDAC/AAC/SBC
when the headset advertises LDAC). The missing half is the headset-side A2DP
SEP capability.

Observed stock AZ100 A2DP record in shared RAM:

```text
0x0423B4BC: ff 01 08 2d 01 00 00 aa 00 3c 07 00   (LDAC)
```

Patching this to LHDC does change what the phone reports as remote SEPs, but
the phone does not add LHDC to its selectable list. This record appears to be
an internal Airoha structure, not the actual capability buffer sent to the
phone.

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

## Current state

- Phone module installed and scoped; LHDC source codecs initialized.
- Phone and headset restored to LDAC after the tests.
- Headset app table is intact; no firmware was flashed in this phase.
- No production LHDC audio has been verified.

## Next work

1. Locate the real AVDTP SEP capability buffer on the headset, not the
   `0x0423B4BC` internal record. The phone-side parser expects the
   `0D 00 FF ...` form; a valid LHDC V5 CIE is 14 bytes.
2. Find the ARM app-section code that registers the SEP. The static table at
   `0x082EA980` has no direct code xref in the 1.030 app section; check
   computed/relative references and the DSP/shared-RAM path.
3. If no RAM shadow exists, build a modified app section offline, update its
   SHA-256 in the container, and validate the section chain before any flash.
4. Use a phone-side parser patch only as a last resort; it would make the phone
   select LHDC but would not make the headset decode it.

Safety: modified firmware can brick the headset or break A2DP. Keep the stock
1.030/1.040 images and do not interrupt a transfer.
