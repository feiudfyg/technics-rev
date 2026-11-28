package dev.local.lhdchook;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothProfile;
import android.content.Context;
import android.util.Log;

import java.lang.reflect.Method;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.callbacks.XC_LoadPackage.LoadPackageParam;

/**
 * Enables LHDC on OnePlus/ColorOS by registering the headset in the vendor
 * interop database through the same Java API used by the headset's +OESF AT
 * command. No native memory patching is required.
 */
public final class LhdcHook implements IXposedHookLoadPackage {
    private static final String TAG = "LhdcHook";
    private static final String BLUETOOTH = "com.android.bluetooth";
    private static final String ADDRESS = "BC:3E:0B:20:46:3C";
    private static final String FEATURE = "OplusA2dpEnableLhdcV3Codec";
    private static final int ADDRESS_TYPE = 6;

    @Override
    public void handleLoadPackage(LoadPackageParam lpparam) {
        Log.i(TAG, "handleLoadPackage: " + lpparam.packageName + "/" + lpparam.processName);
        if (!BLUETOOTH.equals(lpparam.packageName)) return;
        setProp("vendor.bluetooth.lhdc_codec.supported", "true");
        final ClassLoader targetLoader = lpparam.classLoader;
        Thread worker = new Thread(new Runnable() {
            @Override
            public void run() {
                for (int i = 0; i < 60; i++) {
                    try {
                        BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
                        if (adapter != null && adapter.isEnabled()) {
                            BluetoothDevice device = adapter.getRemoteDevice(ADDRESS);
                            boolean added = addInterop(device, targetLoader);
                            Log.i(TAG, "LHDC interop add returned " + added + "; reconnecting A2DP");
                            reconnectA2dp(adapter, device);
                            return;
                        }
                    } catch (Throwable t) {
                        Log.w(TAG, "interop attempt failed: " + t);
                    }
                    try {
                        Thread.sleep(1000);
                    } catch (InterruptedException ignored) {
                        return;
                    }
                }
                Log.e(TAG, "gave up enabling LHDC interop");
            }
        }, "LhdcHook");
        worker.setDaemon(true);
        worker.start();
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

    private static boolean addInterop(BluetoothDevice device, ClassLoader cl) throws Exception {
        Class<?> interopImpl = Class.forName(
                "com.oplus.bluetooth.feature.interop.OplusBtInteropUtil", true, cl);
        Object interop = interopImpl.getMethod("getInstance").invoke(null);
        if (interop == null) {
            Log.w(TAG, "interop feature is null");
            return false;
        }

        Method match = interopImpl.getMethod("interopDatabaseMatch", String.class, BluetoothDevice.class);
        Method add = interopImpl.getMethod("interopDatabaseAdd", BluetoothDevice.class, String.class, int.class);

        Object before = match.invoke(interop, FEATURE, device);
        Log.i(TAG, "interop before=" + before);
        Object added = add.invoke(interop, device, FEATURE, ADDRESS_TYPE);
        Object after = match.invoke(interop, FEATURE, device);
        Log.i(TAG, "interop add=" + added + " after=" + after);
        return Boolean.TRUE.equals(added) || Boolean.TRUE.equals(after);
    }

    private static void reconnectA2dp(final BluetoothAdapter adapter, final BluetoothDevice device) {
        try {
            Class<?> activityThread = Class.forName("android.app.ActivityThread");
            final Context context = (Context) activityThread.getMethod("currentApplication").invoke(null);
            if (context == null) {
                Log.w(TAG, "no context for A2DP reconnect");
                return;
            }
            adapter.getProfileProxy(context, new BluetoothProfile.ServiceListener() {
                @Override
                public void onServiceConnected(int profile, BluetoothProfile proxy) {
                    if (profile != BluetoothProfile.A2DP) return;
                    try {
                        Method disconnect = proxy.getClass().getMethod("disconnect", BluetoothDevice.class);
                        Method connect = proxy.getClass().getMethod("connect", BluetoothDevice.class);
                        Log.i(TAG, "disconnecting A2DP to renegotiate codecs");
                        disconnect.invoke(proxy, device);
                        Thread.sleep(2000);
                        Log.i(TAG, "reconnecting A2DP");
                        connect.invoke(proxy, device);
                    } catch (Throwable t) {
                        Log.w(TAG, "A2DP reconnect failed: " + t);
                    } finally {
                        adapter.closeProfileProxy(BluetoothProfile.A2DP, proxy);
                    }
                }

                @Override
                public void onServiceDisconnected(int profile) {
                }
            }, BluetoothProfile.A2DP);
        } catch (Throwable t) {
            Log.w(TAG, "getProfileProxy failed: " + t);
        }
    }
}
