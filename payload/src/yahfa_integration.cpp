// YAHFA Integration - Hook registration
// Uses YAHFA's HookMain.backupAndHook() API

#include <jni.h>
#include <android/log.h>
#include <cstring>

#define LOG_TAG "GhostLocYAHFA"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace ghostloc {

// Load configuration
extern bool loadConfig();

// YAHFA Hook registration helper
class YAHFAHooker {
public:
    JNIEnv* env;
    jclass hookMainClass;
    jmethodID backupAndHookMethod;
    jmethodID findMethodNative;
    
    YAHFAHooker(JNIEnv* e) : env(e), hookMainClass(nullptr), 
        backupAndHookMethod(nullptr), findMethodNative(nullptr) {
        
        // Find YAHFA HookMain class
        hookMainClass = env->FindClass("lab/galaxy/yahfa/HookMain");
        if (!hookMainClass) {
            LOGE("YAHFA HookMain not found - is YAHFA loaded?");
            return;
        }
        
        // Get backupAndHook method
        backupAndHookMethod = env->GetStaticMethodID(
            hookMainClass, "backupAndHook",
            "(Ljava/lang/Object;Ljava/lang/reflect/Method;Ljava/lang/reflect/Method;)V"
        );
        
        // Get findMethodNative
        findMethodNative = env->GetStaticMethodID(
            hookMainClass, "findMethodNative",
            "(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;)Ljava/lang/Object;"
        );
        
        if (!backupAndHookMethod) {
            LOGE("backupAndHook not found");
        }
        if (!findMethodNative) {
            LOGE("findMethodNative not found");
        }
    }
    
    bool isValid() const {
        return hookMainClass != nullptr && backupAndHookMethod != nullptr;
    }
    
    // Find target method using YAHFA
    jobject findTargetMethod(const char* className, const char* methodName, const char* sig) {
        jclass targetClass = env->FindClass(className);
        if (!targetClass) {
            LOGE("Target class not found: %s", className);
            return nullptr;
        }
        
        jstring jMethodName = env->NewStringUTF(methodName);
        jstring jSig = env->NewStringUTF(sig);
        
        jobject method = env->CallStaticObjectMethod(
            hookMainClass, findMethodNative,
            targetClass, jMethodName, jSig
        );
        
        env->DeleteLocalRef(jMethodName);
        env->DeleteLocalRef(jSig);
        env->DeleteLocalRef(targetClass);
        
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
            LOGE("Exception finding method %s.%s", className, methodName);
            return nullptr;
        }
        
        return method;
    }
    
    // Register a hook
    bool hookMethod(
        const char* targetClassName,
        const char* targetMethodName,
        const char* targetSig,
        const char* hookClassName,
        const char* hookMethodName,
        const char* hookSig
    ) {
        if (!isValid()) {
            LOGE("YAHFA not properly initialized");
            return false;
        }
        
        // Find target method
        jobject target = findTargetMethod(targetClassName, targetMethodName, targetSig);
        if (!target) {
            // Method not found - target app may not use this API
            LOGI("Method not found (may not be used): %s.%s", targetClassName, targetMethodName);
            return true; // Not a failure, just not applicable
        }
        
        // Find hook method
        jclass hookClass = env->FindClass(hookClassName);
        if (!hookClass) {
            LOGE("Hook class not found: %s", hookClassName);
            return false;
        }
        
        jmethodID hookMethod = env->GetStaticMethodID(hookClass, hookMethodName, hookSig);
        if (!hookMethod) {
            LOGE("Hook method not found: %s.%s", hookClassName, hookMethodName);
            env->DeleteLocalRef(hookClass);
            return false;
        }
        
        // Convert to Method object
        jobject hookMethodObj = env->ToReflectedMethod(hookClass, hookMethod, true);
        if (!hookMethodObj) {
            LOGE("Failed to reflect hook method");
            env->DeleteLocalRef(hookClass);
            return false;
        }
        
        // Call YAHFA backupAndHook
        env->CallStaticVoidMethod(hookMainClass, backupAndHookMethod, 
                                  target, hookMethodObj, nullptr);
        
        env->DeleteLocalRef(target);
        env->DeleteLocalRef(hookClass);
        env->DeleteLocalRef(hookMethodObj);
        
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
            LOGE("Exception hooking %s.%s", targetClassName, targetMethodName);
            return false;
        }
        
        LOGI("Successfully hooked %s.%s", targetClassName, targetMethodName);
        return true;
    }
};

// Register all LocationManager hooks
bool registerLocationHooks(JNIEnv* env, YAHFAHooker& hooker) {
    LOGI("Registering LocationManager hooks...");
    
    bool ok = true;
    
    // Hook LocationManager.getLastKnownLocation
    ok &= hooker.hookMethod(
        "android/location/LocationManager",
        "getLastKnownLocation",
        "(Ljava/lang/String;)Landroid/location/Location;",
        "com/ghostlocation/payload/HookEntry",
        "hook_getLastKnownLocation",
        "(Landroid/location/LocationManager;Ljava/lang/String;)Landroid/location/Location;"
    );
    
    // Hook Location.isFromMockProvider
    ok &= hooker.hookMethod(
        "android/location/Location",
        "isFromMockProvider",
        "()Z",
        "com/ghostlocation/payload/HookEntry",
        "hook_isFromMockProvider",
        "(Landroid/location/Location;)Z"
    );
    
    // Hook Location.getLatitude
    ok &= hooker.hookMethod(
        "android/location/Location",
        "getLatitude",
        "()D",
        "com/ghostlocation/payload/HookEntry",
        "hook_getLatitude",
        "(Landroid/location/Location;)D"
    );
    
    // Hook Location.getLongitude
    ok &= hooker.hookMethod(
        "android/location/Location",
        "getLongitude",
        "()D",
        "com/ghostlocation/payload/HookEntry",
        "hook_getLongitude",
        "(Landroid/location/Location;)D"
    );
    
    // Hook Location.getAccuracy
    ok &= hooker.hookMethod(
        "android/location/Location",
        "getAccuracy",
        "()F",
        "com/ghostlocation/payload/HookEntry",
        "hook_getAccuracy",
        "(Landroid/location/Location;)F"
    );
    
    return ok;
}

// Register AMap hooks
bool registerAMapHooks(JNIEnv* env, YAHFAHooker& hooker) {
    LOGI("Registering AMap hooks...");
    
    // Check if AMap is present
    jclass amapClass = env->FindClass("com/amap/api/location/AMapLocation");
    if (!amapClass) {
        LOGI("AMap not found in target");
        return true;
    }
    env->DeleteLocalRef(amapClass);
    
    bool ok = true;
    
    // Hook AMapLocation.getLatitude
    ok &= hooker.hookMethod(
        "com/amap/api/location/AMapLocation",
        "getLatitude",
        "()D",
        "com/ghostlocation/payload/HookEntry",
        "hook_amapGetLatitude",
        "(Lcom/amap/api/location/AMapLocation;)D"
    );
    
    // Hook AMapLocation.getLongitude
    ok &= hooker.hookMethod(
        "com/amap/api/location/AMapLocation",
        "getLongitude",
        "()D",
        "com/ghostlocation/payload/HookEntry",
        "hook_amapGetLongitude",
        "(Lcom/amap/api/location/AMapLocation;)D"
    );
    
    return ok;
}

// Register Tencent hooks
bool registerTencentHooks(JNIEnv* env, YAHFAHooker& hooker) {
    LOGI("Registering Tencent hooks...");
    
    jclass tencentClass = env->FindClass("com/tencent/map/geolocation/TencentLocation");
    if (!tencentClass) {
        LOGI("Tencent SDK not found in target");
        return true;
    }
    env->DeleteLocalRef(tencentClass);
    
    bool ok = true;
    
    // Hook TencentLocation.getLatitude
    ok &= hooker.hookMethod(
        "com/tencent/map/geolocation/TencentLocation",
        "getLatitude",
        "()D",
        "com/ghostlocation/payload/HookEntry",
        "hook_tencentGetLatitude",
        "(Lcom/tencent/map/geolocation/TencentLocation;)D"
    );
    
    // Hook TencentLocation.getLongitude
    ok &= hooker.hookMethod(
        "com/tencent/map/geolocation/TencentLocation",
        "getLongitude",
        "()D",
        "com/ghostlocation/payload/HookEntry",
        "hook_tencentGetLongitude",
        "(Lcom/tencent/map/geolocation/TencentLocation;)D"
    );
    
    return ok;
}

// Register cell tower hooks
bool registerCellHooks(JNIEnv* env, YAHFAHooker& hooker) {
    LOGI("Registering cell tower hooks...");
    
    bool ok = true;
    
    // Hook TelephonyManager.getAllCellInfo
    ok &= hooker.hookMethod(
        "android/telephony/TelephonyManager",
        "getAllCellInfo",
        "()Ljava/util/List;",
        "com/ghostlocation/payload/HookEntry",
        "hook_getAllCellInfo",
        "(Landroid/telephony/TelephonyManager;)Ljava/util/List;"
    );
    
    // Hook getNetworkOperator
    ok &= hooker.hookMethod(
        "android/telephony/TelephonyManager",
        "getNetworkOperator",
        "()Ljava/lang/String;",
        "com/ghostlocation/payload/HookEntry",
        "hook_getNetworkOperator",
        "(Landroid/telephony/TelephonyManager;)Ljava/lang/String;"
    );
    
    return ok;
}

// Register WiFi hooks
bool registerWifiHooks(JNIEnv* env, YAHFAHooker& hooker) {
    LOGI("Registering WiFi hooks...");
    
    bool ok = true;
    
    // Hook WifiInfo.getBSSID
    ok &= hooker.hookMethod(
        "android/net/wifi/WifiInfo",
        "getBSSID",
        "()Ljava/lang/String;",
        "com/ghostlocation/payload/HookEntry",
        "hook_getBSSID",
        "(Landroid/net/wifi/WifiInfo;)Ljava/lang/String;"
    );
    
    return ok;
}

// Main registration entry
bool registerAllHooks(JNIEnv* env) {
    LOGI("Registering all hooks via YAHFA...");
    
    YAHFAHooker hooker(env);
    if (!hooker.isValid()) {
        LOGE("YAHFA not available");
        return false;
    }
    
    bool ok = true;
    ok &= registerLocationHooks(env, hooker);
    ok &= registerAMapHooks(env, hooker);
    ok &= registerTencentHooks(env, hooker);
    ok &= registerCellHooks(env, hooker);
    ok &= registerWifiHooks(env, hooker);
    
    LOGI("Hook registration %s", ok ? "completed" : "partially failed");
    return ok;
}

} // namespace ghostloc
