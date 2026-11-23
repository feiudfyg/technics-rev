package dev.local.lhdchook;

import android.util.Log;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.List;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.IXposedHookLoadPackage.LoadPackageParam;

public final class LhdcHook implements IXposedHookLoadPackage {
    private static final String TAG = "LhdcHook";
    private static final String BLUETOOTH = "com.android.bluetooth";
    private static final long SUPPORT_FUNCTION_OFFSET = 0x79d424L;
    private static final byte[] SUPPORT_TRUE = {
            0x20, 0x00, (byte) 0x80, 0x52, // mov w0, #1
            (byte) 0xc0, 0x03, 0x5f, (byte) 0xd6 // ret
    };

    @Override
    public void handleLoadPackage(LoadPackageParam lpparam) {
        if (!BLUETOOTH.equals(lpparam.packageName)) return;
        Log.i(TAG, "loaded in " + lpparam.processName);
        Thread worker = new Thread(new Runnable() {
            @Override
            public void run() {
                for (int i = 0; i < 400; i++) {
                    try {
                        if (patchSupportFunction()) {
                            Log.i(TAG, "patched libbluetooth_jni.so support function");
                            return;
                        }
                    } catch (Throwable t) {
                        Log.w(TAG, "patch attempt failed: " + t);
                    }
                    try {
                        Thread.sleep(25);
                    } catch (InterruptedException ignored) {
                        return;
                    }
                }
                Log.e(TAG, "gave up waiting for libbluetooth_jni.so");
            }
        }, "LhdcHook");
        worker.setDaemon(true);
        worker.start();
    }

    private static boolean patchSupportFunction() throws IOException {
        long base = findLibraryBase("/proc/self/maps", "libbluetooth_jni.so");
        if (base == 0L) return false;
        long address = base + SUPPORT_FUNCTION_OFFSET;
        try (RandomAccessFile mem = new RandomAccessFile("/proc/self/mem", "rw")) {
            byte[] before = new byte[SUPPORT_TRUE.length];
            mem.seek(address);
            mem.readFully(before);
            if (Arrays.equals(before, SUPPORT_TRUE)) return true;
            Log.i(TAG, String.format("patching 0x%x old=%s", address, hex(before)));
            mem.seek(address);
            mem.write(SUPPORT_TRUE);
            mem.seek(address);
            byte[] after = new byte[SUPPORT_TRUE.length];
            mem.readFully(after);
            Log.i(TAG, String.format("after=%s", hex(after)));
            return Arrays.equals(after, SUPPORT_TRUE);
        }
    }

    private static long findLibraryBase(String mapsPath, String needle) throws IOException {
        Path path = Paths.get(mapsPath);
        List<String> lines = Files.readAllLines(path, StandardCharsets.US_ASCII);
        for (String line : lines) {
            if (!line.contains(needle)) continue;
            int dash = line.indexOf('-');
            if (dash <= 0) continue;
            try {
                return Long.parseUnsignedLong(line.substring(0, dash), 16);
            } catch (NumberFormatException ignored) {
                // try the next mapping
            }
        }
        return 0L;
    }

    private static String hex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) sb.append(String.format("%02x", b & 0xff));
        return sb.toString();
    }
}
