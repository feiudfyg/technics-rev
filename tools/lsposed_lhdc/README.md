<!-- SPDX-License-Identifier: AGPL-3.0-or-later -->
<!-- Copyright (C) 2026 feiudfyg -->

# AZ100 Hook (LSPosed/Vector module)

This is a minimal legacy-Xposed module for Vector/LSPosed that hooks the
Bluetooth stack in `com.android.bluetooth`.

- Package: `org.feiudfyg.az100hook`
- Entry class: `org.feiudfyg.az100hook.Az100Hook`
- Target SDK: 36, min SDK: 27

## What it does

- Loads only in `com.android.bluetooth`.
- Initializes the phone-side LHDC path via the vendor interop database and
  `SystemProperties.set("vendor.bluetooth.lhdc_codec.supported", "true")`.
  The stock AZ100 still does not decode LHDC; see the headset blocker in
  `../docs/lhdc-phone-hook.md`. Earlier experiments patched
  `oplus_btif_lhdc_codec_is_supported` through root `/proc/<pid>/mem`; the
  module itself cannot write `/proc/self/mem` on Android 15.
- Enables LE Audio/LC3 for the configured EAH-AZ100 through Bluetooth service
  hooks and the `org.feiudfyg.az100control.LE_AUDIO` broadcast.
- Keeps the main and CSIP peer bonds for LC3/LDAC switching without re-pairing;
  `repair=true` is only needed for a headset still in classic-only mode.

See `../docs/lhdc-phone-hook.md` and `../docs/leaudio-oneplus.md` for verified
behavior and remaining LHDC headset blocker.

The build script is `work/build_lhdc_interop.ps1` (local, ignored; Android SDK
36, JDK 21, debug keystore). The module uses the legacy
`IXposedHookLoadPackage` entry; a small stub of that interface is under
`stub/` for compilation only.
