// AMap (高德) Location SDK Hook
// Targets: com.amap.api.location.AMapLocationClient
//          com.amap.api.location.AMapLocationListener

#include <jni.h>
#include <android/log.h>

#define LOG_TAG "GhostLocAmap"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace ghostloc {

extern double mockLat;
extern double mockLng;
extern float mockAccuracy;
extern bool mockEnabled;

// AMap uses AMapLocation class with extensive fields
// Hook strategy: intercept onLocationChanged callback and modify AMapLocation

// Hook: AMapLocationListener.onLocationChanged(AMapLocation location)
extern "C" JNIEXPORT void JNICALL hook_amapOnLocationChanged(
    JNIEnv* env,
    jobject thiz,
    jobject location  // AMapLocation
) {
    if (!mockEnabled || !location) return;
    
    LOGI("AMapLocationListener.onLocationChanged hooked");
    
    jclass amapLocationClass = env->GetObjectClass(location);
    if (!amapLocationClass) return;
    
    // AMapLocation has setLatitude/setLongitude (inherited from Location)
    jmethodID setLat = env->GetMethodID(amapLocationClass, "setLatitude", "(D)V");
    jmethodID setLng = env->GetMethodID(amapLocationClass, "setLongitude", "(D)V");
    jmethodID setAccuracy = env->GetMethodID(amapLocationClass, "setAccuracy", "(F)V");
    
    if (setLat) env->CallVoidMethod(location, setLat, mockLat);
    if (setLng) env->CallVoidMethod(location, setLng, mockLng);
    if (setAccuracy) env->CallVoidMethod(location, setAccuracy, mockAccuracy);
    
    LOGI("Modified AMapLocation to %.6f, %.6f", mockLat, mockLng);
}

// Hook: AMapLocationClient.getLastKnownLocation()
extern "C" JNIEXPORT jobject JNICALL hook_amapGetLastKnownLocation(
    JNIEnv* env,
    jobject thiz
) {
    LOGI("AMapLocationClient.getLastKnownLocation hooked");
    // Return null to force location request path
    return nullptr;
}

// Hook: AMapLocation.getLatitude()
extern "C" JNIEXPORT jdouble JNICALL hook_amapGetLatitude(JNIEnv* env, jobject thiz) {
    LOGI("AMapLocation.getLatitude -> %.6f", mockLat);
    return mockLat;
}

// Hook: AMapLocation.getLongitude()
extern "C" JNIEXPORT jdouble JNICALL hook_amapGetLongitude(JNIEnv* env, jobject thiz) {
    LOGI("AMapLocation.getLongitude -> %.6f", mockLng);
    return mockLng;
}

// Hook: AMapLocation.getAccuracy()
extern "C" JNIEXPORT jfloat JNICALL hook_amapGetAccuracy(JNIEnv* env, jobject thiz) {
    return mockAccuracy;
}

// Hook: AMapLocation.getAddress() - return mock address
extern "C" JNIEXPORT jstring JNICALL hook_amapGetAddress(JNIEnv* env, jobject thiz) {
    // Return empty or mock address string
    return env->NewStringUTF("");
}

bool initAmapHooks(JNIEnv* env) {
    LOGI("Initializing AMap Location SDK hooks...");
    
    jclass amapClientClass = env->FindClass("com/amap/api/location/AMapLocationClient");
    if (!amapClientClass) {
        LOGI("AMapLocationClient not found - app doesn't use AMap SDK");
        return true;
    }
    
    LOGI("AMapLocationClient found - registering hooks");
    
    // TODO: Register YAHFA hooks
    // - AMapLocationClient.startLocation (to intercept)
    // - AMapLocationListener.onLocationChanged
    // - AMapLocation.getLatitude/getLongitude/getAccuracy/getAddress
    
    return true;
}

} // namespace ghostloc
