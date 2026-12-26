// GhostLocation Payload - Minimal Test Version
// Entry point: JNI_OnLoad
// Target: hook LocationManager.getLastKnownLocation()

#include <jni.h>
#include <android/log.h>
#include <string.h>
#include <stdlib.h>

#define LOG_TAG "GhostLocPayload"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

// Mock configuration (read from shared file later)
static double g_mock_lat = 24.920843;  // Default: 大屯路5号
static double g_mock_lng = 102.46534;
static float g_mock_accuracy = 5.0f;

// Hook functions (implemented in hook_location.cpp)
extern bool do_hook_installation(JNIEnv* env);
extern void update_mock(double lat, double lng, float acc);
extern double g_mock_lat;
extern double g_mock_lng;
extern float  g_mock_accuracy;
extern int    g_hook_enabled;

// Config reader (implemented in config_reader.cpp)
extern bool load_mock_config(double* lat, double* lng, float* accuracy);

/**
 * JNI_OnLoad - called when payload SO is loaded into target process
 */
JNIEXPORT jint JNI_OnLoad(JavaVM* vm, void* reserved) {
    LOGI("========================================");
    LOGI("GhostLocation Payload Loaded!");
    LOGI("========================================");

    JNIEnv* env = NULL;
    if (vm->GetEnv((void**)&env, JNI_VERSION_1_6) != JNI_OK) {
        LOGE("GetEnv failed");
        return JNI_ERR;
    }

    // Load mock config from shared file
    double lat = 24.920843, lng = 102.46534;
    float acc = 5.0f;
    if (load_mock_config(&lat, &lng, &acc)) {
        LOGI("Config loaded: %.6f %.6f acc=%.1f", lat, lng, acc);
    }
    g_mock_lat = lat; g_mock_lng = lng; g_mock_accuracy = acc;
    update_mock(lat, lng, acc);

    // Install ALL hooks (native + Java SDK)
    if (!do_hook_installation(env)) {
        LOGE("Hook installation failed!");
    } else {
        LOGI("All hooks installed successfully!");
    }

    return JNI_VERSION_1_6;
}

/**
 * Get mock location (called by hooked methods)
 */
void get_mock_location(double* lat, double* lng, float* accuracy) {
    *lat = g_mock_lat;
    *lng = g_mock_lng;
    *accuracy = g_mock_accuracy;
}

/**
 * Update mock config at runtime (can be called from app)
 */
JNIEXPORT void JNICALL
Java_com_ghostlocation_PayloadConfig_updateMockConfig(
    JNIEnv* env,
    jclass clazz,
    jdouble lat,
    jdouble lng,
    jfloat accuracy
) {
    g_mock_lat = lat;
    g_mock_lng = lng;
    g_mock_accuracy = accuracy;
    LOGI("Mock config updated: lat=%f, lng=%f, accuracy=%f", lat, lng, accuracy);
}
