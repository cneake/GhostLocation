// WiFi (WifiManager) Hook
// Targets: android.net.wifi.WifiManager
//          android.net.wifi.WifiInfo / ScanResult

#include <jni.h>
#include <android/log.h>
#include <cstring>

#define LOG_TAG "GhostLocWifi"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace ghostloc {

// Mock WiFi data
static const char* mockBssid = "aa:bb:cc:dd:ee:ff";
static const char* mockSsid = "MockWiFi";
static int mockRssi = -45;  // Strong signal

// Hook: WifiManager.getScanResults()
// Returns list with single mock AP
extern "C" JNIEXPORT jobject JNICALL hook_getScanResults(JNIEnv* env, jobject thiz) {
    LOGI("getScanResults hooked - returning mock WiFi");
    
    // Create ArrayList<ScanResult>
    jclass arrayListClass = env->FindClass("java/util/ArrayList");
    jmethodID arrayListCtor = env->GetMethodID(arrayListClass, "<init>", "()V");
    jobject scanResults = env->NewObject(arrayListClass, arrayListCtor);
    jmethodID arrayListAdd = env->GetMethodID(arrayListClass, "add", "(Ljava/lang/Object;)Z");
    
    // ScanResult has no public constructor - need to create via reflection
    // or return empty list
    
    // For now, return empty list to avoid crash
    // Full implementation needs ScanResult construction via reflection
    
    return scanResults;
}

// Hook: WifiManager.getConnectionInfo()
// Returns WifiInfo with mock BSSID
extern "C" JNIEXPORT jobject JNICALL hook_getConnectionInfo(JNIEnv* env, jobject thiz) {
    LOGI("getConnectionInfo hooked");
    
    // Get original WifiInfo
    // Then modify BSSID/SSID via reflection (fields are private)
    
    // Or construct new WifiInfo - but no public constructor
    
    // Return null to indicate no connection
    // Many apps will fallback to cell/GPS in this case
    return nullptr;
}

// Hook: WifiInfo.getBSSID()
extern "C" JNIEXPORT jstring JNICALL hook_getBSSID(JNIEnv* env, jobject thiz) {
    LOGI("WifiInfo.getBSSID -> %s", mockBssid);
    return env->NewStringUTF(mockBssid);
}

// Hook: WifiInfo.getSSID()
extern "C" JNIEXPORT jstring JNICALL hook_getSSID(JNIEnv* env, jobject thiz) {
    LOGI("WifiInfo.getSSID -> %s", mockSsid);
    return env->NewStringUTF(mockSsid);
}

// Hook: WifiInfo.getRssi()
extern "C" JNIEXPORT jint JNICALL hook_getRssi(JNIEnv* env, jobject thiz) {
    LOGI("WifiInfo.getRssi -> %d", mockRssi);
    return mockRssi;
}

bool initWifiHooks(JNIEnv* env) {
    LOGI("Initializing WifiManager hooks...");
    
    jclass wifiManagerClass = env->FindClass("android/net/wifi/WifiManager");
    if (!wifiManagerClass) {
        LOGE("WifiManager not found");
        return false;
    }
    
    // TODO: Register YAHFA hooks
    // - getScanResults
    // - getConnectionInfo
    // - WifiInfo.getBSSID/getSSID/getRssi
    
    LOGI("WiFi hooks registered (stub)");
    return true;
}

} // namespace ghostloc
