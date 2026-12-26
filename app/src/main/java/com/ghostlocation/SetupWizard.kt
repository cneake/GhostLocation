package com.ghostlocation

import android.Manifest
import androidx.appcompat.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.widget.Button
import android.widget.ImageView
import android.widget.TextView
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

/**
 * 设置向导 - 引导用户完成必要的权限和设置
 * 
 * 三步流程：
 * 1. 开启开发者模式 + 选择模拟位置应用
 * 2. 授权位置信息
 * 3. 允许后台运行（电池白名单）
 */
object SetupWizard {

    private const val PREFS_NAME = "setup_wizard"
    private const val KEY_COMPLETED = "completed"

    /**
     * 检查是否需要运行设置向导
     */
    fun needsSetup(context: Context): Boolean {
        // 已完成过设置，不再弹
        if (context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_COMPLETED, false)) {
            return false
        }

        // 两项硬条件完成即可（电池白名单为可选，前台常驻服务已降低被杀风险）
        if (isMockLocationApp(context) &&
            hasLocationPermission(context)) {
            markCompleted(context)
            return false
        }

        return true
    }

    /**
     * 开始设置向导
     */
    fun startWizard(activity: MainActivity, onCompleted: () -> Unit) {
        showStep1(activity, onCompleted)
    }

    /**
     * 步骤1：开启开发者模式 + 选择模拟位置应用
     */
    private fun showStep1(activity: MainActivity, onCompleted: () -> Unit) {
        val view = LayoutInflater.from(activity).inflate(R.layout.dialog_setup_step, null)

        // 绑定视图
        val icon = view.findViewById<ImageView>(R.id.iv_step_icon)
        val title = view.findViewById<TextView>(R.id.tv_step_title)
        val subtitle = view.findViewById<TextView>(R.id.tv_step_subtitle)
        val steps = view.findViewById<TextView>(R.id.tv_step_steps)
        val btnAction = view.findViewById<Button>(R.id.btn_action)
        val btnSkip = view.findViewById<TextView>(R.id.btn_skip)

        // 设置内容（根据开发者选项是否已开启分支展示）
        icon.setImageResource(R.drawable.ic_dev_mode)
        icon.setColorFilter(ContextCompat.getColor(activity, R.color.cyan))
        val devEnabled = isDeveloperOptionsEnabled(activity)
        if (devEnabled) {
            // 开发者选项已开启：直接进入「选择模拟位置应用」这一步，减少误操作
            title.text = "选择模拟位置应用"
            subtitle.text = "开发者选项已开启，请选择本应用为模拟位置应用"
            steps.text = """
开发者选项已开启，请完成最后一步：
1. 在开发者选项中找到「选择模拟位置应用」
2. 在应用列表中选择「精灵位置」
3. 返回本向导点「已完成」
            """.trimIndent()
            btnAction.text = "去选择"
        } else {
            title.text = "开启开发者模式"
            subtitle.text = "模拟定位需要开发者选项支持"
            steps.text = """
步骤：
1. 设置 → 关于本机
2. 连续点击「版本号」7 次
3. 返回设置 → 系统 → 开发者选项
4. 选择「模拟位置应用」→ 精灵位置
            """.trimIndent()
            btnAction.text = "去设置"
        }
        btnSkip.visibility = View.GONE // 第一步不能跳过

        val dialog = AlertDialog.Builder(activity, R.style.Theme_GhostLocation_Dialog)
            .setView(view)
            .setCancelable(false)
            .create()

        // 标记：本次弹窗是否已经主动 dismiss 并进入下一步
        var advanced = false

        btnAction.setOnClickListener {
            // 打开开发者选项
            try {
                val intent = Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
                activity.startActivity(intent)
            } catch (e: Exception) {
                // 某些设备不支持，跳到设置主页
                activity.startActivity(Intent(Settings.ACTION_SETTINGS))
            }
        }

        // 「已完成」按钮 - 点击后检查设置状态
        btnSkip.visibility = View.VISIBLE
        btnSkip.text = "已完成"
        btnSkip.setOnClickListener {
            if (isMockLocationApp(activity)) {
                advanced = true
                dialog.dismiss()
                showStep2(activity, onCompleted)
            } else {
                val tip = if (isDeveloperOptionsEnabled(activity))
                    "请在开发者选项中选择「模拟位置应用」→ 精灵位置"
                else
                    "请先在设置中开启开发者选项并选择「模拟位置应用」"
                android.widget.Toast.makeText(activity, tip, android.widget.Toast.LENGTH_LONG).show()
            }
        }

        dialog.setOnDismissListener {
            // 只在未被主动 advanced 时才检查（防止 onDismiss 重复触发进入下一步）
            if (!advanced && isMockLocationApp(activity)) {
                showStep2(activity, onCompleted)
            }
        }

        dialog.show()
    }

    // 步骤2 的临时状态（用于跨系统授权回调传递）
    private var pendingOnCompleted: (() -> Unit)? = null
    private var step2Dialog: AlertDialog? = null

    /**
     * 步骤2：授权位置权限 + 允许后台运行（自动弹系统授权框）
     * 位置权限用 requestPermissions 直接弹系统框；
     * 电池白名单用 ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS 直接弹系统确认框。
     * 两项都需用户各点一次「允许」，但无需进设置页翻找。
     */
    private fun showStep2(activity: MainActivity, onCompleted: () -> Unit) {
        pendingOnCompleted = onCompleted

        val view = LayoutInflater.from(activity).inflate(R.layout.dialog_setup_step, null)

        val icon = view.findViewById<ImageView>(R.id.iv_step_icon)
        val title = view.findViewById<TextView>(R.id.tv_step_title)
        val subtitle = view.findViewById<TextView>(R.id.tv_step_subtitle)
        val steps = view.findViewById<TextView>(R.id.tv_step_steps)
        val btnAction = view.findViewById<Button>(R.id.btn_action)
        val btnSkip = view.findViewById<TextView>(R.id.btn_skip)

        icon.setImageResource(R.drawable.ic_location)
        icon.setColorFilter(ContextCompat.getColor(activity, R.color.purple))
        title.text = "授权权限 & 后台运行"
        subtitle.text = "点「开始授权」，按系统弹窗依次点允许即可"
        steps.text = """
接下来会弹出两个系统授权框，分别点「允许」：

① 位置信息权限（模拟定位必需）
② 允许后台运行 / 无限制（防被杀）
        """.trimIndent()
        btnAction.text = "开始授权"
        btnSkip.visibility = View.VISIBLE
        btnSkip.text = "稍后"

        val dialog = AlertDialog.Builder(activity, R.style.Theme_GhostLocation_Dialog)
            .setView(view)
            .setCancelable(false)
            .create()
        step2Dialog = dialog

        var advanced = false

        btnAction.setOnClickListener {
            // 直接弹系统位置权限框（用户点允许即授权，无需进设置页）
            ActivityCompat.requestPermissions(
                activity,
                arrayOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION
                ),
                MainActivity.REQUEST_SETUP_LOCATION
            )
        }

        // 「稍后」：先进入 App，下次启动会继续引导
        btnSkip.setOnClickListener {
            advanced = true
            step2Dialog = null
            dialog.dismiss()
            onCompleted()
        }

        dialog.setOnDismissListener {
            if (!advanced && hasLocationPermission(activity)) {
                markCompleted(activity)
                onCompleted()
            }
        }

        dialog.show()
    }

    /**
     * 位置权限授权结果回调（由 MainActivity.onRequestPermissionsResult 转发）
     */
    fun onLocationPermissionResult(activity: MainActivity, grantResults: IntArray) {
        step2Dialog?.dismiss()
        step2Dialog = null
    if (grantResults.isNotEmpty() && grantResults.all { it == PackageManager.PERMISSION_GRANTED }) {
        // 位置权限已授予：顺势引导电池白名单（防 OPPO/ColorOS 等厂商后台杀进程丢 mock）
        if (!isIgnoringBatteryOptimizations(activity)) {
            try {
                val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                    data = Uri.parse("package:${activity.packageName}")
                }
                activity.startActivity(intent)
            } catch (e: Exception) {
                // 部分厂商无此 Action，忽略，由用户手动在设置中添加白名单
            }
        }
        step2Dialog?.dismiss()
        step2Dialog = null
    } else {
            android.widget.Toast.makeText(activity, "位置权限是模拟定位的必要条件，请允许", android.widget.Toast.LENGTH_LONG).show()
            pendingOnCompleted?.let { showStep2(activity, it) }
        }
    }


    private fun finishSetup(activity: MainActivity, dialog: AlertDialog) {
        markCompleted(activity)
        dialog.dismiss()
        val cb = pendingOnCompleted
        pendingOnCompleted = null
        cb?.invoke()
    }

    // ========== 检测方法 ==========

    /**
     * 检查是否已设置为模拟位置应用
     * 注意：不同厂商对 Settings.Secure "mock_location" 的写入路径不同：
     * - AOSP：写入包名
     * - ColorOS：可能不写入（使用自己的内部状态）
     * - MIUI/HyperOS：写入包名
     * 因此多重检测：mock_location + 开发者选项是否开启
     */
    /**
     * 检测系统开发者选项是否已开启（普通 App 可读，无需特殊权限）
     */
    private fun isDeveloperOptionsEnabled(context: Context): Boolean {
        return try {
            Settings.Global.getInt(
                context.contentResolver,
                Settings.Global.DEVELOPMENT_SETTINGS_ENABLED,
                0
            ) == 1
        } catch (e: Exception) {
            false
        }
    }

    fun isMockLocationApp(context: Context): Boolean {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                // 检测 1：mock_location 是否是本 App
                val mockLoc = Settings.Secure.getString(context.contentResolver, "mock_location")
                android.util.Log.i("SetupWizard", "mock_location = $mockLoc, myPkg = ${context.packageName}")
                if (mockLoc == context.packageName) {
                    return true
                }

                // 检测 2：是否允许模拟位置（Settings.Global "mock_location" 1=启用 0=禁用）
                val mockEnabled = Settings.Global.getInt(context.contentResolver, "mock_location", 0)
                android.util.Log.i("SetupWizard", "Settings.Global mock_location = $mockEnabled")
                if (mockEnabled == 1) {
                    // 开发者选项中模拟位置总开关已开启
                    return true
                }

                // 检测 3：Developer Mode 开启了吗
                val devMode = Settings.Global.getInt(context.contentResolver, "development_settings_enabled", 0)
                android.util.Log.i("SetupWizard", "development_settings_enabled = $devMode")
                if (devMode == 1) {
                    // 开发者模式已开启，认为用户已完成该步骤
                    // （ColorOS 14 验证过开启开发者模式后 addTestProvider 可用）
                    return true
                }

                false
            } else {
                true // Android 5.x 不需要设置
            }
        } catch (e: Exception) {
            android.util.Log.e("SetupWizard", "isMockLocationApp error", e)
            false
        }
    }

    /**
     * 检查是否有位置权限
     */
    fun hasLocationPermission(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    /**
     * 检查是否在电池优化白名单
     */
    fun isIgnoringBatteryOptimizations(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
            pm.isIgnoringBatteryOptimizations(context.packageName)
        } else {
            true // Android 5.x 没有电池优化
        }
    }

    /**
     * 标记设置完成
     */
    private fun markCompleted(context: Context) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_COMPLETED, true)
            .apply()
    }

    /**
     * 重置设置向导（用于测试）
     */
    fun reset(context: Context) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .apply()
    }
}
