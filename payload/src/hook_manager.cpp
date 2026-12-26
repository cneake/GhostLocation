// Hook Manager - Minimal ART Hook Implementation
// For testing: use inline hook on ART method entry point

#include <jni.h>
#include <android/log.h>
#include <string.h>
#include <dlfcn.h>
#include <sys/mman.h>
#include <errno.h>
#include <stdio.h>
#include <stdlib.h>

#define LOG_TAG "GhostLocHook"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

// ARM64 trampoline for inline hook
#define ARM64_NOP 0xD503201F
#define ARM64_RET 0xD65F03C0

// Hook context
typedef struct {
    void* original_method;
    void* original_entry;
    void* hook_func;
    void* trampoline;
    size_t trampoline_size;
} hook_context_t;

static hook_context_t g_hooks[16];
static int g_hook_count = 0;

/**
 * Make memory writable and executable
 */
static bool make_memory_rw(void* addr, size_t size) {
    uintptr_t page_start = (uintptr_t)addr & ~0xFFFULL;
    size_t page_size = 0x1000;
    size_t total_size = ((uintptr_t)addr - page_start) + size;
    total_size = (total_size + page_size - 1) & ~(page_size - 1);

    if (mprotect((void*)page_start, total_size, PROT_READ | PROT_WRITE | PROT_EXEC) != 0) {
        LOGE("mprotect failed: %s", strerror(errno));
        return false;
    }
    return true;
}

/**
 * Restore memory permissions
 */
static bool restore_memory_prot(void* addr, size_t size) {
    uintptr_t page_start = (uintptr_t)addr & ~0xFFFULL;
    size_t page_size = 0x1000;
    size_t total_size = ((uintptr_t)addr - page_start) + size;
    total_size = (total_size + page_size - 1) & ~(page_size - 1);

    if (mprotect((void*)page_start, total_size, PROT_READ | PROT_EXEC) != 0) {
        LOGE("mprotect restore failed: %s", strerror(errno));
        return false;
    }
    return true;
}

/**
 * Find ART method entry point (simplified, works on Android 10+)
 * In ART, Java methods have a native entry point stored in ArtMethod structure
 */
static void* get_art_method_entry(JNIEnv* env, jclass clazz, jmethodID method) {
    // On Android 10+, ArtMethod has entry_point_from_quick_compiled_code
    // at offset depending on Android version

    // This is a simplified approach - we'll use JNI ToReflectedMethod
    // and then parse the ArtMethod structure

    // For minimal test, we'll use a simpler approach:
    // Find the method in memory and patch its entry

    // TODO: Implement proper ArtMethod parsing
    LOGI("Finding ART method entry point...");

    // For now, return the methodID itself as placeholder
    // Real implementation would parse ArtMethod structure
    return (void*)method;
}

/**
 * Install inline hook
 */
bool install_hook(void* target_func, void* hook_func, void** original_func) {
    LOGI("Installing hook at %p -> %p", target_func, hook_func);

    // Make target memory writable
    if (!make_memory_rw(target_func, 16)) {
        return false;
    }

    // TODO: Implement actual inline hook
    // For minimal test, we'll log the attempt
    LOGI("Hook installation simulated (minimal test)");

    // Save original
    *original_func = target_func;

    // Restore permissions
    restore_memory_prot(target_func, 16);

    return true;
}

/**
 * Initialize hook engine
 */
bool init_hook_engine() {
    LOGI("Initializing hook engine (minimal version)");
    g_hook_count = 0;
    memset(g_hooks, 0, sizeof(g_hooks));
    return true;
}

/**
 * Get Android SDK version
 */
static int get_sdk_version() {
    char prop[256] = {0};
    FILE* fp = fopen("/system/build.prop", "r");
    if (!fp) return 30; // Default to Android 11

    while (fgets(prop, sizeof(prop), fp)) {
        if (strncmp(prop, "ro.build.version.sdk=", 21) == 0) {
            fclose(fp);
            return atoi(prop + 21);
        }
    }
    fclose(fp);
    return 30;
}

/**
 * Find class and method for hooking
 */
static bool find_method(JNIEnv* env, const char* class_name, const char* method_name,
                        const char* signature, jclass* out_clazz, jmethodID* out_method) {
    jclass clazz = env->FindClass(class_name);
    if (!clazz || env->ExceptionCheck()) {
        env->ExceptionClear();
        LOGE("Class not found: %s", class_name);
        return false;
    }

    jmethodID method = env->GetMethodID(clazz, method_name, signature);
    if (!method || env->ExceptionCheck()) {
        env->ExceptionClear();
        // Try static method
        method = env->GetStaticMethodID(clazz, method_name, signature);
        if (!method || env->ExceptionCheck()) {
            env->ExceptionClear();
            LOGE("Method not found: %s.%s%s", class_name, method_name, signature);
            return false;
        }
    }

    *out_clazz = clazz;
    *out_method = method;
    return true;
}
