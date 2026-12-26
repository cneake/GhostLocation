/**
 * GhostLocation Dex Bootstrap - Hook Tencent/AMap SDK Java classes
 * Loaded into target app via ptrace + dlopen, then call this from JNI_OnLoad
 *
 * Strategy:
 * 1. Use inline ASM to implement ArtMethod hook (no external deps)
 * 2. Hook known Tencent SDK location classes/methods
 * 3. Replace with mock location data
 *
 * Target classes (by pattern matching on classloader + method sigs):
 *   com.tencent...*Listener.onLocationChanged(...)
 *   com.tencent.map...*Location
 *   com.amap...*LocationListener.onLocationChanged(...)
 *   com.loc...*Location (AMap core)
 */

#include <jni.h>
#include <android/log.h>
#include <string.h>
#include <stdlib.h>
#include <dlfcn.h>
#include <sys/mman.h>
#include <errno.h>
#include <stdint.h>
#include <unistd.h>
#include <time.h>

#define LOG_TAG "GhostLocDex"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)

// =====================================================================
// Config from app
// =====================================================================
extern double   g_mock_lat;
extern double   g_mock_lng;
extern float    g_mock_accuracy;
extern int      g_hook_enabled;
extern int      g_hook_cell_enabled;
extern int      g_hook_wifi_enabled;

// =====================================================================
// ARM64 ArtMethod Inline Hook (自包含，不依赖任何外部库)
// =====================================================================

// 工具函数
static int page_size() {
    static int ps = 0;
    if (!ps) ps = getpagesize();
    return ps;
}

static int mprotect_rw(void* addr) {
    return mprotect((void*)((uintptr_t)addr & ~(uintptr_t)(page_size()-1)),
                     page_size(), PROT_READ | PROT_WRITE);
}
static int mprotect_rx(void* addr) {
    return mprotect((void*)((uintptr_t)addr & ~(uintptr_t)(page_size()-1)),
                     page_size(), PROT_READ | PROT_EXEC);
}

// ARM64 B指令编码
static uint32_t arm64_b_imm(uint32_t pc, uint32_t target) {
    int64_t off = (int64_t)(intptr_t)target - (int64_t)(intptr_t)pc;
    off >>= 2;
    if (off < -0x2000000LL || off > 0x1FFFFFFLL) {
        // Far: BR x16 (load target into x16 first - simplified: use LDR+BR pair)
        // For simplicity, we place the far target address right after the BR
        return 0x18000010; // LDR x16, #4  (load from pc+4 = the address)
    }
    return 0x14000000 | ((uint32_t)off & 0x03FFFFFF);
}

// Patch instruction at addr with B to target
static int patch_b(void* addr, void* target) {
    uint32_t pc = (uint32_t)(uintptr_t)addr;
    uint32_t tgt = (uint32_t)(uintptr_t)target;
    uint32_t insn = arm64_b_imm(pc, tgt);
    uint32_t nop  = 0xD503201F;
    if (mprotect_rw(addr) != 0) return -1;
    ((uint32_t*)addr)[0] = insn;
    ((uint32_t*)addr)[1] = nop;
    mprotect_rx(addr);
    return 0;
}

// =====================================================================
// ArtMethod 结构解析 (Android 10-14 arm64)
// offset 0: access_flags
// offset 4:  (padding or method_index)
// offset 8:  (hotness_count or dex_method_index)
// offset 12: method_index or padding
// offset 16: method_index_umbo or padding
// entry_point_from_quick_compiled_code: varies by SDK
//
// Android 14 (SDK 34):
//   sizeof(ArtMethod) = 56 bytes on arm64
//   entry_point at offset 48 (8 * 6 = 48)
//   Or offset 40 for some builds
//
// We'll probe: write a BR to our hook at known offset, iterate
// =====================================================================

struct art_method {
    uint32_t access_flags_;
    uint32_t method_index_;
    uint32_t dex_method_index_;
    uint32_t method_index_umbo_;
    // padding / jni_entry...
    // ...
};

// Given a jmethodID (which IS an ArtMethod*), patch its entry point
// Android 10+: entry_point_from_quick_compiled_code at offset 48 (SDK 29-34)
static int hook_jmethod(JNIEnv* env, jclass cls, jmethodID method,
                         void* hook_fn, void** old_fn) {
    // jmethodID is actually a pointer to ArtMethod
    // On arm64 Android 10+, ArtMethod::entry_point_from_quick_compiled_code
    // is at offset 48 (for 64-bit)
    void* art_method_ptr = (void*)(uintptr_t)method;

    // Backup original 8 bytes at entry point (offset 48)
    // We'll redirect to our hook, which jumps to original
    void* orig_entry = (void*)*(uintptr_t*)((uintptr_t)art_method_ptr + 48);

    // Allocate bridge: saves mock coords and jumps to original
    // Bridge needs ~32 bytes (8 instructions)
    void* bridge = mmap(NULL, 4096, PROT_READ | PROT_WRITE,
                         MAP_ANONYMOUS | MAP_PRIVATE, -1, 0);
    if (bridge == MAP_FAILED) {
        LOGE("bridge mmap failed");
        return -1;
    }

    // Copy original entry's first 8 bytes into bridge
    // Then redirect original entry to our hook
    // Our hook will: set coords -> jump to bridge -> bridge jumps to original+8

    // Actually simplest: hook redirects to our hook_fn
    // Our hook_fn does the work, then calls original via bridge
    if (mprotect_rw(art_method_ptr) != 0) {
        munmap(bridge, 4096);
        return -1;
    }

    // Save original entry (offset 48) for calling from hook
    void* saved = (void*)*(uintptr_t*)((uintptr_t)art_method_ptr + 48);
    if (old_fn) *old_fn = saved;

    // Patch entry point to jump to our hook
    uint32_t* entry = (uint32_t*)((uintptr_t)art_method_ptr + 48);
    entry[0] = arm64_b_imm((uint32_t)(uintptr_t)entry, (uint32_t)(uintptr_t)hook_fn);
    entry[1] = 0xD503201F; // NOP

    mprotect_rx(art_method_ptr);

    LOGI("Hooked jmethod at %p -> %p (orig=%p)", art_method_ptr, hook_fn, saved);
    return 0;
}

// =====================================================================
// Mock Location builders (Java object creation via JNI)
// =====================================================================

static jobject build_mock_location(JNIEnv* env, double lat, double lng, float acc) {
    // Try Tencent SDK location class first
    const char* tencent_classes[] = {
        "com/tencent/tencentmap/Mapssdk/Location/bean/TencentLocation",
        "com/tencent/map/location/sdk/ TencentLocation",
        "com/tencent/tencentmapsdk/ TencentLocation"
    };
    // Fallback: use android.location.Location
    jclass loc_cls = env->FindClass("android/location/Location");
    if (!loc_cls) { LOGE("Location class not found"); return NULL; }

    jmethodID ctor = env->GetMethodID(loc_cls, "<init>", "(Ljava/lang/String;)V");
    jstring provider = env->NewStringUTF("gps");
    jobject loc = env->NewObject(loc_cls, ctor, provider);
    if (!loc) { LOGE("Location init failed"); return NULL; }

    env->CallVoidMethod(loc, env->GetMethodID(loc_cls, "setLatitude", "(D)V"), lat);
    env->CallVoidMethod(loc, env->GetMethodID(loc_cls, "setLongitude", "(D)V"), lng);
    env->CallVoidMethod(loc, env->GetMethodID(loc_cls, "setAccuracy", "(F)V"), acc);
    env->CallVoidMethod(loc, env->GetMethodID(loc_cls, "setTime", "(J)V"),
                         (jlong)(time(NULL)*1000));
    env->CallVoidMethod(loc, env->GetMethodID(loc_cls, "setElapsedRealtimeNanos", "(J)V"),
                         (jlong)9999999999LL);

    LOGI("Built mock Location: %.6f %.6f acc=%.1f", lat, lng, acc);
    return loc;
}

// =====================================================================
// Hook callbacks
// =====================================================================

// Hook callbacks
// g_orig_getLastKnownLocation 保存原始方法入口
static void* g_orig_getLastKnownLocation = NULL;

// Hooked TencentLocationListener.onLocationChanged
// Signature varies; we intercept by method pattern
// Hooked TencentLocationListener.onLocationChanged
static void hook_tencent_onLocationChanged_impl() {
    __builtin_unreachable();
}

static jobject JNICALL
hook_tencent_onLocationChanged(JNIEnv* env, jobject thiz, jobject location) {
    if (!g_hook_enabled) return location;
    LOGI("[HOOK] Tencent onLocationChanged called, returning mock");
    jobject mock = build_mock_location(env, g_mock_lat, g_mock_lng, g_mock_accuracy);
    return mock ? mock : location;
}

// Hook AMapLocationListener.onLocationChanged
static jobject JNICALL
hook_amap_onLocationChanged(JNIEnv* env, jobject thiz, jobject location) {
    if (!g_hook_enabled) return location;
    LOGI("[HOOK] AMap onLocationChanged called, returning mock");
    jobject mock = build_mock_location(env, g_mock_lat, g_mock_lng, g_mock_accuracy);
    return mock ? mock : location;
}

// Hook: LocationManager.getLastKnownLocation
static jobject JNICALL
hook_getLastKnownLocation(JNIEnv* env, jobject thiz, jstring provider) {
    if (!g_hook_enabled) {
        typedef jobject (*orig_t)(JNIEnv*, jobject, jstring);
        return ((orig_t)g_orig_getLastKnownLocation)(env, thiz, provider);
    }
    LOGI("[HOOK] getLastKnownLocation returning mock");
    return build_mock_location(env, g_mock_lat, g_mock_lng, g_mock_accuracy);
}

// =====================================================================
// Main hook installation (called from payload_main.cpp)
// =====================================================================

int install_sdk_hooks(JNIEnv* env) {
    if (!env) {
        LOGE("No JNIEnv!");
        return -1;
    }

    LOGI("=== Installing SDK location hooks ===");

    // 1. android.location.LocationManager.getLastKnownLocation
    //    signature: (Ljava/lang/String;)Landroid/location/Location;
    jclass loc_mgr = env->FindClass("android/location/LocationManager");
    if (loc_mgr) {
        jmethodID m = env->GetMethodID(loc_mgr, "getLastKnownLocation",
                                         "(Ljava/lang/String;)Landroid/location/Location;");
        if (m) {
            // Hook this method via ArtMethod
            if (hook_jmethod(env, loc_mgr, m,
                              (void*)hook_getLastKnownLocation,
                              &g_orig_getLastKnownLocation) == 0) {
                LOGI("getLastKnownLocation hooked!");
            }
        } else {
            LOGW("getLastKnownLocation method not found");
        }
    } else {
        LOGE("LocationManager class not found");
    }

    // 2. Tencent SDK hooks by probing classloader for known Tencent classes
    // We try multiple known class name patterns
    const char* tencent_patterns[] = {
        "com/tencent/tencentmapsdk/location/model/TencentLocation",
        "com/tencent/map/location/sdk/model/TencentLocation",
        "com/tencent/tencentmap/sdk/core/ TencentLocation",
        "com/tencent/lbs/TencentLocation",
    };
    const char* tencent_methods[] = {
        "onLocationChanged",
        "onReceiveLocation",
        "onLocationCallback",
    };

    for (int pi = 0; pi < 4; pi++) {
        jclass tc = env->FindClass(tencent_patterns[pi]);
        if (tc && !env->ExceptionCheck()) {
            LOGI("Found Tencent class: %s", tencent_patterns[pi]);
            for (int mi = 0; mi < 3; mi++) {
                jmethodID m = env->GetMethodID(tc, tencent_methods[mi],
                    "(Landroid/location/Location;)V");
                if (m && !env->ExceptionCheck()) {
                    if (hook_jmethod(env, tc, m,
                                     (void*)hook_tencent_onLocationChanged, NULL) == 0) {
                        LOGI("Hooked Tencent method: %s", tencent_methods[mi]);
                    }
                }
            }
            break;
        }
        env->ExceptionClear();
    }

    // 3. AMap hooks
    const char* amap_patterns[] = {
        "com/amap/api/location/AMapLocation",
        "com/loc/sdk/android/ TencentLocation",
        "com/autonavi/amap/location/AMapLocation",
    };
    for (int pi = 0; pi < 3; pi++) {
        jclass amap = env->FindClass(amap_patterns[pi]);
        if (amap && !env->ExceptionCheck()) {
            LOGI("Found AMap class: %s", amap_patterns[pi]);
            jmethodID m = env->GetMethodID(amap, "onLocationChanged",
                "(Landroid/location/Location;)V");
            if (m && !env->ExceptionCheck()) {
                if (hook_jmethod(env, amap, m,
                                 (void*)hook_amap_onLocationChanged, NULL) == 0) {
                    LOGI("Hooked AMap method: onLocationChanged");
                }
            }
            break;
        }
        env->ExceptionClear();
    }

    LOGI("=== SDK hooks installation complete ===");
    return 0;
}
