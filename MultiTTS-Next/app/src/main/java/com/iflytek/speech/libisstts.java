package com.iflytek.speech;

/**
 * JNI bridge for the iFlytek xTTS 4.0 runtime (libissxtts40.so + libissauth.so).
 * <p>The class name, method names and signatures are dictated by the native
 * libraries. Do not rename or obfuscate this class.
 */
public class libisstts {
    static {
        System.loadLibrary("issxtts40");
        System.loadLibrary("issauth");
    }

    public static synchronized native int create(NativeHandle handle, ITtsListener listener);

    public static synchronized native int destroy(NativeHandle handle);

    public static native int getAudioData(NativeHandle handle, byte[] buffer, int length, int[] outLength);

    public static synchronized native String getSpeakerList(NativeHandle handle, int index);

    public static synchronized native String getVersion();

    public static synchronized native int initRes(String resourcePath, int flag);

    public static synchronized native int setLogCfgParam(int param, String value);

    public static synchronized native int setMachineCode(String machineCode);

    public static synchronized native int setParam(NativeHandle handle, int param, int value);

    public static synchronized native int setParamEx(NativeHandle handle, int param, String value);

    public static synchronized native int start(NativeHandle handle, String text);

    public static synchronized native int stop(NativeHandle handle);

    public static synchronized native int unInitRes();
}
