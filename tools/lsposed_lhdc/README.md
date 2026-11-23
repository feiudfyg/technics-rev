# LHDC LSPosed/Vector module

This is a minimal legacy-Xposed module for Vector/LSPosed that patches the
Bluetooth stack in `com.android.bluetooth`.

## What it does

- Loads only in `com.android.bluetooth`.
- Finds the base of `libbluetooth_jni.so` through `/proc/self/maps`.
- Patches `oplus_btif_lhdc_codec_is_supported` (VA `0x79d424` for the
  OnePlus Ace 5 / ColorOS 15 build) to `mov w0, #1; ret`.
- The patch is done through `/proc/self/mem`; it does not replace the library
  on disk and does not depend on a Magisk mount namespace.

Verified result after restarting Bluetooth:

```
oplus_btif_lhdc_codec_is_supported: platform: a2dp_lhdc_codec.supported = 1
init: initialized Source codec LHDC V5, idx 19
init: initialized Source codec LHDC V3, idx 18
```

The phone still needs the headset to advertise a valid LHDC A2DP SEP before
LHDC can be selected. The stock EAH-AZ100 still advertises LDAC.

## Build

Requires Android SDK build-tools, `android.jar`, and a debug keystore.

The module uses the legacy `IXposedHookLoadPackage` entry; a small stub of that
interface is under `stub/` for compilation only. `YukiHookAPI` is not used here
because the target is a native function rather than a Java method.
