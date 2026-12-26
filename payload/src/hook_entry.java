// Java Hook Entry Class
// This class contains the static hook methods that YAHFA will call
// Must be in the payload's Java class path

package com.ghostlocation.payload;

import android.location.Location;
import android.location.LocationManager;
import android.telephony.TelephonyManager;
import android.net.wifi.WifiInfo;
import java.util.List;

/**
 * Hook entry points for YAHFA.
 * These methods are called by YAHFA when the target methods are invoked.
 */
public class HookEntry {
    
    // ===== LocationManager Hooks =====
    
    public static Location hook_getLastKnownLocation(LocationManager thiz, String provider) {
        // Call native implementation
        return native_getLastKnownLocation(thiz, provider);
    }
    
    public static boolean hook_isFromMockProvider(Location thiz) {
        return native_isFromMockProvider(thiz);
    }
    
    public static double hook_getLatitude(Location thiz) {
        return native_getLatitude(thiz);
    }
    
    public static double hook_getLongitude(Location thiz) {
        return native_getLongitude(thiz);
    }
    
    public static float hook_getAccuracy(Location thiz) {
        return native_getAccuracy(thiz);
    }
    
    // ===== AMap Hooks =====
    
    public static double hook_amapGetLatitude(Object thiz) {
        // Object is AMapLocation
        return native_amapGetLatitude(thiz);
    }
    
    public static double hook_amapGetLongitude(Object thiz) {
        return native_amapGetLongitude(thiz);
    }
    
    // ===== Tencent Hooks =====
    
    public static double hook_tencentGetLatitude(Object thiz) {
        return native_tencentGetLatitude(thiz);
    }
    
    public static double hook_tencentGetLongitude(Object thiz) {
        return native_tencentGetLongitude(thiz);
    }
    
    // ===== Cell Tower Hooks =====
    
    public static List hook_getAllCellInfo(TelephonyManager thiz) {
        return native_getAllCellInfo(thiz);
    }
    
    public static String hook_getNetworkOperator(TelephonyManager thiz) {
        return native_getNetworkOperator(thiz);
    }
    
    // ===== WiFi Hooks =====
    
    public static String hook_getBSSID(WifiInfo thiz) {
        return native_getBSSID(thiz);
    }
    
    public static String hook_getSSID(WifiInfo thiz) {
        return native_getSSID(thiz);
    }
    
    // ===== Native Methods =====
    
    private static native Location native_getLastKnownLocation(LocationManager thiz, String provider);
    private static native boolean native_isFromMockProvider(Location thiz);
    private static native double native_getLatitude(Location thiz);
    private static native double native_getLongitude(Location thiz);
    private static native float native_getAccuracy(Location thiz);
    
    private static native double native_amapGetLatitude(Object thiz);
    private static native double native_amapGetLongitude(Object thiz);
    
    private static native double native_tencentGetLatitude(Object thiz);
    private static native double native_tencentGetLongitude(Object thiz);
    
    private static native List native_getAllCellInfo(TelephonyManager thiz);
    private static native String native_getNetworkOperator(TelephonyManager thiz);
    
    private static native String native_getBSSID(WifiInfo thiz);
    private static native String native_getSSID(WifiInfo thiz);
    
    static {
        // Load the native payload library
        System.loadLibrary("ghostloc_payload");
    }
}
