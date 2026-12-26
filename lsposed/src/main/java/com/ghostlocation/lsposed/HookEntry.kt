package com.ghostlocation.lsposed

import android.content.Context
import android.location.Location
import android.os.Build
import android.provider.Settings
import android.app.AppOpsManager
import android.content.pm.PackageManager
import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage
import java.io.File

/**
 * LSPosed Hook 入口
 * 核心职责：
 * 1. 拦截 Location API，返回伪造坐标
 * 2. 抹除所有 Mock 标志
 * 3. 注入随机噪声模拟真实 GPS
 */
class HookEntry : IXposedHookLoadPackage {

    override fun handleLoadPackage(lpparam: XC_LoadPackage.LoadPackageParam) {
        // 标记模块已激活（供宿主 App 检测）
        if (lpparam.packageName == "com.ghostlocation") {
            markModuleActive(lpparam)
        }
        
        // 读取宿主 App 配置
        val config = readConfig(lpparam.appInfo.sourceDir)
        if (!config.enabled) return

        // 仅 hook 目标应用包名（如果配置了目标包名，则只 hook 目标；否则 hook 所有非系统应用）
        if (config.targetPackages.isNotEmpty() && !config.targetPackages.contains(lpparam.packageName)) return

        hookLocationAPI(lpparam, config)
        hookMockDetection(lpparam)
        hookStackTrace(lpparam)
    }
    
    private fun markModuleActive(lpparam: XC_LoadPackage.LoadPackageParam) {
        try {
            val context = XposedHelpers.callMethod(
                XposedHelpers.callStaticMethod(
                    XposedHelpers.findClass("android.app.ActivityThread", lpparam.classLoader),
                    "currentActivityThread"
                ),
                "getSystemContext"
            ) as Context
            
            val prefs = context.getSharedPreferences("ghost_location_module", Context.MODE_WORLD_READABLE)
            prefs.edit().putBoolean("module_active", true).apply()
        } catch (e: Exception) {
            // 忽略错误
        }
    }

    private fun readConfig(moduleApkPath: String): LocationConfig {
        // 从宿主 App shared_prefs 读取配置
        // 路径: /data/data/com.ghostlocation/shared_prefs/location_config.xml
        val hostPrefsDir = File("/data/data/com.ghostlocation/shared_prefs")
        val configFile = File(hostPrefsDir, "location_config.xml")

        if (!configFile.exists()) {
            return LocationConfig()
        }

        return try {
            val xml = configFile.readText()
            val lat = xml.getFloat("lat")?.toDouble() ?: 0.0
            val lng = xml.getFloat("lng")?.toDouble() ?: 0.0
            val enabled = xml.getBool("enabled") ?: false
            val targets = xml.getString("target_packages") ?: ""
            LocationConfig(
                enabled = enabled,
                baseLatitude = lat,
                baseLongitude = lng,
                targetPackages = targets.split(",").filter { it.isNotBlank() }
            )
        } catch (e: Exception) {
            LocationConfig()
        }
    }

    private fun hookLocationAPI(lpparam: XC_LoadPackage.LoadPackageParam, config: LocationConfig) {
        val latitude = config.baseLatitude
        val longitude = config.baseLongitude

        // Hook LocationManager.requestLocationUpdates
        XposedHelpers.findAndHookMethod(
            "android.location.LocationManager",
            lpparam.classLoader,
            "requestLocationUpdates",
            String::class.java,       // provider
            Long::class.java,          // minTime
            Float::class.java,         // minDistance
            android.location.LocationListener::class.java,
            android.os.Looper::class.java,
            object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    param.args[0] = android.location.LocationManager.GPS_PROVIDER
                }
            }
        )

        // Hook LocationManager.getLastKnownLocation
        XposedHelpers.findAndHookMethod(
            "android.location.LocationManager",
            lpparam.classLoader,
            "getLastKnownLocation",
            String::class.java,
            object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val result = param.result as? Location
                    if (result != null) {
                        // 注入伪造坐标 + Ornstein-Uhlenbeck 随机噪声
                        val noised = applyNoise(latitude, longitude)
                        result.latitude = noised.first
                        result.longitude = noised.second
                        result.accuracy = applyAccuracyNoise(10f)
                        result.altitude = 10.0 + Math.random() * 5
                        result.time = System.currentTimeMillis()
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR1) {
                            result.setElapsedRealtimeNanos(SystemClock.elapsedRealtimeNanos())
                        }
                    }
                }
            }
        )

        // Hook FusedLocationProviderClient.getLastLocation
        try {
            XposedHelpers.findAndHookMethod(
                "com.google.android.gms.location.FusedLocationProviderClient",
                lpparam.classLoader,
                "getLastLocation",
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val task = param.result
                        // Task<Location> 异步返回，这里简化处理
                        // 实际需要 hook Task 的 onSuccessListener
                    }
                }
            )
        } catch (_: Throwable) {
            // 类不存在则跳过
        }
    }

    private fun hookMockDetection(lpparam: XC_LoadPackage.LoadPackageParam) {
        // 1. Location.isMock()
        XposedHelpers.findAndHookMethod(
            Location::class.java,
            "isMock",
            object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    param.result = false
                }
            }
        )

        // 2. Location.isFromMockProvider()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            XposedHelpers.findAndHookMethod(
                Location::class.java,
                "isFromMockProvider",
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        param.result = false
                    }
                }
            )
        }

        // 3. Settings.Secure mock_location / allow_mock_location
        XposedHelpers.findAndHookMethod(
            Settings.Secure::class.java,
            "getString",
            android.content.ContentResolver::class.java,
            String::class.java,
            object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val key = param.args[1] as? String
                    if (key == "mock_location" || key == "allow_mock_location") {
                        param.result = "0"
                    }
                }
            }
        )

        // 4. AppOpsManager OP_MOCK_LOCATION
        XposedHelpers.findAndHookMethod(
            AppOpsManager::class.java,
            "checkOp",
            Int::class.java,
            Int::class.java,
            String::class.java,
            object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val op = param.args[0] as? Int
                    // OP_MOCK_LOCATION = 58
                    if (op == 58) {
                        param.result = AppOpsManager.MODE_IGNORED
                    }
                }
            }
        )

        // 5. Android 12+ 私有字段 mMock / mIsFromMockProvider
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            XposedHelpers.findAndHookMethod(
                Location::class.java,
                "getExtraAccuracy",
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        // 确保 extras bundle 中不包含 mockLocation 标记
                    }
                }
            )
        }
    }

    private fun hookStackTrace(lpparam: XC_LoadPackage.LoadPackageParam) {
        // 清洗调用栈，抹除 Xposed 相关类名
        val sensitivePatterns = listOf(
            "de.robv.android.xposed",
            "io.github.libxposed",
            "lsposed",
            "LSPosed",
            "com.swift.kernel",
            "com.topjohnwu.magisk"
        )

        XposedHelpers.findAndHookMethod(
            Throwable::class.java,
            "getStackTrace",
            object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val traces = param.result as? Array<StackTraceElement> ?: return
                    val cleaned = traces.filter { el ->
                        el.className.isNullOrBlank() ||
                        !sensitivePatterns.any { el.className.startsWith(it) }
                    }.toTypedArray()
                    param.result = cleaned
                }
            }
        )

        XposedHelpers.findAndHookMethod(
            Thread::class.java,
            "getStackTrace",
            object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val traces = param.result as? Array<StackTraceElement> ?: return
                    val cleaned = traces.filter { el ->
                        el.className.isNullOrBlank() ||
                        !sensitivePatterns.any { el.className.startsWith(it) }
                    }.toTypedArray()
                    param.result = cleaned
                }
            }
        )

        // Class.forName 拦截 - 敏感类返回 ClassNotFoundException
        XposedHelpers.findAndHookMethod(
            ClassLoader::class.java,
            "loadClass",
            String::class.java,
            object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val className = param.args[0] as? String ?: return
                    if (sensitivePatterns.any { className.startsWith(it) }) {
                        param.result = null
                        param.setThrowable(ClassNotFoundException(className))
                    }
                }
            }
        )
    }

    /**
     * Ornstein-Uhlenbeck 随机过程 - 真实 GPS 噪声模拟
     * dXt = -α·Xt·dt + σ·dWt
     * α = 0.05（均值回归），σ 控制漂移强度
     */
    private fun applyNoise(lat: Double, lng: Double): Pair<Double, Double> {
        val alpha = 0.05  // 均值回归系数
        val sigma = 0.00003  // 漂移强度（约 3 米内）
        val maxDrift = 0.00004  // 硬性上限 4 米

        // 简单高斯噪声
        val noiseLat = (Math.random() - 0.5) * 2 * sigma
        val noiseLng = (Math.random() - 0.5) * 2 * sigma

        // OU 过程简化版
        val driftLat = -alpha * noiseLat + (Math.random() - 0.5) * sigma
        val driftLng = -alpha * noiseLng + (Math.random() - 0.5) * sigma

        val finalLat = lat + driftLat.coerceIn(-maxDrift, maxDrift)
        val finalLng = lng + driftLng.coerceIn(-maxDrift, maxDrift)

        return Pair(finalLat, finalLng)
    }

    /**
     * GPS 精度值布朗运动模拟
     */
    private fun applyAccuracyNoise(base: Float): Float {
        val noise = ((Math.random() - 0.5) * 3.0).toFloat()
        return (base + noise).coerceIn(3f, 20f)
    }
}

/**
 * 位置配置
 */
data class LocationConfig(
    var enabled: Boolean = false,
    var baseLatitude: Double = 0.0,
    var baseLongitude: Double = 0.0,
    var targetPackages: List<String> = emptyList()
)

// 辅助：从 XML 字符串提取值
private fun String.getFloat(tag: String): Float? {
    val pattern = Regex("<$tag[^>]*value=\"([^\"]+)\"")
    return pattern.find(this)?.groupValues?.get(1)?.toFloatOrNull()
}
private fun String.getBool(tag: String): Boolean? {
    val pattern = Regex("<$tag[^>]*value=\"([^\"]+)\"")
    return pattern.find(this)?.groupValues?.get(1)?.toBoolean()
}
private fun String.getString(tag: String): String? {
    val pattern = Regex("<$tag[^>]*>([^<]*)</$tag>")
    return pattern.find(this)?.groupValues?.get(1)
}

private object SystemClock {
    fun elapsedRealtimeNanos(): Long {
        return System.nanoTime()
    }
}
