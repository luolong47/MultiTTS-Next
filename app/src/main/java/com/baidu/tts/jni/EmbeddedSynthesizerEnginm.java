package com.baidu.tts.jni;

/**
 * JNI bridge for the Baidu offline TTS runtime (bd_ettm.so).
 * Class name, method names, signatures and field names must stay unchanged.
 */
public class EmbeddedSynthesizerEnginm {
    private OnNewDataListener mNewDataListener;
    private final String tag;

    static {
        System.loadLibrary("c++_shared");
        System.loadLibrary("BDSpeechDecoder_V1");
        System.loadLibrary("bd_ettm");
        EmbeddedSynthesizerEnginm.bdTTSSetNativeLogLevel(3);
    }

    public EmbeddedSynthesizerEnginm(String name) {
        this.tag = "EmbeddedSynthesizerEnginm_" + name;
    }

    public static native int bdTTSBindCore(String value);

    public static native int bdTTSCheckDomainFile(byte[] value);

    public static native String bdTTSGetDatParam(String value);

    public static native long bdTTSGetDomainSampleRate(byte[] value);

    public static native String bdTTSGetEngineLibVersion();

    public static native String bdTTSGetEngineParam();

    public static native long bdTTSGetSpeechSampleRate(byte[] value);

    public static native int bdTTSResEngineMatch(byte[] value);

    public static native int bdTTSSetLogFilePath(String value);

    public static native int bdTTSSetNativeLogLevel(int value);

    public static native int bdTTSVerifyDataFile(byte[] value);

    public static synchronized native LicenseInfo bdTTSVerifyLicense(
            String appId, int type, String packageName, String sn, String extra1, String extra2, byte[] value);

    public static String getSpeechInfo(String value) {
        String info = EmbeddedSynthesizerEnginm.bdTTSGetDatParam(value);
        return info != null ? info.replaceAll("\n", ",") : null;
    }

    public int _bdTTSBindCore(String value) {
        return EmbeddedSynthesizerEnginm.bdTTSBindCore(value);
    }

    public int _bdTTSCheckDomainFile(byte[] value) {
        return EmbeddedSynthesizerEnginm.bdTTSCheckDomainFile(value);
    }

    public String _bdTTSGetDatParam(String value) {
        return EmbeddedSynthesizerEnginm.bdTTSGetDatParam(value);
    }

    public long _bdTTSGetDomainSampleRate(byte[] value) {
        return EmbeddedSynthesizerEnginm.bdTTSGetDomainSampleRate(value);
    }

    public String _bdTTSGetEngineLibVersion() {
        return EmbeddedSynthesizerEnginm.bdTTSGetEngineLibVersion();
    }

    public String _bdTTSGetEngineParam() {
        return EmbeddedSynthesizerEnginm.bdTTSGetEngineParam();
    }

    public long _bdTTSGetSpeechSampleRate(byte[] value) {
        return EmbeddedSynthesizerEnginm.bdTTSGetSpeechSampleRate(value);
    }

    public int _bdTTSResEngineMatch(byte[] value) {
        return EmbeddedSynthesizerEnginm.bdTTSResEngineMatch(value);
    }

    public int _bdTTSSetLogFilePath(String value) {
        return EmbeddedSynthesizerEnginm.bdTTSSetLogFilePath(value);
    }

    public int _bdTTSSetNativeLogLevel(int value) {
        return EmbeddedSynthesizerEnginm.bdTTSSetNativeLogLevel(value);
    }

    public int _bdTTSVerifyDataFile(byte[] value) {
        return EmbeddedSynthesizerEnginm.bdTTSVerifyDataFile(value);
    }

    public LicenseInfo _bdTTSVerifyLicense(
            String appId, int type, String packageName, String sn, String extra1, String extra2, byte[] value) {
        return EmbeddedSynthesizerEnginm.bdTTSVerifyLicense(appId, type, packageName, sn, extra1, extra2, value);
    }

    public String _getSpeechInfo(String value) {
        return EmbeddedSynthesizerEnginm.getSpeechInfo(value);
    }

    public native int bdTTSDoPostProcess(long handle, byte[] input, byte[] output, boolean last);

    public native int bdTTSDomainDataInit(byte[] path, long handle);

    public native int bdTTSDomainDataUninit(long handle);

    public native ETtsError bdTTSEngineInit(
            String packageName, byte[] textPath, byte[] speechPath, byte[] extPath,
            byte[] licencePath, String authorize, long[] handleOut);

    public native int bdTTSEnginePggInit(String packageName, byte[] modelPath, long handle);

    public native int bdTTSEngineUninit(long handle);

    public native long bdTTSGetParam(long handle, int param);

    public native int bdTTSInitPostProcesser(float a, float b, float c, int d, long[] handleOut);

    public native int bdTTSSetParam(long handle, int param, long value);

    public native int bdTTSSetParamFloat(long handle, int param, float value);

    public native int bdTTSSetParamString(long handle, String key, String value);

    public native ETtsError bdTTSSynthesis(long handle, byte[] text, int length, int flag);

    public native int bdTTSUninitPostProcesser(long handle);

    public native ETtsError loadSuitedEngine(
            String packageName, byte[] textPath, byte[] speechPath, byte[] extPath,
            byte[] licencePath, String authorize, long handle);

    public int newAudioDataCallback(byte[] data, int length) {
        OnNewDataListener listener = this.mNewDataListener;
        return listener != null ? listener.onNewData(data, length) : 0;
    }

    public void setOnNewDataListener(OnNewDataListener listener) {
        this.mNewDataListener = listener;
    }
}
