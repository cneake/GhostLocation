package com.ghostlocation

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Color
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.appcompat.app.AppCompatActivity

/**
 * 对标 Fake Location 设置页（v3 - 完全按截图严格还原）
 */
class FakeSettingsActivity : AppCompatActivity() {

    private lateinit var prefs: SharedPreferences
    private lateinit var container: LinearLayout

    private data class Item(
        val key: String,
        val title: String,
        val subtitle: String? = null,
        val type: Type,
        val requiresRoot: Boolean = false,
        val defaultValue: String? = null
    )

    private enum class Type { VALUE, SWITCH, ACTION, LINK, PLAIN }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings_fake)
        prefs = getSharedPreferences("ghost_settings", MODE_PRIVATE)
        container = findViewById(R.id.settings_container)
        findViewById<View>(R.id.btn_back).setOnClickListener { finish() }
        findViewById<View>(R.id.btn_more).setOnClickListener { showMorePopup(it) }
        buildUI()
    }

    private fun showMorePopup(anchor: View) {
        val popup = androidx.appcompat.widget.PopupMenu(this, anchor)
        popup.menu.add(0, 1, 0, "使用手册")
        popup.menu.add(0, 2, 1, "常见问题")
        popup.menu.add(0, 3, 2, "隐私政策")
        popup.menu.add(0, 4, 3, "用户协议")
        popup.menu.add(0, 5, 4, "关于我们")
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> showSimpleDialog("使用手册", "请前往主界面「使用手册」查看。")
                2 -> showFaqDialog()
                3 -> showSimpleDialog("隐私政策", "请前往主界面查看完整隐私政策。")
                4 -> showSimpleDialog("用户协议", "请前往主界面查看完整用户协议。")
                5 -> showSimpleDialog("关于我们", "GhostLocation 是一款虚拟位置模拟工具。")
            }
            true
        }
        popup.show()
    }

    private fun showFaqDialog() {
        AlertDialog.Builder(this)
            .setTitle("常见问题")
            .setMessage("Q：为什么位置不生效？\nA：请检查是否开启开发者选项中的\"允许模拟位置\"并选择了本应用。\n\nQ：为什么耗电严重？\nA：位置更新频率设置为较低值。\n\nQ：为什么付费后还是显示免费？\nA：请点击设置中「强制刷新会员状态」。")
            .setPositiveButton("知道了", null)
            .show()
    }

    private fun buildUI() {
        val sections = listOf(
            "默认语言" to listOf(
                Item("lang", "默认语言", null, Type.VALUE, defaultValue = "Auto (System Default)")
            ),
            "位置模拟" to listOf(
                Item("default_map", "默认地图", null, Type.VALUE, defaultValue = "Baidu 地图"),
                Item("update_freq", "位置更新频率（毫秒/1次）", null, Type.VALUE, defaultValue = "100"),
                Item("gps_accuracy", "模拟GPS精度（米）", null, Type.VALUE, defaultValue = "1.2"),
                Item("gps_jitter", "模拟GPS浮动", "在设置的GPS精度范围内启用经纬度坐标浮动", Type.SWITCH),
                Item("gps_signal_root", "模拟GPS信号（ROOT）", "在位置模拟和路线模拟的同时启用模拟GPS信号（强度）才能正常工作的应用场景", Type.SWITCH, requiresRoot = true),
                Item("search_gps_noroot", "允许搜索GPS信号（NOROOT）", "允许设备在NOROOT模式下模拟位置和模拟路线时搜索GPS信号。注意：若设备一旦通过GPS定位成功，可能跳回真实位置，导致模拟位置失效，因此绝大多数情况下不建议开启", Type.SWITCH),
                Item("external_api", "外部调用API", "使用命令行或外部应用控制模拟位置", Type.SWITCH)
            ),
            "基站模拟" to listOf(
                Item("sim_card_root", "模拟SIM卡信息（ROOT）", "在模拟基站的情况下同时模拟SIM卡信息，可用于在没有SIM卡的设备上，模拟读取基站信息和SIM卡状态", Type.SWITCH, requiresRoot = true)
            ),
            "步频模拟" to listOf(
                Item("step_zero", "计步器每日清零", "每日自动重置计步器，从 0 开始计步", Type.SWITCH)
            ),
            "保活增强" to listOf(
                Item("keepalive", "后台保活增强", keepaliveStatusText(), Type.ACTION)
            ),
            "多平台" to listOf(
                Item("x86_compat", "X86平台组件", "启用该组件后可在x86平台（例如,电脑端的安卓模拟器）上使用ROOT模式", Type.SWITCH, requiresRoot = true)
            ),
            "调试" to listOf(
                Item("ready_timeout", "系统就绪时长（毫秒）", null, Type.VALUE, defaultValue = "180000"),
                Item("selinux_unknown", "SELinux", "Unknown", Type.SWITCH),
                Item("selinux_auto", "SELinux自动恢复", "功能使用完毕后自动恢复 SELinux 为启用状态（强制模式）", Type.SWITCH),
                Item("xposed_compat", "Xposed兼容", "在安装有Xposed框架的情况下建议启用该选项，可避免冲突重起，并且可兼容6.1.x内核", Type.SWITCH, requiresRoot = true)
            ),
            "日志记录" to listOf(
                Item("log_enabled", "开启日志记录", "捕获运行日志，可经反馈通道发送给开发者为你解决使用问题。注：开启该日志需打开开发者选项的\"启用详细日志\"日志记录\"选项才能抓取到关键日志。反馈完毕可关闭该选项。否则程序会一直捕获该日志，并会占用过多的存储空间", Type.SWITCH),
                Item("clean_env", "清理运行环境", "若升级版本后出现运行异常，可尝试清理一下运行环境，建议重启手机后再用此操作", Type.ACTION)
            ),
            "其它" to listOf(
                Item("history_size", "历史记录大小", null, Type.VALUE, defaultValue = "100"),
                Item("export_data", "数据导出", "导出数据到本地，可用于数据备份、迁移、分享等", Type.ACTION),
                Item("import_data", "数据导入", "将备份的数据或从其它设备迁移过来的数据导入数据到程序", Type.ACTION)
            ),
            "关于" to listOf(
                Item("version", "版本号", "V1.0.0", Type.PLAIN),
                Item("agreement", "用户协议", "点击查看", Type.LINK),
                Item("privacy", "隐私政策", "点击查看", Type.LINK),
                Item("contact", "联系我们", "邮箱：eakecn@qq.com", Type.LINK)
            )
        )

        sections.forEach { (title, items) ->
            container.addView(makeSectionTitle(title))
            items.forEach { addItemRow(it) }
        }
    }

    private fun makeSectionTitle(label: String): TextView {
        return TextView(this).apply {
            text = label
            setTextColor(0xFF00838F.toInt())
            textSize = 13f
            setPadding(dp(16), dp(14), dp(16), dp(6))
        }
    }

    private fun makeDivider(): View {
        return View(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1)
            setBackgroundColor(0xFFEEEEEE.toInt())
        }
    }

    private fun addItemRow(item: Item) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            setPadding(dp(16), dp(14), dp(16), dp(14))
            setBackgroundColor(Color.WHITE)
            isClickable = true
            isFocusable = true
        }

        val left = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val titleColor = if (item.requiresRoot) 0xFF999999.toInt() else 0xFF222222.toInt()
        val titleView = TextView(this).apply {
            text = item.title
            setTextColor(titleColor)
            textSize = 15f
        }
        left.addView(titleView)
        // VALUE/PLAIN/LINK 项：如果有 defaultValue 或 subtitle 都作为副标题
        if (item.type == Type.VALUE && item.defaultValue != null) {
            left.addView(makeSubtitle(item.defaultValue))
        } else if (item.subtitle != null) {
            left.addView(makeSubtitle(item.subtitle))
        }
        row.addView(left)

        // 右侧内容
        val stored = prefs.all
        val storedVal = stored[item.key]
        when (item.type) {
            Type.VALUE -> {
                val display = (storedVal as? String)?.takeIf { it.isNotBlank() } ?: item.defaultValue ?: ""
                val valTv = TextView(this).apply {
                    text = display
                    setTextColor(if (item.requiresRoot) 0xFFBBBBBB.toInt() else 0xFF00838F.toInt())
                    textSize = 14f
                }
                row.addView(valTv)
            }
            Type.SWITCH -> {
                val sw = Switch(this).apply {
                    isChecked = (storedVal as? Boolean) ?: false
                    isEnabled = !item.requiresRoot
                    setOnCheckedChangeListener { _, checked ->
                        if (!item.requiresRoot) {
                            prefs.edit().putBoolean(item.key, checked).apply()
                        }
                    }
                }
                row.addView(sw)
            }
            Type.LINK -> {
                val valTv = TextView(this).apply {
                    text = item.subtitle ?: ""
                    setTextColor(0xFF888888.toInt())
                    textSize = 13f
                }
                row.addView(valTv)
            }
            Type.PLAIN -> {
                val valTv = TextView(this).apply {
                    text = item.subtitle ?: ""
                    setTextColor(0xFF888888.toInt())
                    textSize = 13f
                }
                row.addView(valTv)
            }
            Type.ACTION -> {
                // 右侧无内容（截图显示无箭头）
            }
        }

        row.setOnClickListener {
            when (item.type) {
                Type.VALUE -> editValueDialog(item)
                Type.SWITCH -> {
                    if (item.requiresRoot) {
                        Toast.makeText(this, "需要ROOT权限", Toast.LENGTH_SHORT).show()
                    }
                }
                Type.ACTION -> when (item.key) {
                    "export_data" -> doExport()
                    "import_data" -> Toast.makeText(this, "导入功能开发中", Toast.LENGTH_SHORT).show()
                    "clean_env" -> showCleanEnvDialog()
                    "keepalive" -> {
                        if (MockAccessibilityService.isEnabledInSystem(this)) {
                            Toast.makeText(this, "后台保活增强已开启", Toast.LENGTH_SHORT).show()
                        } else {
                            Toast.makeText(
                                this,
                                "请在列表中找到「位置精灵」并开启（仅监听应用切换，不读取屏幕内容）",
                                Toast.LENGTH_LONG
                            ).show()
                            MockAccessibilityService.openSettings(this)
                        }
                    }
                }
                Type.LINK -> when (item.key) {
                    "agreement" -> showSimpleDialog("用户协议", "请前往主界面查看完整用户协议。")
                    "privacy" -> showSimpleDialog("隐私政策", "请前往主界面查看完整隐私政策。")
                    "contact" -> {
                        val i = Intent(Intent.ACTION_SENDTO).apply {
                            data = android.net.Uri.parse("mailto:eakecn@qq.com")
                        }
                        try { startActivity(i) } catch (_: Exception) { }
                    }
                }
                Type.PLAIN -> {}
            }
        }

        container.addView(row)
        container.addView(makeDivider())
    }

    private fun makeSubtitle(text: String): TextView {
        return TextView(this).apply {
            this.text = text
            setTextColor(0xFF888888.toInt())
            textSize = 12f
            setPadding(0, dp(3), 0, 0)
        }
    }

    private fun editValueDialog(item: Item) {
        if (item.requiresRoot) {
            Toast.makeText(this, "需要ROOT权限", Toast.LENGTH_SHORT).show()
            return
        }
        val current = (prefs.all[item.key] as? String)?.takeIf { it.isNotBlank() } ?: (item.defaultValue ?: "")
        val edit = EditText(this).apply {
            setText(current)
            inputType = if (item.key.contains("freq") || item.key.contains("accuracy") || item.key.contains("timeout") || item.key.contains("size")) {
                InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            } else InputType.TYPE_CLASS_TEXT
        }
        AlertDialog.Builder(this)
            .setTitle(item.title)
            .setView(edit)
            .setPositiveButton("确定") { _, _ ->
                prefs.edit().putString(item.key, edit.text.toString().trim()).apply()
                Toast.makeText(this, "已保存", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun doExport() {
        val csv = LocationStorage.getAllLocations(this)
            .joinToString("\n") { "${it.id},${it.name},${it.latitude},${it.longitude}" }
        val f = java.io.File(getExternalFilesDir(null), "ghostlocation_export.csv")
        f.writeText("id,name,lat,lng\n$csv")
        Toast.makeText(this, "已导出：${f.absolutePath}", Toast.LENGTH_LONG).show()
    }

    /**
     * 后台保活增强的状态文案。
     * 用系统级判据（读 Settings.Secure）而非进程内实例 —— 服务可能还没绑定完，
     * 用 instance 判会在刚进设置页时误显示「未开启」。
     */
    private fun keepaliveStatusText(): String =
        if (MockAccessibilityService.isEnabledInSystem(this)) {
            "已开启：避免后台被系统冻结导致定位中断"
        } else {
            "未开启：后台可能被系统冻结、导致定位中断，建议开启"
        }

    private fun showCleanEnvDialog() {
        AlertDialog.Builder(this)
            .setTitle("清理运行环境")
            .setMessage("将清理所有缓存与偏好设置，建议重启手机后再使用。此操作不可撤销，是否继续？")
            .setPositiveButton("清理") { _, _ ->
                prefs.edit().clear().apply()
                Toast.makeText(this, "已清理，请重启手机", Toast.LENGTH_LONG).show()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showSimpleDialog(title: String, msg: String) {
        AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(msg)
            .setPositiveButton("确定", null)
            .show()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
}