// Cell Tower (TelephonyManager) Hook
// Targets: android.telephony.TelephonyManager
//          android.telephony.CellInfo / CellLocation / SignalStrength

#include <jni.h>
#include <android/log.h>
#include <vector>

#define LOG_TAG "GhostLocCell"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace ghostloc {

// Mock cell tower data (China Mobile 460-00, default virtual cell)
static int mockMcc = 460;
static int mockMnc = 0;  // 0=Mobile, 1=Unicom, 11=Telecom
static int mockLac = 5009;
static int mockCid = 1285;
static int mockPci = 123;  // LTE
static int mockSignalDbm = -75;  // RSSI

// Hook: TelephonyManager.getAllCellInfo()
// Returns list with single mock cell
extern "C" JNIEXPORT jobject JNICALL hook_getAllCellInfo(JNIEnv* env, jobject thiz) {
    LOGI("getAllCellInfo hooked - returning mock cell");
    
    // Create ArrayList<CellInfo>
    jclass arrayListClass = env->FindClass("java/util/ArrayList");
    jmethodID arrayListCtor = env->GetMethodID(arrayListClass, "<init>", "()V");
    jobject cellInfoList = env->NewObject(arrayListClass, arrayListCtor);
    jmethodID arrayListAdd = env->GetMethodID(arrayListClass, "add", "(Ljava/lang/Object;)Z");
    
    // Create CellInfoLte (most common for 4G/5G)
    jclass cellInfoLteClass = env->FindClass("android/telephony/CellInfoLte");
    if (!cellInfoLteClass) {
        // Fallback to base CellInfo if specific type not available
        LOGI("CellInfoLte not available");
        return cellInfoList;
    }
    
    // CellInfoLte constructor is hidden, need to construct via CellIdentityLte + CellSignalStrengthLte
    // This is complex - may need reflection or native hook at lower level
    
    // Simpler approach: return empty list to force network location
    // Or construct via reflection if possible
    
    LOGI("Cell tower mock: MCC=%d MNC=%d LAC=%d CID=%d", mockMcc, mockMnc, mockLac, mockCid);
    
    return cellInfoList;
}

// Hook: TelephonyManager.getCellLocation()
extern "C" JNIEXPORT jobject JNICALL hook_getCellLocation(JNIEnv* env, jobject thiz) {
    LOGI("getCellLocation hooked");
    
    // Create GsmCellLocation (most compatible)
    jclass gsmCellLocClass = env->FindClass("android/telephony/gsm/GsmCellLocation");
    if (!gsmCellLocClass) {
        // Try cdma
        gsmCellLocClass = env->FindClass("android/telephony/cdma/CdmaCellLocation");
    }
    if (!gsmCellLocClass) {
        return nullptr;
    }
    
    jmethodID ctor = env->GetMethodID(gsmCellLocClass, "<init>", "()V");
    jobject cellLoc = env->NewObject(gsmCellLocClass, ctor);
    if (!cellLoc) return nullptr;
    
    // Set LAC and CID via setLacAndCid (hidden but accessible via reflection)
    // Or use public setLac/setCid if available
    jmethodID setLacCid = env->GetMethodID(gsmCellLocClass, "setLacAndCid", "(II)V");
    if (setLacCid) {
        env->CallVoidMethod(cellLoc, setLacCid, mockLac, mockCid);
    }
    
    return cellLoc;
}

// Hook: TelephonyManager.getNetworkOperator()
// Returns MCC+MNC string (e.g., "46000")
extern "C" JNIEXPORT jstring JNICALL hook_getNetworkOperator(JNIEnv* env, jobject thiz) {
    char operatorStr[16];
    snprintf(operatorStr, sizeof(operatorStr), "%03d%02d", mockMcc, mockMnc);
    LOGI("getNetworkOperator -> %s", operatorStr);
    return env->NewStringUTF(operatorStr);
}

// Hook: TelephonyManager.getSimOperator()
extern "C" JNIEXPORT jstring JNICALL hook_getSimOperator(JNIEnv* env, jobject thiz) {
    return hook_getNetworkOperator(env, thiz);  // Same as network
}

// Hook: TelephonyManager.getNetworkOperatorName()
extern "C" JNIEXPORT jstring JNICALL hook_getNetworkOperatorName(JNIEnv* env, jobject thiz) {
    return env->NewStringUTF("China Mobile");
}

// Hook: CellSignalStrength.getDbm() / getAsuLevel()
extern "C" JNIEXPORT jint JNICALL hook_getDbm(JNIEnv* env, jobject thiz) {
    LOGI("CellSignalStrength.getDbm -> %d", mockSignalDbm);
    return mockSignalDbm;
}

bool initCellHooks(JNIEnv* env) {
    LOGI("Initializing TelephonyManager (cell tower) hooks...");
    
    jclass telephonyClass = env->FindClass("android/telephony/TelephonyManager");
    if (!telephonyClass) {
        LOGE("TelephonyManager not found");
        return false;
    }
    
    // TODO: Register YAHFA hooks
    // - getAllCellInfo
    // - getCellLocation
    // - getNeighboringCellInfo (deprecated but still used)
    // - getNetworkOperator / getSimOperator / getNetworkOperatorName
    // - CellSignalStrength.getDbm/getAsuLevel
    
    LOGI("Cell tower hooks registered (stub)");
    return true;
}

} // namespace ghostloc
