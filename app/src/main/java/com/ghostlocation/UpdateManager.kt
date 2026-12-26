package com.ghostlocation

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * GhostLocation 更新管理器
 *
 * 服务端：https://agent.eake.cn/wp-content/app-update.php（读取 downloads/app-update.json）
 * 返回: {"latest":"1.0.3","versionCode":4,"url":"...apk","size":"7.1 MB",
 *        "date":"2026-08-26","changelog":"...","force":false}
 *
 * 两种触发：
 *  1) maybeAutoCheck() —— 启动静默检查，24 小时内最多一次，发现新版本才弹窗
 *  2) manualCheck()   —— 设置页「检查更新」手动触发，无新版本 Toast 提示
 *
 * 版本比较以 versionCode 为准（versionName 仅供展示）。
 * 「立即更新」直接调起浏览器下载 APK；force=true 时不允许取消。
 */
object UpdateManager {

    private const val API_UPDATE = "https://agent.eake.cn/wp-content/app-update.php"
    private const val PREFS_NAME = "ghost_update"
    private const val KEY_LAST_AUTO_CHECK = "last_auto_check_ms"
    private const val AUTO_CHECK_INTERVAL = 24L * 3600 * 1000

    /** 服务端下发的更新信息 */
    data class UpdateInfo(
        val latest: String,
        val versionCode: Int,
        val url: String,
        val size: String,
        val date: String,
        val changelog: String,
        val force: Boolean
    )

    /** 当前安装版本号（versionCode） */
    fun currentVersionCode(context: Context): Int = try {
        context.packageManager.getPackageInfo(context.packageName, 0).versionCode
    } catch (e: Exception) {
        0
    }

    /** 当前安装版本名（如 1.0.3） */
    fun currentVersionName(context: Context): String = try {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: ""
    } catch (e: Exception) {
        ""
    }

    /**
     * 启动静默检查：24 小时内最多一次，有新版本才弹窗（无新版本不打扰）。
     * 在 MainActivity 启动流程中调用。
     */
    fun maybeAutoCheck(context: Context) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val last = prefs.getLong(KEY_LAST_AUTO_CHECK, 0L)
        val now = System.currentTimeMillis()
        if (now - last < AUTO_CHECK_INTERVAL) return
        prefs.edit().putLong(KEY_LAST_AUTO_CHECK, now).apply()
        checkInternal(context, manual = false)
    }

    /**
     * 手动检查（设置页「检查更新」入口）。
     * 发现新版本弹窗；无新版本 Toast「已是最新版本」。
     */
    fun manualCheck(context: Context) {
        checkInternal(context, manual = true)
    }

    private fun checkInternal(context: Context, manual: Boolean) {
        val main = Handler(Looper.getMainLooper())
        Thread {
            var info: UpdateInfo? = null
            try {
                val conn = URL(API_UPDATE).openConnection() as HttpURLConnection
                conn.requestMethod = "GET"
                conn.setRequestProperty("Accept", "application/json")
                conn.connectTimeout = 10000
                conn.readTimeout = 10000
                if (conn.responseCode == 200) {
                    val json = JSONObject(conn.inputStream.bufferedReader().readText())
                    val vc = json.optInt("versionCode", 0)
                    if (vc > 0 && vc > currentVersionCode(context)) {
                        info = UpdateInfo(
                            latest = json.optString("latest", ""),
                            versionCode = vc,
                            url = json.optString("url", ""),
                            size = json.optString("size", ""),
                            date = json.optString("date", ""),
                            changelog = json.optString("changelog", ""),
                            force = json.optBoolean("force", false)
                        )
                    }
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }

            val result = info
            main.post {
                when {
                    result != null -> showUpdateDialog(context, result)
                    manual -> {
                        val v = currentVersionName(context)
                        Toast.makeText(context, "已是最新版本 v$v", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }.start()
    }

    /** 弹出更新对话框：展示版本/大小/更新日期/更新内容，提供「立即更新」「以后再说」 */
    fun showUpdateDialog(context: Context, info: UpdateInfo) {
        val sb = StringBuilder("发现新版本 ${info.latest}")
        if (info.size.isNotBlank()) sb.append("（${info.size}）")
        if (info.date.isNotBlank()) sb.append("\n更新日期：${info.date}")
        if (info.changelog.isNotBlank()) sb.append("\n\n${info.changelog}")

        val builder = AlertDialog.Builder(context)
            .setTitle("发现新版本")
            .setMessage(sb.toString())
            .setPositiveButton("立即更新") { _, _ -> openApkUrl(context, info.url) }
            .setNegativeButton("以后再说", null)

        val dialog = builder.create()
        dialog.setCancelable(!info.force)
        if (info.force) dialog.setCanceledOnTouchOutside(false)
        DialogStyleHelper.styleDialog(dialog)
        // 强制更新时隐藏「以后再说」，避免按钮残留
        if (info.force) {
            try { dialog.getButton(AlertDialog.BUTTON_NEGATIVE).visibility = android.view.View.GONE } catch (_: Exception) {}
        }
        if (context is Activity) {
            dialog.show()
        } else {
            // 非 Activity 上下文（理论上不会走到）：加 NEW_TASK 标志
            context.startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse(info.url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }

    /** 调起浏览器下载 APK */
    private fun openApkUrl(context: Context, url: String) {
        if (url.isBlank()) return
        try {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
            if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(context, "未找到可用的浏览器", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }
}
