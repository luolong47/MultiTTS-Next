package com.iflytek.speech;

/**
 * Native session handle shared with the IssTTS runtime. The field names are read
 * directly from JNI, so they must stay public and keep their exact names.
 */
public class NativeHandle {
    public int err_ret = 0;
    public long native_point = 0L;

    public NativeHandle() {
    }

    public int getErr_ret() {
        return this.err_ret;
    }

    public long getNative_point() {
        return this.native_point;
    }

    public void reSet() {
        this.err_ret = 0;
        this.native_point = 0L;
    }

    public void setErr_ret(int value) {
        this.err_ret = value;
    }

    public void setNative_point(long value) {
        this.native_point = value;
    }
}
