// JNI interface for injector (called from GhostLocation Java/Kotlin)

#include <jni.h>
#include <android/log.h>
#include <string.h>
#include <stdio.h>
#include <sys/stat.h>

#define LOG_TAG "GhostLocInjectorJNI"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

// JNI: check if ptrace is available (YAMA check)
JNIEXPORT jboolean JNICALL
Java_com_ghostlocation_injector_NativeInjector_isPtraceAvailable(
    JNIEnv* env,
    jclass clazz
) {
    // Try to read ptrace_scope
    FILE* fp = fopen("/proc/sys/kernel/yama/ptrace_scope", "r");
    if (!fp) {
        // File doesn't exist - YAMA not compiled in (good for us)
        LOGI("yama/ptrace_scope not found - ptrace should work");
        return JNI_TRUE;
    }
    
    int scope = -1;
    fscanf(fp, "%d", &scope);
    fclose(fp);
    
    LOGI("ptrace_scope = %d", scope);
    
    // scope: 0 = classic (anyone can ptrace)
    //        1 = restricted (only parent or CAP_SYS_PTRACE)
    //        2 = admin-only (CAP_SYS_PTRACE only)
    //        3 = no ptrace
    
    if (scope == 0) {
        return JNI_TRUE;
    }
    
    // scope 1+ may still work if we have proper permissions
    // or on specific OEM ROMs
    return JNI_FALSE;
}

// JNI: copy payload SO to accessible location
JNIEXPORT jboolean JNICALL
Java_com_ghostlocation_injector_NativeInjector_preparePayload(
    JNIEnv* env,
    jclass clazz,
    jstring sourcePath,
    jstring destPath
) {
    const char* src = (*env)->GetStringUTFChars(env, sourcePath, NULL);
    const char* dst = (*env)->GetStringUTFChars(env, destPath, NULL);
    
    if (!src || !dst) {
        if (src) (*env)->ReleaseStringUTFChars(env, sourcePath, src);
        if (dst) (*env)->ReleaseStringUTFChars(env, destPath, dst);
        return JNI_FALSE;
    }
    
    LOGI("Copying payload: %s -> %s", src, dst);
    
    // Simple file copy
    FILE* in = fopen(src, "rb");
    if (!in) {
        LOGE("Cannot open source: %s", src);
        (*env)->ReleaseStringUTFChars(env, sourcePath, src);
        (*env)->ReleaseStringUTFChars(env, destPath, dst);
        return JNI_FALSE;
    }
    
    FILE* out = fopen(dst, "wb");
    if (!out) {
        LOGE("Cannot open dest: %s", dst);
        fclose(in);
        (*env)->ReleaseStringUTFChars(env, sourcePath, src);
        (*env)->ReleaseStringUTFChars(env, destPath, dst);
        return JNI_FALSE;
    }
    
    char buf[4096];
    size_t n;
    while ((n = fread(buf, 1, sizeof(buf), in)) > 0) {
        fwrite(buf, 1, n, out);
    }
    
    fclose(in);
    fclose(out);
    
    // Make executable
    chmod(dst, 0755);
    
    LOGI("Payload copied successfully");
    
    (*env)->ReleaseStringUTFChars(env, sourcePath, src);
    (*env)->ReleaseStringUTFChars(env, destPath, dst);
    return JNI_TRUE;
}
