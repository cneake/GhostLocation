package com.ghostlocation

import android.content.Context
import android.content.Intent
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/**
 * ROOT 执行通道。
 *
 * 说明：本应用的虚拟定位本身走 MockLocationProvider / NoRoot(ptrace) 注入，
 * 并不需要 ROOT；ROOT 仅用于「模拟APP重启」「系统级 GPS 增强」等需提升权限的操作。
 * 此类提供真实的 su 探测与命令执行能力，供设置页的
 * root_feature / restart_app_root 开关作为真实门槛与功能使用。
 */
object RootCommand {

    private const val TAG = "RootCommand"

    /**
     * 探测设备是否已获得 ROOT 授权。
     * 通过 `su -c id` 并读取输出判断是否可用；带超时，避免阻塞 UI 线程。
     */
    suspend fun isRootAvailable(): Boolean = withContext(Dispatchers.IO) {
        try {
            val process = Runtime.getRuntime().exec(arrayOf("su", "-c", "id"))
            val ok = process.waitFor(3, TimeUnit.SECONDS)
            if (!ok) {
                // 超时：强制结束，视为不可用
                try { process.destroyForcibly() } catch (_: Exception) {}
                return@withContext false
            }
            val out = process.inputStream.bufferedReader().use { it.readText() }
            Log.i(TAG, "isRootAvailable id output: $out")
            out.contains("uid=0") || process.exitValue() == 0
        } catch (e: Exception) {
            Log.e(TAG, "isRootAvailable failed: ${e.message}")
            false
        }
    }

    /**
     * 以 ROOT 权限强制停止目标应用（清掉其进程与缓存的定位状态）。
     * @return true 表示命令已成功下发
     */
    private suspend fun forceStop(packageName: String): Boolean = withContext(Dispatchers.IO) {
        try {
            val process = Runtime.getRuntime().exec(arrayOf("su", "-c", "am force-stop $packageName"))
            val ok = process.waitFor(5, TimeUnit.SECONDS)
            if (!ok) { try { process.destroyForcibly() } catch (_: Exception) {} ; return@withContext false }
            process.exitValue() == 0
        } catch (e: Exception) {
            Log.e(TAG, "forceStop $packageName failed: ${e.message}")
            false
        }
    }

    /**
     * ROOT 重启目标应用：先 force-stop 清掉旧进程，再由其启动 Intent 拉起，
     * 使其重新读取（被模拟的）定位。
     * @return 0=成功, 1=ROOT 不可用, 2=force-stop 失败, 3=拉起失败
     */
    suspend fun restartApp(context: Context, packageName: String): Int = withContext(Dispatchers.IO) {
        if (!isRootAvailable()) return@withContext 1
        if (!forceStop(packageName)) return@withContext 2
        try {
            val intent = context.packageManager.getLaunchIntentForPackage(packageName)
                ?: return@withContext 3
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            0
        } catch (e: Exception) {
            Log.e(TAG, "restartApp start $packageName failed: ${e.message}")
            3
        }
    }
}
