// Tencent Location SDK Hook
// Targets: com.tencent.map.geolocation.TencentLocationManager
//          com.tencent.map.geolocation.TencentLocationListener

#include <jni.h>
#include <android/log.h>

#define LOG_TAG "GhostLocTencent"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace ghostloc {

// Mock coordinates (same as LocationManager)
extern double mockLat;
extern double mockLng;
extern float mockAccuracy;
extern bool mockEnabled;

// Hook: TencentLocationListener.onLocationChanged(TencentLocation location)
// Intercept callback and modify location before app sees it
extern "C" JNIEXPORT void JNICALL hook_tencentOnLocationChanged(
    JNIEnv* env,
    jobject thiz,
    jobject location  // TencentLocation
) {
    if (!mockEnabled || !location) {
        // Call original
        return;
    }
    
    LOGI("TencentLocationListener.onLocationChanged hooked");
    
    // Modify the TencentLocation object in-place
    jclass tencentLocationClass = env->GetObjectClass(location);
    if (!tencentLocationClass) return;
    
    // TencentLocation has private fields, try to find setters or modify via reflection
    // Alternative: wrap and return new mock location
    
    // Try setLatitude/setLongitude if available (may be package-private)
    jmethodID setLat = env->GetMethodID(tencentLocationClass, "setLatitude", "(D)V");
    jmethodID setLng = env->GetMethodID(tencentLocationClass, "setLongitude", "(D)V");
    
    if (setLat && setLng) {
        env->CallVoidMethod(location, setLat, mockLat);
        env->CallVoidMethod(location, setLng, mockLng);
        LOGI("Modified TencentLocation to %.6f, %.6f", mockLat, mockLng);
    } else {
        // No setters - need to construct new mock TencentLocation
        // This is complex as TencentLocation has many fields and no public constructor
        LOGI("No setters found, TencentLocation may be immutable");
    }
}

// Hook: TencentLocationManager.getLastKnownLocation()
extern "C" JNIEXPORT jobject JNICALL hook_tencentGetLastKnownLocation(
    JNIEnv* env,
    jobject thiz
) {
    LOGI("TencentLocationManager.getLastKnownLocation hooked");
    
    // Return null to force requestLocationUpdates path (where we hook callback)
    // Or construct mock TencentLocation if possible
    return nullptr;
}

// Hook: TencentLocationManager.requestLocationUpdates(...)
// Intercept and wrap the listener
extern "C" JNIEXPORT void JNICALL hook_tencentRequestLocationUpdates(
    JNIEnv* env,
    jobject thiz,
    jobject request,      // TencentLocationRequest
    jobject listener      // TencentLocationListener
) {
    LOGI("TencentLocationManager.requestLocationUpdates hooked");
    
    // Wrap the listener with our hooking proxy
    // Or modify request parameters
    
    // For now, just log - full implementation needs listener proxy
}

// Hook: TencentLocation.getLatitude()
extern "C" JNIEXPORT jdouble JNICALL hook_tencentGetLatitude(JNIEnv* env, jobject thiz) {
    LOGI("TencentLocation.getLatitude -> %.6f", mockLat);
    return mockLat;
}

// Hook: TencentLocation.getLongitude()
extern "C" JNIEXPORT jdouble JNICALL hook_tencentGetLongitude(JNIEnv* env, jobject thiz) {
    LOGI("TencentLocation.getLongitude -> %.6f", mockLng);
    return mockLng;
}

bool initTencentHooks(JNIEnv* env) {
    LOGI("Initializing Tencent Location SDK hooks...");
    
    // Check if Tencent SDK is present in this app
    jclass tencentManagerClass = env->FindClass("com/tencent/map/geolocation/TencentLocationManager");
    if (!tencentManagerClass) {
        LOGI("TencentLocationManager not found - app doesn't use Tencent SDK");
        return true; // Not an error, just not used
    }
    
    LOGI("TencentLocationManager found - registering hooks");
    
    // TODO: Register YAHFA hooks for:
    // - TencentLocationManager.requestLocationUpdates
    // - TencentLocationManager.getLastKnownLocation
    // - TencentLocationListener.onLocationChanged
    // - TencentLocation.getLatitude/getLongitude/getAccuracy/etc
    
    return true;
}

} // namespace ghostloc
