<!-- SPDX-License-Identifier: AGPL-3.0-or-later -->
<!-- Copyright (C) 2026 feiudfyg -->

# LE Audio on OnePlus Ace 5 with EAH-AZ100

## Result

The OnePlus Ace 5 (PKG110, Android 15 / ColorOS 15) supports LE Audio in
hardware and in the Bluetooth stack. ColorOS gates the feature behind a
vendor interop whitelist and a disabled default policy. The gates can be
removed at runtime with the existing Vector/LSPosed module
`org.feiudfyg.az100hook`; no vendor partition or firmware modification is needed.

On 2026-12-09 the replacement EAH-AZ100 negotiated LE Audio and the phone
reported:

- `LE Audio sink device addr=... now available`
- `LE Audio source device addr=... now available`
- `BtDeviceInfo ... prof=22 ... isLeOutput=true ... codec=AUDIO_FORMAT_LC3`
- `dumpsys audio`: `ble_headset`, group 1, LC3 codec configuration

The user confirmed LC3 audio is audible. Later tests with the CSIP peer bond
confirmed stereo LC3 with two allocated CISes.

The app path was verified separately: tapping `LC3` in AZ100 Control sent the
control broadcast, the module set the policy and connected, and the phone
reported LC3/LE Audio active. The first transition briefly flapped while the
headset processed the PANA `LE_AUDIO=1` write, then settled. The CSIP group
showed the peer earbud `...AD:52` as a member after the main link came up.

## Hardware and stack evidence

- Controller `LE Read Local Supported Features`: `0xff01f9ff` + `0xbe`.
  Bits 28-31 are set: CIS central, CIS peripheral, ISO broadcaster, and
  synchronized receiver.
- `ro.bluetooth.leaudio_offload.supported=true`.
- The LE Audio HAL client contains ISO/LC3 configurations.
- `LE_AUDIO`, `CSIP`, `VCP`, `BAP`, `BASS`, and `TMAP` services are enabled.
- Vendor properties:
  - `persist.sys.oplus.bt.le_audio=true`
  - `persist.sys.oplus.bt.le_audio_over_spp=true`
  - `persist.sys.oplus.bt.le_audio_white_list_enable=true`
  - `persist.sys.oplus.bt.le_audio_enabled_by_default=false`
  - no dual-mode or bypass allowlist property is present.

When the headset has PANA `LE_AUDIO=1`, it advertises LE Audio service UUIDs:

```
184e  LE Audio
184f  Media Control
1850  Telephony Bearer
1844  Volume Control
184d  Common Audio
184e service data: 00ff0fff0f00
```

Classic SDP does not contain `184e`, so the phone does not learn the LE Audio
UUID from the classic connection.

## ColorOS gates

Decompiled sources are in `work/out_bt/sources` and `work/out_bt_ext`.

- `com.oplus.bluetooth.leaudio.OplusLeAudioRemoteDevice.handleOplusDevicePropertyChangedUuids`
  removes `LE_AUDIO` (`184e`), `BATTERY`, `COORDINATED_SET` (`1846`), and
  `VOLUME_CONTROL` (`1844`) unless the device matches the native interop
  feature `OplusLeAudioWhiteList`.
- `com.oplus.bluetooth.leaudio.OplusLeAudioPhonePolicyExt.oplusInitProfilePriorities`
  sets the LE Audio policy to 0 when `bluetooth.auto_connect_profiles.enabled`
  is false.
- `com.android.bluetooth.btservice.AdapterService.isLeAudioAllowed` uses a
  model-name allow list.
- `OplusLeAdapterService` stores per-device state in
  `le_aduio_status`/`Settings.Global`; `setLeAudioStatus(device, 1)` sends an
  HFP AT command.

## Runtime hook

Source: `tools/lsposed_lhdc/src/org/feiudfyg/az100hook/Az100Hook.java`.
The module keeps the existing LHDC property/interop behavior and adds LE Audio.

Hooks:

- `OplusLeAudioRemoteDevice.handleOplusDevicePropertyChangedUuids`: preserve
  the original UUID array when it contains `184e`.
- `AdapterService.getRemoteUuids`: append `184e`, `1844`, and `1846` while LE
  Audio is requested.
- `AdapterService.isLeAudioAllowed`: return `true` for the target.
- `OplusLeAdapterService.isLeAudioDevice`: return `true` for the target.
- `OplusLeAudioPhonePolicyExt.oplusInitProfilePriorities`: apply LE Audio
  after the vendor policy runs, but only while LE Audio is requested.

Runtime actions:

- Add `OplusLeAudioWhiteList` through `OplusBtInteropUtil`.
- `LeAudioService.setConnectionPolicy(100)` and `connect()`.
- Connect CSIP, VCP, and BAS with policy 100.
- Hook `AdapterService.createBond` for the peer earbud. The peer uses a
  passkey-confirmation pairing (`variant=3`); the module calls
  `BluetoothDevice.setPairingConfirmation(true)` so the pairing does not time
  out in the system dialog.
- After bonding, set custom metadata key 17 (`device_type=oplusEarBuds`) for
  both the main and peer addresses. Android Settings then shows one
  `Technics EAH-AZ100` entry, even when the headset is disconnected.
- On disable: set LE Audio and CSIP policy 0 for the main and peer devices,
  then restore A2DP/HFP policy 100 on the main address. Disabling only the
  main device leaves the peer streaming LC3 while the main is back on LDAC.

The module also handles a cleanup broadcast:

```
action: org.feiudfyg.az100control.FORGET_PEER
package: com.android.bluetooth
```

This removes bonded devices that match the headset name but are not the main
address. It is not needed in normal use; the peer bond is kept so CSIP can
bring up both earbuds immediately on the next LC3 switch.

## Control channel

The app sends an explicit broadcast to the Bluetooth process:

```
action: org.feiudfyg.az100control.LE_AUDIO
package: com.android.bluetooth
extra: enabled=true|false
extra: repair=true|false
```

The headset persists PANA `LE_AUDIO` (GET 89 / SET 90): `1` allows both
classic and LE Audio, while `0` is classic-only. Writing SET 90 is what clears
the headset pairing database; merely enabling or disabling LE Audio on the
phone while the headset stays in mode `1` does not. The app therefore keeps
the headset at `LE_AUDIO=1` and switches phone profiles without re-pairing.

`Az100Repository.setConnectionMode()`:

- Reads PANA GET 89 through SPP, or `GattPana.getPana()` over the Airoha RACE
  GATT service when SPP is unavailable. The GATT service is
  `5052494D-2DAB-0341-6972-6F6861424C45`, with TX
  `43484152-2DAB-3241-6972-6F6861424C45` and RX
  `43484152-2DAB-3141-6972-6F6861424C45`.
- Classic -> LC3 with GET 89 == 1: sends `enabled=true, repair=false`. No
  PANA SET 90, no bond removal, no system pairing dialog.
- Classic -> LC3 with GET 89 != 1: writes SET 90=1 once, waits 6 s, then sends
  `enabled=true, repair=true`. This is the one-time setup path for a headset
  still in classic-only mode.
- LC3 -> classic: writes only PANA `A2DP_OPTION` (17) through SPP or GATT,
  never SET 90=0, and sends `enabled=false, repair=false`. Both bonds stay
  intact.
- Closes any stale SPP socket before waiting for the new profile, then retries
  SPP reconnect until the link is back.

Manual test commands while the headset is already in mode `1`:

```
adb shell am broadcast -a org.feiudfyg.az100control.LE_AUDIO \
  -p com.android.bluetooth --ez enabled true --ez repair false
adb shell am broadcast -a org.feiudfyg.az100control.LE_AUDIO \
  -p com.android.bluetooth --ez enabled false --ez repair false
```

The `repair=true` path automates the official pairing reset only when PANA
mode has to change:

1. Remove the main and peer bonds (`AD:61` and `AD:52`).
2. Wait for the headset to advertise again.
3. Create a fresh bond for the main address using LE when entering LC3, or
   BR/EDR when returning to classic.
4. Auto-confirm the passkey-confirmation dialog for the target device.
5. Apply LE Audio (and let CSIP create/confirm the peer bond), or restore
   A2DP/HFP and BATTERY policy.

The module accepts the peer bond even when its name is not cached yet: its
`AdapterService.createBond` hook checks whether the new address shares the
main address prefix (first 15 characters) while LE Audio or repair is active.

Hardware verification:

- 2026-12-09: the earlier `repair=true` flow verified both directions,
  auto-paired the peer, produced stereo LC3 with two CISes, and restored
  A2DP/HFP plus system battery.
- 2026-12-11: with headset PANA GET 89 still `1` in classic LDAC mode, the
  phone-side `repair=false` broadcasts switched LDAC -> LC3 -> LDAC repeatedly
  without removing either bond or showing a pairing dialog. A missing peer
  bond is created once by CSIP and auto-confirmed; subsequent switches reuse
  both bonds.
- 2026-12-15: updated app/module test on EAH-AZ100 `AD:61` / peer `AD:52`.
  Tap LC3 read GET 89=1 and logged `no PANA change or repair`; the module
  captured the uncached peer `AD:52` in `createBond`, auto-confirmed it, and
  stereo LC3 came up. Tap LDAC wrote `A2DP_OPTION` only, restored classic
  A2DP, and SPP reconnected automatically. Both bonds remained present.

## App-side switch state machine

`setConnectionMode` checks actual Bluetooth profile state instead of fixed
delays: it ignores a redundant LC3 request, waits up to 60 s for the audio
profile to come up, and retries SPP reconnection.

- Classic to LC3: read GET 89; use `repair=false` if the headset is already in
  mode `1`, otherwise write SET 90=1 and use `repair=true`. Wait for
  `BluetoothLeAudio` to report the main device connected, then reopen SPP.
- LC3 to classic: send `A2DP_OPTION` only, send `enabled=false, repair=false`,
  wait for A2DP, then reopen SPP.
- If SPP is not back yet, the app shows Connect; no extra pairing step is
  required.
- The module repairs the discovered `EAH-AZ100` address instead of relying
  only on the hard-coded test unit address.

The earlier `repair=true` tests on 2026-12-09/11 also confirmed automatic SPP
reconnection and both-ears stereo after re-pairing. The 2026-12-15 change
removes that per-switch re-pairing from normal use.

## Build and install

```
powershell -NoProfile -ExecutionPolicy Bypass -File work/build_lhdc_interop.ps1
adb install -r work/AZ100Hook.apk
adb shell svc bluetooth disable
adb shell svc bluetooth enable
```

The module must be enabled in Vector/LSPosed. Its package is
`org.feiudfyg.az100hook` (label `AZ100 Hook`). If Vector reports a stale APK
path after reinstall, update only that module's `apk_path` in
`/data/adb/lspd/config/modules_config.db`.

## Behavior and caveats

- LE Audio and classic A2DP/HFP are mutually exclusive for this headset. SPP
  is normally unavailable while the link is being rebuilt. After the new LC3
  or classic bond settles, SPP can reconnect; the app now retries it
  automatically. The RACE GATT service remains the fallback for the
  `LE_AUDIO=0` command when SPP is absent.
- Android's system battery percentage in classic mode comes from HFP, not from
  the Bluetooth BAS profile: the AZ100 does not advertise the Battery UUID in
  classic mode, and `BatteryService` logs `Remote does not have Battery UUID`.
  Disabling LE Audio/CSIP also drops the BATTERY profile policy to 0. The
  module now restores BATTERY policy to 100 and explicitly connects HFP after
  a classic repair. System Bluetooth settings showed "In use, battery: 100%".
- In LC3 mode the AZ100 does advertise Battery Service (`180F`). Restoring the
  BATTERY policy is enough for `BatteryService` to connect to both `AD:61` and
  `AD:52`; system Bluetooth settings then showed `LC3` plus
  "In use, battery: 100%". This was verified on 2026-12-10. The earlier missing
  LC3 battery was caused by the module leaving BATTERY policy at 0, not by a
  headset limitation.
- The phone's second LE address for the peer earbud is
  `BC:3E:0B:35:AD:52` (main address `...AD:61`). LE Audio TWS needs both
  bonds: without the peer, LC3 plays in one ear only. With CSIP and the peer
  bond, `dumpsys audio` reported two allocated CISes and Settings merged the
  pair into one entry.
- The first peer pairing needs the headset to be in LE Audio mode. The module
  auto-confirms the passkey-confirmation request so the 30-second dialog does
  not time out. This auto-confirmation is limited to the `EAH-AZ100` target
  and its same-prefix peer address; remove that hook if interactive pairing is
  preferred.
- Normal LC3/classic switching keeps headset PANA `LE_AUDIO=1` and reuses the
  existing bonds. Re-pairing is only needed when SET 90 changes the headset
  mode, such as the first setup from classic-only mode; the app's one-time
  repair path automates that case.
- The native stack logged `LE Audio device is not in Whitelist` during one
  connection attempt even though the link came up. The vendor interop match
  itself returned 1. Treat this as a diagnostic, not a failure.
- No firmware was flashed in this work. The headset is on stock 1.040.
- `persist.sys.oplus.bt.le_audio=true` is already set by the vendor; the
  missing piece is the per-device UUID/policy gate, not the global property.

## Related files

- `tools/lsposed_lhdc/src/org/feiudfyg/az100hook/Az100Hook.java`
- `tools/lsposed_lhdc/stub/de/robv/android/xposed/`
- `android/app/src/main/java/org/feiudfyg/az100control/Az100Repository.kt`
- `docs/lhdc-phone-hook.md`
- `docs/a2dp-lhdc-analysis.md`
