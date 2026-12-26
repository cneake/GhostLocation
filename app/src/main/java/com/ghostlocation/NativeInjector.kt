package com.ghostlocation

import android.content.Context
import android.util.Log
import java.io.File
import java.io.FileOutputStream

/**
 * Native ptrace injector for NoRoot mode.
 * Bridges to libghostloc_injector_lib.so
 */
object NativeInjector {
    private const val TAG = "NativeInjector"
    private const val PAYLOAD_ASSET = "libghostloc_payload.so"
    private const val PAYLOAD_TARGET_PATH = "/data/local/tmp/libghostloc_payload.so"
    private const val CONFIG_PATH = "/data/local/tmp/ghostloc_config.txt"

    private var context: Context? = null
    private var lastLat: Double = 0.0
    private var lastLng: Double = 0.0
    private var lastAcc: Float = 5.0f

    /**
     * Initialize with application context (call from Application.onCreate or Activity)
     */
    fun init(ctx: Context) {
        context = ctx.applicationContext
    }

    init {
        Thread {
            try {
                System.loadLibrary("ghostloc_injector_lib")
                Log.i(TAG, "Loaded ghostloc_injector_lib")
            } catch (e: UnsatisfiedLinkError) {
                Log.e(TAG, "Failed to load library: ${e.message}")
            }
        }.start()
    }

    /**
     * Check if ptrace is available (YAMA/SELinux gate check)
     * @return true if ptrace injection should work
     */
    external fun isPtraceAvailable(): Boolean

    /**
     * Update mock coordinates (call this before inject() to set target location)
     * These values are saved to CONFIG_PATH before injection
     */
    fun updateMockConfig(lat: Double, lng: Double, accuracy: Float = 5.0f) {
        lastLat = lat
        lastLng = lng
        lastAcc = accuracy
        Log.i(TAG, "Mock config updated: $lat, $lng acc=$accuracy")
    }

    /**
     * Save mock config to /data/local/tmp/ghostloc_config.txt
     * Payload reads this file on load
     */
    private fun saveMockConfig(): Boolean {
        return try {
            val cmd = """echo "lat=$lastLat\nlng=$lastLng\nacc=$lastAcc\n" > $CONFIG_PATH && chmod 644 $CONFIG_PATH"""
            Runtime.getRuntime().exec(arrayOf("sh", "-c", cmd)).waitFor()
            Log.i(TAG, "Config saved to $CONFIG_PATH")
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to save config: ${e.message}")
            false
        }
    }

    /**
     * Prepare payload SO at /data/local/tmp/ (copy from assets if needed)
     * This is now a Kotlin implementation (not JNI)
     * @return 0 on success, negative on error
     */
    fun preparePayload(): Int {
        val ctx = context ?: return -1

        try {
            // Check if already deployed
            val targetFile = File(PAYLOAD_TARGET_PATH)
            if (targetFile.exists() && targetFile.length() > 0) {
                Log.i(TAG, "Payload already exists at $PAYLOAD_TARGET_PATH")
                return 0
            }

            // Copy from assets to internal storage first
            val internalFile = File(ctx.filesDir, PAYLOAD_ASSET)
            ctx.assets.open(PAYLOAD_ASSET).use { input ->
                FileOutputStream(internalFile).use { output ->
                    input.copyTo(output)
                }
            }
            Log.i(TAG, "Payload copied to internal: ${internalFile.absolutePath}")

            // Copy to /data/local/tmp/ using shell (requires no special permission on most devices)
            val cmd = "cp ${internalFile.absolutePath} $PAYLOAD_TARGET_PATH && chmod 755 $PAYLOAD_TARGET_PATH"
            val process = Runtime.getRuntime().exec(arrayOf("sh", "-c", cmd))
            val exitCode = process.waitFor()

            if (exitCode == 0) {
                Log.i(TAG, "Payload deployed to $PAYLOAD_TARGET_PATH")
                return 0
            } else {
                Log.e(TAG, "Failed to copy payload, exit code: $exitCode")
                // Try alternative: directly write to /data/local/tmp/ (may fail on some devices)
                try {
                    FileOutputStream(PAYLOAD_TARGET_PATH).use { output ->
                        ctx.assets.open(PAYLOAD_ASSET).use { input ->
                            input.copyTo(output)
                        }
                    }
                    Runtime.getRuntime().exec("chmod 755 $PAYLOAD_TARGET_PATH").waitFor()
                    Log.i(TAG, "Payload deployed (direct write) to $PAYLOAD_TARGET_PATH")
                    return 0
                } catch (e2: Exception) {
                    Log.e(TAG, "Direct write also failed: ${e2.message}")
                    return -2
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to prepare payload: ${e.message}")
            return -3
        }
    }

    /**
     * Inject payload into target process
     * @param packageName target package name (e.g., "com.cmcc.grid")
     * @return 0 on success, negative on error
     */
    external fun nativeInject(packageName: String): Int

    /**
     * Convenience: check + prepare + inject in one call
     * Uses currently selected location from LocationStorage
     */
    fun inject(packageName: String): Result<Unit> {
        if (!isPtraceAvailable()) {
            return Result.failure(Exception("ptrace not available (YAMA/SELinux blocked)"))
        }

        // Load current location from storage
        val ctx = context
        if (ctx != null) {
            try {
                val locJson = ctx.getSharedPreferences("ghost_location_storage", Context.MODE_PRIVATE)
                    .getString("current_location", null)
                if (locJson != null) {
                    val parts = locJson.split(",")
                    if (parts.size >= 2) {
                        val lat = parts[0].toDoubleOrNull() ?: 24.920843
                        val lng = parts[1].toDoubleOrNull() ?: 102.46534
                        updateMockConfig(lat, lng, 5.0f)
                    }
                }
            } catch (_: Exception) {}
        }
        if (!saveMockConfig()) {
            return Result.failure(Exception("Failed to save mock config"))
        }

        val prep = preparePayload()
        if (prep != 0) {
            return Result.failure(Exception("Failed to prepare payload (error $prep). Try running: adb push libghostloc_payload.so /data/local/tmp/"))
        }

        val ret = nativeInject(packageName)
        return if (ret == 0) {
            Result.success(Unit)
        } else {
            Result.failure(Exception("Injection failed: error code $ret"))
        }
    }

    /**
     * Target app presets for quick selection
     */
    val TARGET_APPS = listOf(
        TargetApp("网格通", "com.cmcc.grid"),
        TargetApp("钉钉", "com.alibaba.android.rimet"),
        TargetApp("微信", "com.tencent.mm"),
        TargetApp("飞书", "com.ss.android.lark")
    )

    data class TargetApp(val displayName: String, val packageName: String)
}
