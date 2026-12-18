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
- Enables LHDC via the vendor interop database and runtime property.
- Patches the native `oplus_btif_lhdc_codec_is_supported` gate when present.
- Enables LE Audio/LC3 for the configured EAH-AZ100 through Bluetooth service
  hooks and the `org.feiudfyg.az100control.LE_AUDIO` broadcast.

The build script is `work/build_lhdc_interop.ps1` (Android SDK 36, JDK 21,
debug keystore). The module uses the legacy `IXposedHookLoadPackage` entry; a
small stub of that interface is under `stub/` for compilation only.
