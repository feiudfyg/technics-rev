// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 feiudfyg

package org.feiudfyg.az100hook;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothProfile;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.ParcelUuid;
import android.util.Log;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage.LoadPackageParam;

/**
 * Enables LHDC and LE Audio on OnePlus/ColorOS by using the vendor interop
 * database and the public Bluetooth service objects. Both features are
 * implemented in Java so the module does not depend on a native library.
 */
public final class Az100Hook implements IXposedHookLoadPackage {
    private static final String TAG = "Az100Hook";
    private static final String BLUETOOTH = "com.android.bluetooth";
    private static final String ADDRESS = "BC:3E:0B:35:AD:61";
    private static final String LEGACY_ADDRESS = "BC:3E:0B:20:46:3C";
    private static final String TARGET_NAME = "EAH-AZ100";
    private static final String LHDC_FEATURE = "OplusA2dpEnableLhdcV3Codec";
    private static final String LEA_FEATURE = "OplusLeAudioWhiteList";
    private static final String ACTION_LE_AUDIO = "org.feiudfyg.az100control.LE_AUDIO";
    private static final String ACTION_FORGET_PEER = "org.feiudfyg.az100control.FORGET_PEER";
    private static final String EXTRA_ENABLED = "enabled";
    private static final String EXTRA_REPAIR = "repair";
    private static final int ADDRESS_TYPE = 6;
    private static final UUID LE_AUDIO_UUID =
            UUID.fromString("0000184e-0000-1000-8000-00805f9b34fb");
    private static final UUID VOLUME_CONTROL_UUID =
            UUID.fromString("00001844-0000-1000-8000-00805f9b34fb");
    private static final UUID COORDINATED_SET_UUID =
            UUID.fromString("00001846-0000-1000-8000-00805f9b34fb");

    private static volatile long sLastLeaAttempt;
    private static volatile String sLastLeaLog;
    private static volatile boolean sLeAudioRequested;
    private static volatile boolean sReceiverRegistered;
    private static volatile String sPeerAddress;
    private static volatile String sMainAddress = ADDRESS;
    private static volatile boolean sRepairing;
    private static final Set<String> sMetadataMarked = new java.util.HashSet<>();
    private static final Set<String> sRepairAddresses = new java.util.HashSet<>();

    public Az100Hook() {
    }

    @Override
    public void handleLoadPackage(LoadPackageParam lpparam) {
        Log.i(TAG, "handleLoadPackage: " + lpparam.packageName + "/" + lpparam.processName);
        if (!BLUETOOTH.equals(lpparam.packageName)) return;
        setProp("vendor.bluetooth.lhdc_codec.supported", "true");
        final ClassLoader targetLoader = lpparam.classLoader;
        hookLeAudio(targetLoader);
        Thread worker = new Thread(new Runnable() {
            @Override
            public void run() {
                runWorker(targetLoader);
            }
        }, "Az100Hook");
        worker.setDaemon(true);
        worker.start();
    }

    private static void runWorker(ClassLoader cl) {
        for (int i = 0; i < 600; i++) {
            try {
                if (!sReceiverRegistered) {
                    registerControlReceiver(cl);
                }
                BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
                if (adapter != null && adapter.isEnabled()) {
                    BluetoothDevice device = findTargetDevice(adapter);
                    if (device != null) {
                        sMainAddress = device.getAddress();
                        applyLhdc(device, cl);
                        markEarbudMetadata(cl, device);
                        if (sRepairing) {
                            confirmTargetBonds();
                        } else if (sLeAudioRequested) {
                            ParcelUuid[] uuids = getRemoteUuids(cl, device);
                            if (containsLeAudio(uuids)) {
                                applyLeAudio(device, cl);
                            }
                            confirmPeerBond();
                        }
                    }
                }
            } catch (Throwable t) {
                Log.w(TAG, "worker: " + t);
            }
            try {
                Thread.sleep(3000);
            } catch (InterruptedException ignored) {
                return;
            }
        }
    }

    private static void hookLeAudio(ClassLoader cl) {
        hookUuidPreserve(cl);
        hookRemoteUuids(cl);
        hookMethod(cl, "com.oplus.bluetooth.leaudio.OplusLeAudioPhonePolicyExt",
                "oplusInitProfilePriorities",
                new Class<?>[]{boolean.class, BluetoothDevice.class, ParcelUuid[].class},
                new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (!sLeAudioRequested) return;
                        BluetoothDevice device = (BluetoothDevice) param.args[1];
                        ParcelUuid[] uuids = (ParcelUuid[]) param.args[2];
                        if (isTarget(device) && containsLeAudio(uuids)) {
                            applyLeAudioLater(device, cl);
                        }
                    }
                });
        hookMethod(cl, "com.android.bluetooth.btservice.AdapterService",
                "isLeAudioAllowed", new Class<?>[]{BluetoothDevice.class},
                new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (isTarget((BluetoothDevice) param.args[0])) {
                            param.setResult(Boolean.TRUE);
                        }
                    }
                });
        hookMethod(cl, "com.android.bluetooth.btservice.OplusLeAdapterService",
                "isLeAudioDevice", new Class<?>[]{String.class},
                new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        Object arg = param.args[0];
                        if (arg instanceof String
                                && (((String) arg).equalsIgnoreCase(ADDRESS)
                                || ((String) arg).equalsIgnoreCase(LEGACY_ADDRESS))) {
                            param.setResult(Boolean.TRUE);
                        }
                    }
                });
        try {
            Class<?> oobData = Class.forName("android.bluetooth.OobData", false, cl);
            hookMethod(cl, "com.android.bluetooth.btservice.AdapterService", "createBond",
                    new Class<?>[]{BluetoothDevice.class, int.class, oobData, oobData, String.class},
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            BluetoothDevice device = (BluetoothDevice) param.args[0];
                            if (device == null) return;
                            String address = device.getAddress();
                            if (address == null) return;
                            boolean main = isMainAddress(address);
                            if (!main && !isTarget(device) && !isPeerRelated(address)) return;
                            if (main) {
                                if (sRepairing) sRepairAddresses.add(address);
                                return;
                            }
                            sPeerAddress = address;
                            Log.i(TAG, "peer bond requested: " + address);
                        }
                    });
        } catch (Throwable t) {
            Log.w(TAG, "createBond hook: " + t);
        }
    }

    private static void registerControlReceiver(final ClassLoader cl) {
        try {
            Class<?> activityThread = Class.forName("android.app.ActivityThread", false, cl);
            Context context = (Context) activityThread.getMethod("currentApplication").invoke(null);
            if (context == null) {
                Log.w(TAG, "no application context for control receiver");
                return;
            }
            IntentFilter filter = new IntentFilter(ACTION_LE_AUDIO);
            filter.addAction(ACTION_FORGET_PEER);
            context.registerReceiver(new BroadcastReceiver() {
                @Override
                public void onReceive(Context ctx, Intent intent) {
                    if (ACTION_FORGET_PEER.equals(intent.getAction())) {
                        forgetPeerBonds();
                        return;
                    }
                    boolean enabled = intent.getBooleanExtra(EXTRA_ENABLED, false);
                    boolean repair = intent.getBooleanExtra(EXTRA_REPAIR, false);
                    Log.i(TAG, "control LE Audio enabled=" + enabled
                            + " repair=" + repair);
                    if (repair) {
                        startRepair(cl, enabled);
                        return;
                    }
                    sLeAudioRequested = enabled;
                    if (!enabled) {
                        disableLeAudio(cl);
                    } else {
                        BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
                        BluetoothDevice device = adapter == null
                                ? null : findTargetDevice(adapter);
                        if (device != null) applyLeAudioLater(device, cl);
                    }
                }
            }, filter, Context.RECEIVER_EXPORTED);
            sReceiverRegistered = true;
            Log.i(TAG, "control receiver registered");
        } catch (Throwable t) {
            Log.w(TAG, "control receiver failed: " + t);
        }
    }

    private static synchronized void disableLeAudio(ClassLoader cl) {
        BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
        BluetoothDevice main = adapter == null ? null : findTargetDevice(adapter);
        if (main == null) return;
        try {
            Object leAudioService = callStatic(cl,
                    "com.android.bluetooth.le_audio.LeAudioService", "getLeAudioService");
            Object csipService = callStatic(cl,
                    "com.android.bluetooth.csip.CsipSetCoordinatorService",
                    "getCsipSetCoordinatorService");
            Set<BluetoothDevice> bonded = adapter.getBondedDevices();
            for (BluetoothDevice device : bonded) {
                if (!isTargetOrPeer(device)) continue;
                if (leAudioService != null) {
                    call(leAudioService, "setConnectionPolicy", device, 0);
                }
                if (csipService != null) {
                    call(csipService, "setConnectionPolicy", device, 0);
                }
                setProfilePolicy(cl, "com.android.bluetooth.bas.BatteryService",
                        "getBatteryService", device, 100);
            }
            restoreProfile(cl, "com.android.bluetooth.a2dp.A2dpService",
                    "getA2dpService", main);
            restoreProfile(cl, "com.android.bluetooth.hfp.HeadsetService",
                    "getHeadsetService", main);
            sLastLeaLog = null;
            Log.i(TAG, "LE Audio disabled; classic profiles restored");
        } catch (Throwable t) {
            Log.w(TAG, "disable LE Audio: " + t);
        }
    }

    private static void startRepair(final ClassLoader cl, final boolean leAudio) {
        sLeAudioRequested = leAudio;
        sRepairing = true;
        sPeerAddress = null;
        sRepairAddresses.clear();
        BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
        BluetoothDevice existing = adapter == null ? null : findTargetDevice(adapter);
        final String mainAddress = existing == null ? ADDRESS : existing.getAddress();
        sMainAddress = mainAddress;
        sRepairAddresses.add(mainAddress);
        sRepairAddresses.add(LEGACY_ADDRESS);
        sMetadataMarked.clear();
        if (!leAudio) disableLeAudio(cl);
        forgetAllBonds();
        Log.i(TAG, "repair started, leAudio=" + leAudio + " main=" + mainAddress);
        Thread thread = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    Thread.sleep(2500);
                    BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
                    if (adapter == null) return;
                    BluetoothDevice main = adapter.getRemoteDevice(mainAddress);
                    for (int i = 0; i < 40 && sRepairing; i++) {
                        int state = main.getBondState();
                        if (state == BluetoothDevice.BOND_BONDED) break;
                        if (state == BluetoothDevice.BOND_NONE) {
                            try {
                                Method create = BluetoothDevice.class.getDeclaredMethod(
                                        "createBond", int.class);
                                create.setAccessible(true);
                                Object result = create.invoke(main, leAudio ? 2 : 1);
                                Log.i(TAG, "repair createBond for " + mainAddress
                                        + " transport=" + (leAudio ? "LE" : "BREDR")
                                        + " -> " + result);
                            } catch (Throwable t) {
                                Log.w(TAG, "repair createBond: " + t);
                            }
                        }
                        confirmTargetBonds();
                        Thread.sleep(2000);
                    }
                    Thread.sleep(3000);
                    BluetoothDevice device = findTargetDevice(adapter);
                    if (leAudio) {
                        if (device != null) applyLeAudio(device, cl);
                    } else if (device != null) {
                        restoreProfile(cl, "com.android.bluetooth.a2dp.A2dpService",
                                "getA2dpService", device);
                        restoreProfile(cl, "com.android.bluetooth.hfp.HeadsetService",
                                "getHeadsetService", device);
                        setProfilePolicy(cl, "com.android.bluetooth.bas.BatteryService",
                                "getBatteryService", device, 100);
                    }
                    Log.i(TAG, "repair loop finished, bond="
                            + (device == null ? "none" : device.getBondState()));
                } catch (Throwable t) {
                    Log.w(TAG, "repair failed: " + t);
                } finally {
                    sRepairing = false;
                }
            }
        }, "LhdcRepair");
        thread.setDaemon(true);
        thread.start();
    }

    private static void forgetAllBonds() {
        BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
        Set<BluetoothDevice> bonded = adapter == null ? null : adapter.getBondedDevices();
        if (bonded == null) return;
        for (BluetoothDevice device : bonded) {
            if (!isTarget(device)) continue;
            try {
                Method remove = BluetoothDevice.class.getDeclaredMethod("removeBond");
                remove.setAccessible(true);
                Object result = remove.invoke(device);
                Log.i(TAG, "repair removeBond " + device.getAddress() + " -> " + result);
            } catch (Throwable t) {
                Log.w(TAG, "repair removeBond " + device.getAddress() + ": " + t);
            }
        }
    }

    private static void restoreProfile(ClassLoader cl, String className, String getter,
                                       BluetoothDevice device) {
        try {
            Object service = callStatic(cl, className, getter);
            if (service == null) return;
            Object policy = call(service, "getConnectionPolicy", device);
            if (!Integer.valueOf(100).equals(policy)) {
                call(service, "setConnectionPolicy", device, 100);
            }
            Object state = call(service, "getConnectionState", device);
            if (Integer.valueOf(BluetoothProfile.STATE_DISCONNECTED).equals(state)) {
                call(service, "connect", device);
            }
        } catch (Throwable t) {
            Log.w(TAG, "restore " + className + ": " + t);
        }
    }

    private static synchronized void forgetPeerBonds() {
        BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
        Set<BluetoothDevice> bonded = adapter == null ? null : adapter.getBondedDevices();
        if (bonded == null) return;
        for (BluetoothDevice device : bonded) {
            if (!isTarget(device)) continue;
            String address = device.getAddress();
            if (ADDRESS.equalsIgnoreCase(address) || LEGACY_ADDRESS.equalsIgnoreCase(address)) {
                continue;
            }
            try {
                Method method = BluetoothDevice.class.getDeclaredMethod("removeBond");
                method.setAccessible(true);
                Object result = method.invoke(device);
                Log.i(TAG, "forget peer " + address + " -> " + result);
            } catch (Throwable t) {
                Log.w(TAG, "forget peer " + address + ": " + t);
            }
        }
    }

    private static void markEarbudMetadata(ClassLoader cl, BluetoothDevice main) {
        try {
            BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
            Set<BluetoothDevice> bonded = adapter == null ? null : adapter.getBondedDevices();
            if (bonded == null) return;
            Object service = callStatic(cl, "com.android.bluetooth.btservice.AdapterService",
                    "getAdapterService");
            if (service == null) return;
            byte[] type = "oplusEarBuds".getBytes();
            for (BluetoothDevice device : bonded) {
                if (!isTargetOrPeer(device)) continue;
                String address = device.getAddress();
                if (!sMetadataMarked.add(address)) continue;
                try {
                    Method method = service.getClass().getDeclaredMethod(
                            "setMetadata", BluetoothDevice.class, int.class, byte[].class);
                    method.setAccessible(true);
                    method.invoke(service, device, 17, type);
                    Log.i(TAG, "set device_type=oplusEarBuds for " + address);
                } catch (Throwable t) {
                    sMetadataMarked.remove(address);
                    Log.w(TAG, "set metadata " + address + ": " + t);
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "mark metadata: " + t);
        }
    }

    private static void confirmPeerBond() {
        confirmTargetBonds();
    }

    private static void confirmTargetBonds() {
        BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
        if (adapter == null) return;
        Set<String> addresses = new java.util.HashSet<>(sRepairAddresses);
        if (sPeerAddress != null) addresses.add(sPeerAddress);
        for (String address : addresses) {
            try {
                BluetoothDevice device = adapter.getRemoteDevice(address);
                if (device.getBondState() != BluetoothDevice.BOND_BONDING) continue;
                Method method = BluetoothDevice.class.getDeclaredMethod(
                        "setPairingConfirmation", boolean.class);
                method.setAccessible(true);
                Object result = method.invoke(device, true);
                Log.i(TAG, "auto-confirm pairing " + address + " -> " + result);
            } catch (Throwable t) {
                Log.w(TAG, "confirm bond " + address + ": " + t);
            }
        }
    }

    private static void hookUuidPreserve(ClassLoader cl) {
        hookMethod(cl, "com.oplus.bluetooth.leaudio.OplusLeAudioRemoteDevice",
                "handleOplusDevicePropertyChangedUuids",
                new Class<?>[]{ParcelUuid[].class, BluetoothDevice.class},
                new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        ParcelUuid[] input = (ParcelUuid[]) param.args[0];
                        BluetoothDevice device = (BluetoothDevice) param.args[1];
                        if (!isTarget(device)) return;
                        boolean had = containsLeAudio(input);
                        Log.i(TAG, "UUID update for " + device.getAddress()
                                + " hasLeAudio=" + had
                                + " result=" + uuidsToString((ParcelUuid[]) param.getResult()));
                        if (had) {
                            param.setResult(input);
                            if (sLeAudioRequested) applyLeAudioLater(device, cl);
                        }
                    }
                });
    }

    private static void hookRemoteUuids(ClassLoader cl) {
        hookMethod(cl, "com.android.bluetooth.btservice.AdapterService",
                "getRemoteUuids", new Class<?>[]{BluetoothDevice.class},
                new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        BluetoothDevice device = (BluetoothDevice) param.args[0];
                        if (!isTarget(device) || !sLeAudioRequested) return;
                        ParcelUuid[] result = (ParcelUuid[]) param.getResult();
                        param.setResult(addUuids(result,
                                LE_AUDIO_UUID, VOLUME_CONTROL_UUID, COORDINATED_SET_UUID));
                    }
                });
    }

    private static ParcelUuid[] addUuids(ParcelUuid[] original, UUID... wanted) {
        List<ParcelUuid> list = new ArrayList<>();
        if (original != null) {
            for (ParcelUuid uuid : original) {
                if (uuid != null) list.add(uuid);
            }
        }
        for (UUID uuid : wanted) {
            boolean found = false;
            for (ParcelUuid existing : list) {
                if (uuid.equals(existing.getUuid())) {
                    found = true;
                    break;
                }
            }
            if (!found) list.add(new ParcelUuid(uuid));
        }
        return list.toArray(new ParcelUuid[0]);
    }

    private static void hookMethod(ClassLoader cl, String className, String methodName,
                                   Class<?>[] parameterTypes, XC_MethodHook callback) {
        try {
            Class<?> cls = XposedHelpers.findClass(className, cl);
            XposedHelpers.findAndHookMethod(cls, methodName, append(parameterTypes, callback));
            Log.i(TAG, "hooked " + className + "." + methodName);
        } catch (Throwable t) {
            Log.w(TAG, "hook failed " + className + "." + methodName + ": " + t);
        }
    }

    private static Object[] append(Class<?>[] types, Object last) {
        Object[] out = new Object[types.length + 1];
        System.arraycopy(types, 0, out, 0, types.length);
        out[types.length] = last;
        return out;
    }

    private static void applyLeAudioLater(final BluetoothDevice device, final ClassLoader cl) {
        Thread thread = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    Thread.sleep(500);
                    applyLeAudio(device, cl);
                } catch (Throwable t) {
                    Log.w(TAG, "le audio apply: " + t);
                }
            }
        }, "LeAudioApply");
        thread.setDaemon(true);
        thread.start();
    }

    private static synchronized void applyLeAudio(BluetoothDevice device, ClassLoader cl) {
        if (!sLeAudioRequested || !isTarget(device)) return;
        long now = System.currentTimeMillis();
        ParcelUuid[] uuids = getRemoteUuids(cl, device);
        if (!containsLeAudio(uuids)) return;
        if (now - sLastLeaAttempt < 5000) return;
        sLastLeaAttempt = now;
        Log.i(TAG, "apply LE Audio to " + device.getAddress() + " uuids=" + uuidsToString(uuids));
        try {
            addInterop(device, cl, LEA_FEATURE);
            setLeAudioStatus(cl, device, 1);
            Object leAudioService = callStatic(cl,
                    "com.android.bluetooth.le_audio.LeAudioService", "getLeAudioService");
            if (leAudioService == null) {
                Log.w(TAG, "LeAudioService is null");
                return;
            }
            Object policy = call(leAudioService, "getConnectionPolicy", device);
            Object state = call(leAudioService, "getConnectionState", device);
            String line = "LEA policy=" + policy + " state=" + state;
            if (!line.equals(sLastLeaLog)) {
                Log.i(TAG, line);
                sLastLeaLog = line;
            }
            if (!Integer.valueOf(100).equals(policy)) {
                Log.i(TAG, "setConnectionPolicy(100) -> "
                        + call(leAudioService, "setConnectionPolicy", device, 100));
            } else if (Integer.valueOf(BluetoothProfile.STATE_DISCONNECTED).equals(state)) {
                Log.i(TAG, "connect -> " + call(leAudioService, "connect", device));
            }
            connectProfile(cl, "com.android.bluetooth.csip.CsipSetCoordinatorService",
                    "getCsipSetCoordinatorService", device);
            connectProfile(cl, "com.android.bluetooth.vc.VolumeControlService",
                    "getVolumeControlService", device);
            connectProfile(cl, "com.android.bluetooth.bas.BatteryService",
                    "getBatteryService", device);
        } catch (Throwable t) {
            Log.w(TAG, "LE Audio enable failed: " + t);
        }
    }

    private static void applyLhdc(BluetoothDevice device, ClassLoader cl) {
        try {
            addInterop(device, cl, LHDC_FEATURE);
        } catch (Throwable t) {
            Log.w(TAG, "LHDC interop: " + t);
        }
    }

    private static void setLeAudioStatus(ClassLoader cl, BluetoothDevice device, int status) {
        try {
            Object adapterService = callStatic(cl,
                    "com.android.bluetooth.btservice.AdapterService", "getAdapterService");
            if (adapterService != null) {
                call(adapterService, "setLeAudioStatus", device, status);
            }
        } catch (Throwable t) {
            Log.w(TAG, "setLeAudioStatus: " + t);
        }
    }

    private static void connectProfile(ClassLoader cl, String className, String getter,
                                       BluetoothDevice device) {
        try {
            Object service = callStatic(cl, className, getter);
            if (service == null) return;
            Object policy = call(service, "getConnectionPolicy", device);
            if (!Integer.valueOf(100).equals(policy)) {
                call(service, "setConnectionPolicy", device, 100);
            }
            Object state = call(service, "getConnectionState", device);
            if (Integer.valueOf(BluetoothProfile.STATE_DISCONNECTED).equals(state)) {
                call(service, "connect", device);
            }
        } catch (Throwable t) {
            Log.w(TAG, "profile " + className + ": " + t);
        }
    }

    private static void setProfilePolicy(ClassLoader cl, String className, String getter,
                                         BluetoothDevice device, int policyValue) {
        try {
            Object service = callStatic(cl, className, getter);
            if (service == null) return;
            Object policy = call(service, "getConnectionPolicy", device);
            if (!Integer.valueOf(policyValue).equals(policy)) {
                call(service, "setConnectionPolicy", device, policyValue);
            }
        } catch (Throwable t) {
            Log.w(TAG, "profile policy " + className + ": " + t);
        }
    }

    private static void disconnectProfile(ClassLoader cl, String className, String getter,
                                          BluetoothDevice device) {
        try {
            Object service = callStatic(cl, className, getter);
            if (service == null) return;
            Object policy = call(service, "getConnectionPolicy", device);
            if (!Integer.valueOf(0).equals(policy)) {
                call(service, "setConnectionPolicy", device, 0);
            }
        } catch (Throwable t) {
            Log.w(TAG, "profile off " + className + ": " + t);
        }
    }

    private static void addInterop(BluetoothDevice device, ClassLoader cl, String feature)
            throws Exception {
        Class<?> interopImpl = Class.forName(
                "com.oplus.bluetooth.feature.interop.OplusBtInteropUtil", true, cl);
        Object interop = interopImpl.getMethod("getInstance").invoke(null);
        if (interop == null) return;
        Method match = interopImpl.getMethod("interopDatabaseMatch",
                String.class, BluetoothDevice.class);
        Method add = interopImpl.getMethod("interopDatabaseAdd",
                BluetoothDevice.class, String.class, int.class);
        Method addByName = null;
        try {
            addByName = interopImpl.getMethod("interopDatabaseAddByName",
                    BluetoothDevice.class, String.class);
        } catch (NoSuchMethodException ignored) {
        }
        Object before = match.invoke(interop, feature, device);
        if (!Boolean.TRUE.equals(before)) {
            Object byAddr = add.invoke(interop, device, feature, ADDRESS_TYPE);
            Object byName = addByName == null ? null
                    : addByName.invoke(interop, device, feature);
            Object after = match.invoke(interop, feature, device);
            Log.i(TAG, feature + " add addr=" + byAddr + " name=" + byName
                    + " match=" + after);
        }
    }

    private static BluetoothDevice findTargetDevice(BluetoothAdapter adapter) {
        Set<BluetoothDevice> bonded = adapter.getBondedDevices();
        if (bonded == null) return null;
        for (BluetoothDevice device : bonded) {
            if (ADDRESS.equalsIgnoreCase(device.getAddress())) return device;
        }
        for (BluetoothDevice device : bonded) {
            if (LEGACY_ADDRESS.equalsIgnoreCase(device.getAddress())) return device;
        }
        for (BluetoothDevice device : bonded) {
            if (isTarget(device)) return device;
        }
        return null;
    }

    private static boolean isTarget(BluetoothDevice device) {
        if (device == null) return false;
        String address = device.getAddress();
        if (isMainAddress(address)) return true;
        try {
            String name = device.getName();
            return name != null && name.toUpperCase().contains(TARGET_NAME);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean isTargetOrPeer(BluetoothDevice device) {
        if (isTarget(device)) return true;
        if (device == null) return false;
        String address = device.getAddress();
        return sPeerAddress != null && sPeerAddress.equalsIgnoreCase(address);
    }

    private static boolean isMainAddress(String address) {
        if (address == null) return false;
        return ADDRESS.equalsIgnoreCase(address)
                || LEGACY_ADDRESS.equalsIgnoreCase(address)
                || (sMainAddress != null && sMainAddress.equalsIgnoreCase(address));
    }

    private static boolean isPeerRelated(String address) {
        if (!sLeAudioRequested && !sRepairing) return false;
        if (address.length() < 15) return false;
        String main = sMainAddress == null ? ADDRESS : sMainAddress;
        if (main != null && main.length() >= 15 && address.regionMatches(0, main, 0, 15)) {
            return true;
        }
        return address.regionMatches(0, ADDRESS, 0, 15)
                || address.regionMatches(0, LEGACY_ADDRESS, 0, 15);
    }

    private static ParcelUuid[] getRemoteUuids(ClassLoader cl, BluetoothDevice device) {
        try {
            Object adapterService = callStatic(cl,
                    "com.android.bluetooth.btservice.AdapterService", "getAdapterService");
            if (adapterService != null) {
                Object uuids = call(adapterService, "getRemoteUuids", device);
                if (uuids instanceof ParcelUuid[]) return (ParcelUuid[]) uuids;
            }
        } catch (Throwable ignored) {
        }
        try {
            return device.getUuids();
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean containsLeAudio(ParcelUuid[] uuids) {
        if (uuids == null) return false;
        for (ParcelUuid uuid : uuids) {
            if (uuid != null && LE_AUDIO_UUID.equals(uuid.getUuid())) return true;
        }
        return false;
    }

    private static String uuidsToString(ParcelUuid[] uuids) {
        if (uuids == null) return "null";
        StringBuilder sb = new StringBuilder("[");
        for (ParcelUuid uuid : uuids) {
            if (sb.length() > 1) sb.append(',');
            sb.append(uuid);
        }
        return sb.append(']').toString();
    }

    private static Object callStatic(ClassLoader cl, String className, String methodName)
            throws Exception {
        Class<?> cls = Class.forName(className, true, cl);
        return cls.getMethod(methodName).invoke(null);
    }

    private static Object call(Object target, String methodName, Object... args) throws Exception {
        for (Method method : target.getClass().getMethods()) {
            if (!method.getName().equals(methodName)
                    || method.getParameterTypes().length != args.length) {
                continue;
            }
            try {
                return method.invoke(target, args);
            } catch (IllegalArgumentException ignored) {
            }
        }
        throw new NoSuchMethodException(methodName);
    }

    private static void setProp(String key, String value) {
        try {
            Class<?> systemProperties = Class.forName("android.os.SystemProperties");
            systemProperties.getMethod("set", String.class, String.class).invoke(null, key, value);
            Object actual = systemProperties.getMethod("get", String.class, String.class)
                    .invoke(null, key, "");
            Log.i(TAG, "property " + key + "=" + actual);
        } catch (Throwable t) {
            Log.w(TAG, "property set failed: " + key + " " + t);
        }
    }
}
