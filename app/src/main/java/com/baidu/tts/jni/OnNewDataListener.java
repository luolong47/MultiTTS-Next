package com.baidu.tts.jni;

/** Callback surface used by the Baidu offline TTS native runtime. */
public interface OnNewDataListener {
    int onNewData(byte[] data, int length);
}
