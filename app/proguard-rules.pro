# Room derives this implementation name from VoiceDatabase at runtime.
-keep,allowoptimization class com.multitts.next.data.storage.VoiceDatabase {
    <init>();
}
-keep,allowoptimization class com.multitts.next.data.storage.VoiceDatabase_Impl {
    <init>();
}

# Android loads these components from the manifest and system TTS metadata.
-keep,allowoptimization class com.multitts.next.service.MultiTtsService {
    <init>();
}
-keep,allowoptimization class com.multitts.next.service.TtsSettingsActivity {
    <init>();
}
-keep,allowoptimization class com.multitts.next.service.ForwardForegroundService {
    <init>();
}

# Compose, Media3, and OkHttp supply consumer rules. The app's JSON and YAML
# codecs use explicit fields or node trees, and the HTTP server is called directly.

# iFlytek IssTTS JNI bindings: native code looks up classes, method names and
# NativeHandle fields by name, so keep the whole bridge verbatim.
-keep class com.iflytek.speech.** { *; }
-keepclasseswithmembernames class com.iflytek.speech.** {
    native <methods>;
}
-keepclassmembers class com.iflytek.speech.NativeHandle {
    public int err_ret;
    public long native_point;
}

# Baidu offline TTS JNI bindings: native code resolves classes, native methods
# and ETtsError/LicenseInfo fields by exact name.
-keep class com.baidu.tts.jni.** { *; }
-keepclasseswithmembernames class com.baidu.tts.jni.** {
    native <methods>;
}
-keepclassmembers class com.baidu.tts.jni.ETtsError {
    private int ret;
    private java.lang.String message;
}

# SnakeYAML disables JavaBeans introspection on Android.
-dontwarn java.beans.BeanInfo
-dontwarn java.beans.FeatureDescriptor
-dontwarn java.beans.IntrospectionException
-dontwarn java.beans.Introspector
-dontwarn java.beans.PropertyDescriptor
