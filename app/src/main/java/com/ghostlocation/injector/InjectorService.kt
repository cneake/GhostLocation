// Injector Service - Kotlin interface to native injector
// Provides clean API for MainActivity to trigger injection

package com.ghostlocation.injector

import android.app.Service
import android.content.Intent
import android.os.IBinder
import android.util.Log
import java.io.File

/**
 * Service that manages the ptrace injection process.
 * 
 * Flow:
 * 1. User selects target app and starts simulation
 * 2. InjectorService.preparePayload() copies SO to accessible location
 * 3. InjectorService.inject() performs ptrace injection
 * 4. Payload loads in target process and registers YAHFA hooks
 */
class InjectorService : Service() {
    
    companion object {
        private const val TAG = "GhostLocInjectorSvc"
        
        // Path where payload SO will be copied (accessible from any process)
        private const val PAYLOAD_DEST_PATH = "/data/local/tmp/libghostloc_payload.so"
        
        init {
            // Load native injector library
            System.loadLibrary("ghostloc_injector")
        }
    }
    
    override fun onBind(intent: Intent?): IBinder? = null
    
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val targetPackage = intent?.getStringExtra("target_package")
        if (targetPackage == null) {
            Log.e(TAG, "No target package specified")
            return START_NOT_STICKY
        }
        
        Thread {
            performInjection(targetPackage)
        }.start()
        
        return START_NOT_STICKY
    }
    
    /**
     * Check if ptrace is available on this device.
     * Returns true if YAMA ptrace_scope is 0 or not present.
     */
    fun isPtraceAvailable(): Boolean {
        return nativeIsPtraceAvailable()
    }
    
    /**
     * Prepare payload by copying from assets to accessible location.
     */
    fun preparePayload(): Boolean {
        try {
            // Copy from assets to /data/local/tmp/
            val assetManager = assets
            val input = assetManager.open("libghostloc_payload.so")
            val output = File(PAYLOAD_DEST_PATH).outputStream()
            
            input.copyTo(output)
            input.close()
            output.close()
            
            // Make executable
            Runtime.getRuntime().exec("chmod 755 $PAYLOAD_DEST_PATH")
            
            Log.i(TAG, "Payload prepared at $PAYLOAD_DEST_PATH")
            return true
            
        } catch (e: Exception) {
            Log.e(TAG, "Failed to prepare payload", e)
            return false
        }
    }
    
    /**
     * Inject payload into target process.
     */
    fun inject(targetPackage: String): Boolean {
        // First ensure payload is ready
        if (!File(PAYLOAD_DEST_PATH).exists()) {
            if (!preparePayload()) {
                return false
            }
        }
        
        // Call native injector
        val result = nativeInject(targetPackage)
        
        Log.i(TAG, "Injection result for $targetPackage: $result")
        return result == 0
    }
    
    /**
     * 注入为单向操作：payload 注入目标进程后随其退出而释放，无需显式停止。
     */
    private fun performInjection(targetPackage: String) {
        Log.i(TAG, "Starting injection for $targetPackage")
        
        if (!isPtraceAvailable()) {
            Log.w(TAG, "ptrace may be restricted on this device")
            // Continue anyway - Fake Location works on ColorOS
        }
        
        val success = inject(targetPackage)
        
        // Broadcast result
        val intent = Intent("com.ghostlocation.INJECTION_RESULT").apply {
            putExtra("package", targetPackage)
            putExtra("success", success)
        }
        sendBroadcast(intent)
    }
    
    // Native methods
    private external fun nativeIsPtraceAvailable(): Boolean
    private external fun nativeInject(targetPackage: String): Int
}
