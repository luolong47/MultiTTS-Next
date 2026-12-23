package com.iflytek.speech;

/**
 * JNI bridge for the iFlytek xTTS 3.0 runtime (libissxtts30.so + libissavth.so).
 * <p>The class name, method names and signatures are dictated by the native
 * libraries. Do not rename or obfuscate this class.
 */
public class libxsstts {
    static {
        System.loadLibrary("issxtts30");
        System.loadLibrary("issavth");
    }

    public static synchronized native void create(NativeHandle handle, ITtsListener listener);

    public static synchronized native void destroy(NativeHandle handle);

    public static native void getAudioData(NativeHandle handle, byte[] buffer, int length, int[] outLength);

    public static synchronized native String getSpeakerList(NativeHandle handle, int index);

    public static synchronized native String getVersion();

    public static synchronized native int initRes(String resourcePath, int flag);

    public static synchronized native int setLogCfgParam(int param, String value);

    public static synchronized native int setMachineCode(String machineCode);

    public static synchronized native void setParam(NativeHandle handle, int param, int value);

    public static synchronized native void setParamEx(NativeHandle handle, int param, String value);

    public static synchronized native void start(NativeHandle handle, String text);

    public static synchronized native void stop(NativeHandle handle);

    public static synchronized native int unInitRes();
}
