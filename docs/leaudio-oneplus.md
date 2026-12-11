# LE Audio on OnePlus Ace 5 with EAH-AZ100

## Result

The OnePlus Ace 5 (PKG110, Android 15 / ColorOS 15) supports LE Audio in
hardware and in the Bluetooth stack. ColorOS gates the feature behind a
vendor interop whitelist and a disabled default policy. The gates can be
removed at runtime with the existing Vector/LSPosed module
`dev.local.lhdchook`; no vendor partition or firmware modification is needed.

On 2026-12-09 the headset negotiated LE Audio and the phone reported:

- `LE Audio sink device addr=... now available`
- `LE Audio source device addr=... now available`
- `BtDeviceInfo ... prof=22 ... isLeOutput=true ... codec=AUDIO_FORMAT_LC3`
- `dumpsys audio`: `ble_headset`, group 1, LC3 codec configuration

The user was not able to listen during the test, so audible stereo output has
not been confirmed yet. The SIP/audio link itself is active.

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

Source: `tools/lsposed_lhdc/src/dev/local/lhdchook/LhdcHook.java`.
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
action: dev.local.az100control.FORGET_PEER
package: com.android.bluetooth
```

This removes bonded devices that match the headset name but are not the main
address. It is not needed in normal use; the peer bond is kept so CSIP can
bring up both earbuds immediately on the next LC3 switch.

## Control channel

The app sends an explicit broadcast to the Bluetooth process:

```
action: dev.local.az100control.LE_AUDIO
package: com.android.bluetooth
extra: enabled=true|false
extra: repair=true|false
```

`Az100Repository.setConnectionMode()` writes PANA `LE_AUDIO` first, waits for
the headset to restart its audio mode, and then sends the broadcast with
`repair=true`. For classic modes it writes `LE_AUDIO=0` and `A2DP_OPTION`,
then sends `enabled=false, repair=true`; the writes are best-effort because
the headset may drop SPP during the switch. The module registers the receiver
after the Bluetooth application context exists.

Manual test commands:

```
adb shell am broadcast -a dev.local.az100control.LE_AUDIO \
  -p com.android.bluetooth --ez enabled true --ez repair true
adb shell am broadcast -a dev.local.az100control.LE_AUDIO \
  -p com.android.bluetooth --ez enabled false --ez repair true
```

The Technics headset clears its pairing database when entering or leaving
LC3/LE Audio. This is why the official app tells the user to delete the old
Android pairing and pair again. The module now automates exactly that manual
sequence when `repair=true`:

1. Remove the main and peer bonds (`AD:61` and `AD:52`).
2. Wait for the headset to reboot and advertise again.
3. Create a fresh bond for the main address (`AD:61`) using the LE transport
   when entering LC3, or BR/EDR when returning to classic.
4. Auto-confirm the passkey-confirmation dialog for the target device.
5. Apply LE Audio (and let CSIP create the peer bond), or restore A2DP/HFP.

`Az100Repository.leaveLeAudioMode()` uses SPP when it is still connected and
falls back to the Airoha RACE GATT service when SPP is unavailable in LE Audio.
The GATT service is `5052494D-2DAB-0341-6972-6F6861424C45`, with TX
`43484152-2DAB-3241-6972-6F6861424C45` and RX
`43484152-2DAB-3141-6972-6F6861424C45`.

Hardware verification on 2026-12-09:

- LC3 -> LDAC: GATT PANA `LE_AUDIO=0` completed; old bonds removed; main bond
  re-created and auto-confirmed; A2DP came back at LDAC 96 kHz/32-bit.
- LDAC -> LC3: old bonds removed; main and peer bonds re-created; both earbuds
  came up as one CSIP group with stereo LC3.
- The app's SPP link is gone while LC3 is active. The UI now shows
  `LE Audio (LC3)` and tells the user to pick LDAC/AAC/SBC to return; the
  classic buttons still work through the GATT PANA fallback.

## App-side switch state machine

The app no longer relies on fixed delays. `setConnectionMode` checks the
actual LE Audio/A2DP profile state, ignores a redundant LC3 request, and waits
for the audio profile to come up before reporting success.

- Classic to LC3: write PANA `LE_AUDIO=1`, send the repair broadcast, wait up
  to 60 s for `BluetoothLeAudio` to report the main device connected, then try
  to reopen SPP. This handles the headset's pairing reset without requiring a
  second tap.
- LC3 to classic: send PANA `A2DP_OPTION` and `LE_AUDIO=0` in one RACE GATT
  session, send the classic repair broadcast, wait for A2DP, then reopen SPP.
  A missing final GATT write callback is tolerated if the headset has already
  left LE Audio.
- If SPP is not back yet, the app keeps the LC3 state and offers Connect
  instead of pretending the switch failed.
- The module now repairs the discovered `EAH-AZ100` address instead of relying
  only on the hard-coded test unit address.

2026-12-11 hardware result on the OnePlus Ace 5: LC3 -> LDAC and LDAC -> LC3
both completed with automatic SPP reconnection; no manual pairing or Connect
tap was needed. The temporary SPP loss during re-pairing is expected.

## Build and install

```
powershell -NoProfile -ExecutionPolicy Bypass -File work/build_lhdc_interop.ps1
adb install -r work/LHDCHook_interop.apk
adb shell svc bluetooth disable
adb shell svc bluetooth enable
```

The module must be enabled in Vector/LSPosed. The APK is the same package as
the earlier LHDC hook, so Vector keeps the module entry. If Vector reports a
stale APK path after reinstall, update only that module's `apk_path` in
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
  a classic repair. Verified in system Bluetooth settings:
  `使用中，电量：100%`.
- In LC3 mode the AZ100 does advertise Battery Service (`180F`). Restoring the
  BATTERY policy is enough for `BatteryService` to connect to both `AD:61` and
  `AD:52`; system Bluetooth settings then shows `LC3` plus
  `使用中，电量：100%`. This was verified on 2026-12-10. The earlier missing
  LC3 battery was caused by the module leaving BATTERY policy at 0, not by a
  headset limitation.
- The phone's second LE address for the peer earbud is
  `BC:3E:0B:35:AD:52` (main address `...AD:61`). LE Audio TWS needs both
  bonds: without the peer, LC3 plays in one ear only. With CSIP and the peer
  bond, `dumpsys audio` reported two allocated CISes and Settings merged the
  pair into one entry.
- The first peer pairing needs the headset to be in LE Audio mode. The module
  auto-confirms the passkey-confirmation request so the 30-second dialog does
  not time out. This auto-confirmation is limited to devices named
  `EAH-AZ100`; remove that hook if interactive pairing is preferred.
- The app switches modes by writing PANA first, then sending the repair
  broadcast. Re-pairing is required on every switch because the headset clears
  its pairing info. If an old peer entry remains, it is removed by the repair
  path before pairing.
- The native stack logged `LE Audio device is not in Whitelist` during one
  connection attempt even though the link came up. The vendor interop match
  itself returned 1. Treat this as a diagnostic, not a failure.
- No firmware was flashed in this work. The headset is on stock 1.040.
- `persist.sys.oplus.bt.le_audio=true` is already set by the vendor; the
  missing piece is the per-device UUID/policy gate, not the global property.

## Related files

- `tools/lsposed_lhdc/src/dev/local/lhdchook/LhdcHook.java`
- `tools/lsposed_lhdc/stub/de/robv/android/xposed/`
- `android/app/src/main/java/dev/local/az100control/Az100Repository.kt`
- `docs/lhdc-phone-hook.md`
- `docs/a2dp-lhdc-analysis.md`
