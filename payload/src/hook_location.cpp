/**
 * GhostLocation - SDK Location Hook
 * Hooks Tencent SDK + AMap SDK + system LocationManager
 * Called from payload_main.cpp after JNI_OnLoad
 */

#include <jni.h>
#include <android/log.h>
#include <string.h>
#include <time.h>
#include <stdlib.h>

#define LOG_TAG "GhostLocHook"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

// Implemented in dex_bootstrap.cpp (ArtMethod inline hook + SDK class hooks)
extern int install_sdk_hooks(JNIEnv* env);

// Implemented in arm_hook.c (native syscall hooks)
extern "C" int arm_hook_init(void);

// Mock config (set by app via JNI)
double g_mock_lat  = 24.920843;
double g_mock_lng  = 102.46534;
float  g_mock_accuracy = 5.0f;
int    g_hook_enabled   = 0;
int    g_hook_cell_enabled = 0;
int    g_hook_wifi_enabled = 0;

void update_mock(double lat, double lng, float acc) {
    g_mock_lat = lat;
    g_mock_lng = lng;
    g_mock_accuracy = acc;
    g_hook_enabled = 1;
    LOGI("Mock config updated: %.6f %.6f acc=%.1f", lat, lng, acc);
}

// Hooked system LocationManager.getLastKnownLocation
// Returns mock Location object
static jobject build_mock_location(JNIEnv* env, const char* provider, double lat, double lng, float acc) {
    jclass loc_cls = env->FindClass("android/location/Location");
    if (!loc_cls) { LOGE("Location class not found"); return NULL; }

    jmethodID ctor = env->GetMethodID(loc_cls, "<init>", "(Ljava/lang/String;)V");
    jstring prov = env->NewStringUTF(provider);
    jobject loc = env->NewObject(loc_cls, ctor, prov);
    if (!loc) { LOGE("Location init failed"); return NULL; }

    jmethodID setLat = env->GetMethodID(loc_cls, "setLatitude", "(D)V");
    jmethodID setLng = env->GetMethodID(loc_cls, "setLongitude", "(D)V");
    jmethodID setAcc = env->GetMethodID(loc_cls, "setAccuracy", "(F)V");
    jmethodID setTm  = env->GetMethodID(loc_cls, "setTime", "(J)V");
    jmethodID setEl  = env->GetMethodID(loc_cls, "setElapsedRealtimeNanos", "(J)V");
    jmethodID setProv= env->GetMethodID(loc_cls, "setProvider", "(Ljava/lang/String;)V");

    env->CallVoidMethod(loc, setLat, lat);
    env->CallVoidMethod(loc, setLng, lng);
    env->CallVoidMethod(loc, setAcc, acc);
    env->CallVoidMethod(loc, setTm,  (jlong)(time(NULL)*1000));
    env->CallVoidMethod(loc, setEl,  (jlong)9999999000000000LL);
    env->CallVoidMethod(loc, setProv, prov);

    // Mark as NOT from mock provider (bypass isFromMockProvider check)
    jmethodID setIsMock = env->GetMethodID(loc_cls, "setIsFromMockProvider", "(Z)V");
    if (setIsMock) env->CallVoidMethod(loc, setIsMock, JNI_FALSE);

    LOGI("Mock location built: %.6f %.6f acc=%.1f provider=%s", lat, lng, acc, provider);
    return loc;
}

static jobject JNICALL hook_getLastKnownLocation(JNIEnv* env, jobject thiz, jstring provider) {
    if (!g_hook_enabled) {
        LOGI("[hook_getLastKnownLocation] disabled, calling original...");
        return NULL; // will fall through to original
    }
    const char* p = env->GetStringUTFChars(provider, NULL);
    LOGI("[HOOK getLastKnownLocation] provider=%s -> mock", p ? p : "?");
    if (p) env->ReleaseStringUTFChars(provider, p);

    jobject loc = build_mock_location(env, "gps", g_mock_lat, g_mock_lng, g_mock_accuracy);
    return loc ? loc : NULL;
}

static void JNICALL hook_requestLocationUpdates(JNIEnv* env, jobject thiz,
    jstring provider, jlong minTime, jfloat minDistance, jobject listener) {
    const char* p = env->GetStringUTFChars(provider, NULL);
    LOGI("[HOOK requestLocationUpdates] provider=%s minTime=%lld", p ? p : "?", (long long)minTime);
    if (p) env->ReleaseStringUTFChars(provider, p);
    // Don't pass to original — we're providing mock via getLastKnownLocation
}

static void JNICALL hook_getCurrentLocation(JNIEnv* env, jobject thiz,
    jstring provider, jobject cancellation, jobject listener) {
    if (!g_hook_enabled) return;
    LOGI("[HOOK getCurrentLocation] returning mock directly");
    jobject loc = build_mock_location(env, "gps", g_mock_lat, g_mock_lng, g_mock_accuracy);
    // Invoke listener.onLocationChanged(loc) if provided
    if (loc && listener) {
        jclass listener_cls = env->GetObjectClass(listener);
        jmethodID onLoc = env->GetMethodID(listener_cls, "onLocationChanged",
            "(Landroid/location/Location;)V");
        if (onLoc) {
            env->CallVoidMethod(listener, onLoc, loc);
            LOGI("[HOOK] called listener.onLocationChanged with mock");
        }
    }
}

// Install all SDK hooks
bool hook_location_manager_methods(void) {
    LOGI("=== hook_location_manager_methods called ===");
    g_hook_enabled = 1;
    return true;
}

// Exposed to app via JNI: update mock coordinates
JNIEXPORT void JNICALL
Java_com_ghostlocation_PayloadConfig_nativeUpdateMock(
    JNIEnv* env, jclass clazz,
    jdouble lat, jdouble lng, jfloat accuracy
) {
    update_mock(lat, lng, accuracy);
    LOGI("Mock coordinates updated from app");
}

// Called from payload_main.cpp JNI_OnLoad
bool do_hook_installation(JNIEnv* env) {
    LOGI("========================================");
    LOGI("GhostLocation: Starting hook installation");
    LOGI("========================================");

    update_mock(g_mock_lat, g_mock_lng, g_mock_accuracy);
    g_hook_enabled = 1;

    // 1. Native hooks (getaddrinfo, connect)
    arm_hook_init();

    // 2. Java SDK hooks (ArtMethod patching)
    int ret = install_sdk_hooks(env);
    if (ret != 0) {
        LOGE("SDK hooks install returned %d", ret);
    }

    LOGI("Hook installation complete");
    return true;
}
