// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 feiudfyg

package com.airoha.libNativePeq;

public final class NativePeq {
    static {
        System.loadLibrary("native-peq");
    }

    private NativePeq() {
    }

    public static native int changeRescaleCofe(int handle, double master);

    public static native int generateCofe(int handle);

    public static native int getCofeCount(int handle);

    public static native short[] getCofeParam(int handle);

    public static native void setHsfPoint(int handle, int index, double freq, double gain, double q);

    public static native void setLsfPoint(int handle, int index, double freq, double gain, double q);

    public static native void setParam(int handle, double sampleRate, int bandCount, int mode, int a, int b);

    public static native void setPeqPoint(int handle, int index, double freq, double gain, double q);
}
