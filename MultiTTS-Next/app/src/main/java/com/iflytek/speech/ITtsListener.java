package com.iflytek.speech;

/**
 * Callback surface used by the iFlytek IssTTS native runtime.
 * <p>This interface is part of the JNI contract and must not be renamed or obfuscated.
 */
public interface ITtsListener {
    void onProgress(int progress, int extra);

    void onTtsMsgProc(int msg, int wParam, String lParam);
}
