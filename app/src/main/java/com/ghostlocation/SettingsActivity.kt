package com.ghostlocation

import androidx.appcompat.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.util.TypedValue
import android.view.LayoutInflater
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch

/**
 * 设置页面 — 对齐真实版截图结构
 * 分组：位置模拟 / 模拟APP启动 / 模拟APP重启(ROOT) / 功能增强ROOT权限 / 基站模拟 / WiFi模拟 / 其它 / 关于 / 其它功能
 */
class SettingsActivity : AppCompatActivity() {

    // 地图选择
    private lateinit var tvDefaultMap: TextView

    // 开关
    private lateinit var switchHideOnStart: SwitchCompat
    private lateinit var switchRestartAppRoot: SwitchCompat
    private lateinit var switchRootFeature: SwitchCompat
    private lateinit var tvRootStatus: TextView
        private lateinit var switchBasestation: SwitchCompat
        private lateinit var tvBasestationCount: TextView
        private lateinit var switchWifi: SwitchCompat
        private lateinit var tvWifiCount: TextView
    private lateinit var switchRememberLast: SwitchCompat
    private lateinit var switchPowerBehavior: SwitchCompat
    private lateinit var tvPowerBehavior: TextView
    // code 15：后台保活增强（引导开启系统无障碍，穿透 OPPO 深度冻结）
    private lateinit var tvKeepalive: TextView
    private lateinit var switchSslVerify: SwitchCompat
    private lateinit var tvSslVerifyHint: TextView

    // 关于
    private lateinit var tvVersion: TextView
    private lateinit var tvHeaderStatus: TextView

    // 默认地图选项（索引与 map.html 的 SOURCES 数组、MapPickerActivity 的 switchTileSource 一致）
    private val mapSources = arrayOf("高德地图", "高德卫星", "腾讯地图", "高德夜景", "高德注记", "百度地图")
    private val DEFAULT_MAP_INDEX = 0

    companion object {
        private const val PREFS_NAME = "ghost_settings"

        // 默认地图（索引对齐 MapPickerActivity 的 switchTileSource / map.html 的 SOURCES）
        private const val KEY_DEFAULT_MAP = "default_map"

        // 开关
        private const val KEY_HIDE_ON_START = "hide_on_start"
        private const val KEY_RESTART_APP_ROOT = "restart_app_root"
        private const val KEY_ROOT_FEATURE = "root_feature"
        private const val KEY_BASESTATION_SWITCH = "basestation_switch"
        private const val KEY_WIFI_SWITCH = "wifi_switch"
        private const val KEY_REMEMBER_LAST = "remember_last"
        // 耗电行为控制：默认开启（后台常驻保活），开启时服务持有 WakeLock 以保证模拟在锁屏/后台稳定；
        // 关闭则为省电模式（不持有 WakeLock，允许系统休眠，后台模拟可能偶发被节流）。
        private const val KEY_POWER_BEHAVIOR = "power_behavior"
        // 是否已向用户展示并「同意软件默认设置」（一次性，与条款/摇杆同意模式一致）
        private const val KEY_POWER_BEHAVIOR_CONSENT = "power_behavior_consent"
        // 用户是否在「开模拟省电提醒」中点过「不再提示」（重新开启保活时清除）
        private const val KEY_POWER_BEHAVIOR_TIP_DISMISSED = "power_behavior_tip_dismissed"

        // 默认值
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)

        initViews()
        loadSettings()
        setupListeners()
        // 首次进入设置页：展示「耗电行为控制」默认设置并请求用户同意（与条款/摇杆同意模式一致）
        maybeShowPowerBehaviorConsent()
    }

    private fun initViews() {
        // 默认地图
        tvDefaultMap = findViewById(R.id.tv_default_map)

        // 开关
        switchHideOnStart = findViewById(R.id.switch_hide_on_start)
        switchRestartAppRoot = findViewById(R.id.switch_restart_app_root)
        switchRootFeature = findViewById(R.id.switch_root_feature)
        tvRootStatus = findViewById(R.id.tv_root_status)
        switchBasestation = findViewById(R.id.switch_basestation)
        tvBasestationCount = findViewById(R.id.tv_basestation_count)
        switchWifi = findViewById(R.id.switch_wifi)
        tvWifiCount = findViewById(R.id.tv_wifi_count)
        switchRememberLast = findViewById(R.id.switch_remember_last)
        switchPowerBehavior = findViewById(R.id.switch_power_behavior)
        tvKeepalive = findViewById(R.id.tv_keepalive)
        tvPowerBehavior = findViewById(R.id.tv_power_behavior)
        switchSslVerify = findViewById(R.id.switch_ssl_verify)
        tvSslVerifyHint = findViewById(R.id.tv_ssl_verify_hint)

        // 关于
        tvVersion = findViewById(R.id.tv_version)
        tvHeaderStatus = findViewById(R.id.tv_header_status)
    }

    private fun loadSettings() {
        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

        // 默认地图
        val mapIndex = prefs.getInt(KEY_DEFAULT_MAP, DEFAULT_MAP_INDEX)
        tvDefaultMap.text = mapSources.getOrElse(mapIndex) { mapSources[DEFAULT_MAP_INDEX] }

        // 开关状态
        switchHideOnStart.isChecked = prefs.getBoolean(KEY_HIDE_ON_START, false)
        switchRestartAppRoot.isChecked = prefs.getBoolean(KEY_RESTART_APP_ROOT, false)
        switchRootFeature.isChecked = prefs.getBoolean(KEY_ROOT_FEATURE, false)
        switchBasestation.isChecked = prefs.getBoolean(KEY_BASESTATION_SWITCH, false)
        switchWifi.isChecked = prefs.getBoolean(KEY_WIFI_SWITCH, false)
        updateBasestationCount()
        updateWifiCount()
        switchRememberLast.isChecked = prefs.getBoolean(KEY_REMEMBER_LAST, true)
        // 耗电行为控制：默认开启（软件推荐的后台常驻保活）
        val powerOn = prefs.getBoolean(KEY_POWER_BEHAVIOR, true)
        switchPowerBehavior.isChecked = powerOn
        updatePowerBehaviorText(powerOn)
        updateKeepaliveText()

        // SSL 证书校验
        val sslStrict = SslManager.isStrictVerification(this)
        switchSslVerify.isChecked = sslStrict
        updateSslVerifyHint(sslStrict)

        // ROOT 状态显示
        updateRootStatus()

        // 版本号（含会员状态）
        try {
            val packageInfo = packageManager.getPackageInfo(packageName, 0)
            val versionName = packageInfo.versionName
            val isPaid = PaymentManager.isPaidLocal(this)
            val memberLabel = if (isPaid) "付费版" else "免费版"
            tvVersion.text = "$versionName($memberLabel)"
        } catch (e: Exception) {
            tvVersion.text = "1.13.7(免费版)"
        }

        // 顶栏状态文字
        val info = UserManager.getUserInfo()
        tvHeaderStatus.text = if (info != null) "查看用户信息" else "未登录"
    }

    /** 顶栏「查看用户信息」弹窗：真实展示登录账号/会员状态/到期信息（自定义布局+实体按钮） */
    private fun showUserInfoDialog() {
        val view = layoutInflater.inflate(R.layout.dialog_user_info, null)
        val dialog = AlertDialog.Builder(this, R.style.Theme_GhostLocation_Dialog)
            .setView(view)
            .create()

        val info = UserManager.getUserInfo()
        val container = view.findViewById<android.view.View>(R.id.info_container)
        val hint = view.findViewById<TextView>(R.id.tv_login_hint)
        if (info != null) {
            container.visibility = android.view.View.VISIBLE
            hint.visibility = android.view.View.GONE
            view.findViewById<TextView>(R.id.field_username).text = info.username
            val isPaid = info.isVip || MembershipManager.isAdmin(this) || PaymentManager.isPaidLocal(this)
            view.findViewById<TextView>(R.id.field_member_level).text = if (isPaid) "付费用户" else "免费用户"
            view.findViewById<TextView>(R.id.field_expire_date).text = info.expireDate ?: "—"
            view.findViewById<TextView>(R.id.field_expire_days).text =
                if (info.expireDays > 0) "${info.expireDays} 天" else "—"
        } else {
            container.visibility = android.view.View.GONE
            hint.visibility = android.view.View.VISIBLE
        }

        view.findViewById<android.view.View>(R.id.btn_user_close).setOnClickListener { dialog.dismiss() }
        view.findViewById<android.view.View>(R.id.btn_user_logout).setOnClickListener {
            UserManager.logout()
            PaymentManager.clearCache(this)
            dialog.dismiss()
            // 同步刷新本页展示：顶栏文字 + 版本行的会员标注
            tvHeaderStatus.text = "未登录"
            try {
                val packageInfo = packageManager.getPackageInfo(packageName, 0)
                tvVersion.text = "${packageInfo.versionName}(免费版)"
            } catch (_: Exception) {
            }
            Toast.makeText(this, "已退出登录", Toast.LENGTH_SHORT).show()
        }

        dialog.show()
        dialog.window?.setLayout(
            (resources.displayMetrics.widthPixels * 0.86).toInt(),
            android.view.ViewGroup.LayoutParams.WRAP_CONTENT
        )
    }

    private fun updateRootStatus() {
        val hasRoot = switchRootFeature.isChecked
        if (!hasRoot) {
            tvRootStatus.text = "NO/ROOT"
            return
        }
        tvRootStatus.text = "检测中…"
        lifecycleScope.launch {
            if (!switchRootFeature.isChecked) return@launch
            val ok = RootCommand.isRootAvailable()
            tvRootStatus.text = if (ok) "YES/ROOT(已授权)" else "NO/ROOT(未授权)"
        }
    }

    /** ROOT 需求弹窗（需要 ROOT 的开关在无法生效时统一调用，按钮走实体配色） */
    private fun showRootAlert(title: String, message: String) {
        val dialog = AlertDialog.Builder(this, R.style.Theme_GhostLocation_Dialog)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton("我知道了", null)
            .create()
        DialogStyleHelper.styleDialog(dialog)
        dialog.show()
    }

    private fun updateBasestationCount() {
        val count = CellTowerMockProvider.MockManager.getMockCount(this)
        tvBasestationCount.text = if (count > 0) "已应用 $count 个真实基站" else "未应用基站"
    }

    private fun updateWifiCount() {
        val count = WifiMockProvider.MockManager.getMockCount(this)
        tvWifiCount.text = if (count > 0) "已应用 $count 个真实 WiFi" else "未应用 WiFi"
    }

    private fun setupListeners() {
        // 返回按钮
        findViewById<android.view.View>(R.id.btn_back).setOnClickListener {
            finish()
        }

        // 顶栏"查看用户信息"
        tvHeaderStatus.setOnClickListener { showUserInfoDialog() }

        // 版本号行：手动检查更新
        findViewById<android.view.View>(R.id.item_version).setOnClickListener {
            UpdateManager.manualCheck(this)
        }

        // 后台保活增强：跳系统无障碍页让用户开启（仅监听应用切换，不读取屏幕内容）
        findViewById<android.view.View>(R.id.item_keepalive).setOnClickListener {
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

        // ========== 位置模拟 ==========

        // 默认地图选择（持久化到底图，地图选择器打开即应用）
        findViewById<android.view.View>(R.id.item_default_map).setOnClickListener {
            val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val current = prefs.getInt(KEY_DEFAULT_MAP, DEFAULT_MAP_INDEX)
            val dialog = AlertDialog.Builder(this, R.style.Theme_GhostLocation_Dialog)
                .setTitle("选择默认地图")
                .setSingleChoiceItems(mapSources, current) { dialog, which ->
                    saveSetting(KEY_DEFAULT_MAP, which)
                    tvDefaultMap.text = mapSources[which]
                    dialog.dismiss()
                }
                .setNegativeButton("取消", null)
                .create()
            DialogStyleHelper.styleDialog(dialog)
            dialog.show()
        }

        // ========== 模拟APP启动 ==========
        switchHideOnStart.setOnCheckedChangeListener { _, isChecked ->
            saveSetting(KEY_HIDE_ON_START, isChecked)
            Toast.makeText(this, if (isChecked) "已开启：模拟启动后本应用自动退至后台" else "已关闭", Toast.LENGTH_SHORT).show()
        }

        // ========== 模拟APP重启(ROOT) ==========
        switchRestartAppRoot.setOnCheckedChangeListener { _, isChecked ->
            if (!isChecked) {
                saveSetting(KEY_RESTART_APP_ROOT, false)
                return@setOnCheckedChangeListener
            }
            // 开启：需要 ROOT
            if (!switchRootFeature.isChecked) {
                switchRestartAppRoot.isChecked = false
                showRootAlert("需要先开启 ROOT",
                    "「模拟APP重启」需要先开启「功能增强/ROOT权限」。\n\n" +
                    "请先开启该开关并确保已获取 ROOT 授权。")
                return@setOnCheckedChangeListener
            }
            lifecycleScope.launch {
                if (RootCommand.isRootAvailable()) {
                    saveSetting(KEY_RESTART_APP_ROOT, true)
                    showRootAlert("模拟APP重启已启用",
                        "已检测到 ROOT 授权。\n\n" +
                        "重启目标应用时会通过 ROOT 先强制停止再启动，" +
                        "使其重新读取模拟位置。")
                } else {
                    switchRestartAppRoot.isChecked = false
                    showRootAlert("需要 ROOT 权限",
                        "当前设备未授权 ROOT，「模拟APP重启」无法生效。\n\n" +
                        "请在授权管理（如 Magisk）中允许本应用 ROOT 权限后重试。")
                }
            }
        }

        // ========== 功能增强/ROOT权限 ==========
        switchRootFeature.setOnCheckedChangeListener { _, isChecked ->
            if (!isChecked) {
                saveSetting(KEY_ROOT_FEATURE, false)
                tvRootStatus.text = "NO/ROOT"
                if (switchRestartAppRoot.isChecked) switchRestartAppRoot.isChecked = false
                return@setOnCheckedChangeListener
            }
            // 开启：真实探测 ROOT 授权，弹出确认/警告
            tvRootStatus.text = "检测中…"
            lifecycleScope.launch {
                if (!switchRootFeature.isChecked) return@launch
                val ok = RootCommand.isRootAvailable()
                if (ok) {
                    saveSetting(KEY_ROOT_FEATURE, true)
                    tvRootStatus.text = "YES/ROOT(已授权)"
                    showRootAlert("ROOT 已授权",
                        "已检测到 ROOT 授权。\n\nROOT 增强功能（模拟APP重启等）现已可用。")
                } else {
                    switchRootFeature.isChecked = false
                    showRootAlert("需要 ROOT 权限",
                        "当前设备未获取 ROOT 权限或未授权本应用。\n\n" +
                        "「功能增强/ROOT权限」需要 ROOT 才能生效。\n" +
                        "请先 ROOT 设备并在授权管理（如 Magisk）中允许本应用，再开启本开关。")
                }
            }
        }

        // 点击整行也可切换
        findViewById<android.view.View>(R.id.item_root_feature).setOnClickListener {
            switchRootFeature.isChecked = !switchRootFeature.isChecked
        }

        // ========== 基站模拟开关 ==========
        switchBasestation.setOnCheckedChangeListener { _, isChecked ->
            saveSetting(KEY_BASESTATION_SWITCH, isChecked)
            if (isChecked) {
                val towers = CellTowerMockProvider.MockManager.getMockTowers(this)
                if (towers.isEmpty()) {
                    Toast.makeText(this, "请先在「附近基站」扫描并应用真实基站", Toast.LENGTH_LONG).show()
                } else {
                    CellTowerMockProvider.MockManager.enableMock(this, towers)
                }
                Toast.makeText(this, if (towers.isEmpty()) "基站模拟已开启（待应用基站）" else "基站模拟已开启（${towers.size} 个基站）", Toast.LENGTH_SHORT).show()
            } else {
                CellTowerMockProvider.MockManager.disableMock(this)
                Toast.makeText(this, "基站模拟已关闭", Toast.LENGTH_SHORT).show()
            }
            updateBasestationCount()
        }

        findViewById<android.view.View>(R.id.item_basestation_switch).setOnClickListener {
            switchBasestation.isChecked = !switchBasestation.isChecked
        }

        // ========== WiFi模拟开关 ==========
        switchWifi.setOnCheckedChangeListener { _, isChecked ->
            saveSetting(KEY_WIFI_SWITCH, isChecked)
            if (isChecked) {
                val wifis = WifiMockProvider.MockManager.getMockWifis(this)
                if (wifis.isEmpty()) {
                    Toast.makeText(this, "请先在「附近 WiFi」扫描并应用真实 WiFi", Toast.LENGTH_LONG).show()
                } else {
                    WifiMockProvider.MockManager.enableMock(this, wifis)
                }
                Toast.makeText(this, if (wifis.isEmpty()) "WiFi模拟已开启（待应用 WiFi）" else "WiFi模拟已开启（${wifis.size} 个 WiFi）", Toast.LENGTH_SHORT).show()
            } else {
                WifiMockProvider.MockManager.disableMock(this)
                Toast.makeText(this, "WiFi模拟已关闭", Toast.LENGTH_SHORT).show()
            }
            updateWifiCount()
        }

        findViewById<android.view.View>(R.id.item_wifi_switch).setOnClickListener {
            switchWifi.isChecked = !switchWifi.isChecked
        }

        // ========== 其它功能 ==========

        // 记忆上次位置
        switchRememberLast.setOnCheckedChangeListener { _, isChecked ->
            saveSetting(KEY_REMEMBER_LAST, isChecked)
            Toast.makeText(this, if (isChecked) "已开启：下次启动自动恢复上次模拟位置" else "已关闭", Toast.LENGTH_SHORT).show()
        }

        // ========== 后台与耗电：耗电行为控制 ==========
        switchPowerBehavior.setOnCheckedChangeListener { _, isChecked ->
            saveSetting(KEY_POWER_BEHAVIOR, isChecked)
            updatePowerBehaviorText(isChecked)
            // 重新开启保活时，清除「开模拟不再提示」标记，便于以后关闭还能再提醒一次
            if (isChecked) {
                getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .edit().putBoolean(KEY_POWER_BEHAVIOR_TIP_DISMISSED, false).apply()
                Toast.makeText(this, "已开启后台常驻保活（推荐）", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, "已切换为省电模式：后台模拟可能偶发失效", Toast.LENGTH_SHORT).show()
            }
        }
        findViewById<android.view.View>(R.id.item_power_behavior).setOnClickListener {
            switchPowerBehavior.isChecked = !switchPowerBehavior.isChecked
        }

        // ========== SSL 证书校验（真实功能，替代原版 SSL.java/Xoenee 四个死条目） ==========
        switchSslVerify.setOnCheckedChangeListener { _, isChecked ->
            SslManager.setStrictVerification(this, isChecked)
            updateSslVerifyHint(isChecked)
            Toast.makeText(
                this,
                if (isChecked) "已开启：严格校验 HTTPS 证书，防止中间人劫持" else "已关闭：信任所有证书（仅限抓包调试，存在安全风险）",
                Toast.LENGTH_SHORT
            ).show()
        }
        findViewById<android.view.View>(R.id.item_ssl_verify).setOnClickListener {
            switchSslVerify.isChecked = !switchSslVerify.isChecked
        }

        // 数据导出
        findViewById<android.view.View>(R.id.item_export).setOnClickListener {
            exportData()
        }

        // 数据导入
        findViewById<android.view.View>(R.id.item_import).setOnClickListener {
            importData()
        }

        // 联系客服人
        findViewById<android.view.View>(R.id.item_contact_service).setOnClickListener {
            showContactServiceDialog()
        }

        // 免费用户 → 跳会员中心
        findViewById<android.view.View>(R.id.item_free_user).setOnClickListener {
            Toast.makeText(this, "开通会员解锁全部高级功能", Toast.LENGTH_SHORT).show()
            // 跳转支付页或会员中心
            startActivity(Intent(this, PayActivity::class.java))
        }

        // 清空历史
        findViewById<android.view.View>(R.id.item_clear_history).setOnClickListener {
            AlertDialog.Builder(this, R.style.Theme_GhostLocation_Dialog)
                .setTitle("清空历史")
                .setMessage("确定要清空所有历史位置记录吗？此操作不可撤销。")
                .setPositiveButton("确定") { _, _ ->
                    LocationStorage.clearAll(this)
                    Toast.makeText(this, "历史记录已清空", Toast.LENGTH_SHORT).show()
                }
                .setNegativeButton("取消", null)
                .show()
        }

        // 隐私协议：返回主界面并自动展开「更多」抽屉（含用户协议/隐私政策/会员条款等全部条款）
        findViewById<android.view.View>(R.id.item_privacy).setOnClickListener {
            val intent = Intent(this, MainActivity::class.java).apply {
                putExtra(MainActivity.EXTRA_OPEN_DRAWER, MainActivity.DRAWER_MORE)
                addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            startActivity(intent)
            finish()
        }

        // 联系开发者
        findViewById<android.view.View>(R.id.item_contact_developer).setOnClickListener {
            sendEmailToDeveloper()
        }
    }

    // ========== 对话框与工具方法 ==========

    private fun showNumberInputDialog(
        title: String,
        hint: String,
        currentValue: String,
        min: Float,
        max: Float,
        isFloat: Boolean = false,
        onConfirm: (Float) -> Unit
    ) {
        val et = EditText(this).apply {
            setText(currentValue)
            setHint(hint)
            setTextColor(resources.getColor(R.color.text_primary, null))
            setHintTextColor(resources.getColor(R.color.text_secondary, null))
            setPadding(48, 32, 48, 32)
            inputType = if (isFloat) {
                android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL
            } else {
                android.text.InputType.TYPE_CLASS_NUMBER
            }
        }

        val dialog = AlertDialog.Builder(this, R.style.Theme_GhostLocation_Dialog)
            .setTitle(title)
            .setView(et)
            .setPositiveButton("确定") { _, _ ->
                val input = et.text.toString()
                val value = input.toFloatOrNull()
                if (value == null) {
                    Toast.makeText(this, "请输入有效数字", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                if (value < min || value > max) {
                    Toast.makeText(this, "请输入 $min ~ $max 之间的值", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                onConfirm(value)
            }
            .setNegativeButton("取消", null)
            .create()
        DialogStyleHelper.styleDialog(dialog)
        dialog.show()
    }

    /**
     * 数据导出（文件级）：把全部已存位置写成 JSON 文件，
     * 保存到公共「下载 / GhostLocation」目录，用户可用文件管理器直接看到、拷走。
     */
    private fun exportData() {
        val result = DataTransferManager.exportToFile(this)
        if (result == null) {
            Toast.makeText(this, "没有可导出的数据", Toast.LENGTH_SHORT).show()
            return
        }
        Toast.makeText(
            this,
            "已导出：${result.fileName}\n位置：${DataTransferManager.exportDirDescription()}",
            Toast.LENGTH_LONG
        ).show()
    }

    /**
     * 数据导入（文件级）：自动扫描「下载 / GhostLocation」目录下的备份文件并列出，
     * 选中后解析并追加到现有列表（不覆盖）。
     * 重装 App 后只要该目录的备份还在，点这里就能自动发现并恢复。
     */
    private fun importData() {
        val backups = DataTransferManager.scanBackups(this)
        if (backups.isEmpty()) {
            Toast.makeText(
                this,
                "未在「${DataTransferManager.exportDirDescription()}」找到备份文件",
                Toast.LENGTH_LONG
            ).show()
            return
        }

        // 不用 setItems：appcompat AlertDialog 在 Material3 主题下列表条目不渲染（实测空列表），
        // 改为自建容器逐条添加，样式与行为完全可控。
        val container = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(0, dp(4), 0, dp(4))
        }
        var selected: DataTransferManager.BackupFile = backups.first()
        val items = mutableListOf<android.widget.TextView>()

        fun refreshSelection() {
            items.forEachIndexed { i, tv ->
                val on = backups[i] === selected || backups[i].uri == selected.uri
                tv.background = ContextCompat.getDrawable(
                    tv.context,
                    if (on) R.drawable.bg_dialog_btn_primary else R.drawable.bg_dialog_btn_secondary
                )
                tv.setTextColor(
                    if (on) android.graphics.Color.WHITE
                    else ContextCompat.getColor(tv.context, R.color.text_primary)
                )
            }
        }

        backups.forEach { backup ->
            val tv = android.widget.TextView(this).apply {
                text = backup.name
                textSize = 14f
                gravity = android.view.Gravity.CENTER_VERTICAL
                setPadding(dp(20), dp(14), dp(20), dp(14))
                setOnClickListener {
                    selected = backup
                    refreshSelection()
                }
            }
            items.add(tv)
            container.addView(
                tv,
                android.widget.LinearLayout.LayoutParams(
                    android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                    android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { setMargins(dp(16), dp(4), dp(16), 0) }
            )
        }
        refreshSelection() // 默认选中最新一份

        val dialog = AlertDialog.Builder(this, R.style.Theme_GhostLocation_Dialog)
            .setTitle("选择备份文件")
            .setMessage("共发现 ${backups.size} 个备份（最新在上，点击可选中）")
            .setView(container)
            .setPositiveButton("确定", null)
            .setNegativeButton("取消", null)
            .create()
        DialogStyleHelper.styleDialog(dialog)
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            dialog.dismiss()
            val (added, skipped) = DataTransferManager.importFromUri(this, selected.uri)
            val msg = when {
                added > 0 && skipped > 0 -> "成功导入 $added 条，跳过 $skipped 条"
                added > 0 -> "成功导入 $added 条"
                else -> "导入失败：无可导入数据（免费用户最多保存 2 条）"
            }
            Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
        }
    }

    private fun dp(v: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    private fun showContactServiceDialog() {
        AlertDialog.Builder(this, R.style.Theme_GhostLocation_Dialog)
            .setTitle("联系客服")
            .setMessage("如有问题请通过以下方式联系我们：\n\nEmail: eakecn@qq.com\n微信：eakecn")
            .setPositiveButton("复制邮箱") { _, _ ->
                val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                val clip = android.content.ClipData.newPlainText("email", "eakecn@qq.com")
                clipboard.setPrimaryClip(clip)
                Toast.makeText(this, "邮箱已复制", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("关闭", null)
            .show()
    }

    private fun showPrivacyPolicy() {
        val message = """
            隐私政策

            1. 本程序不会收集、上传任何用户个人数据
            2. 所有位置数据仅存储在本地设备
            3. 网络请求仅用于地图瓦片加载和地理编码服务
            4. 不会向第三方共享任何用户信息
            5. 支付功能仅通过微信支付官方接口处理

            如有疑问请联系开发者：eakecn@qq.com
        """.trimIndent()

        AlertDialog.Builder(this, R.style.Theme_GhostLocation_Dialog)
            .setTitle("隐私政策")
            .setMessage(message)
            .setPositiveButton("确定", null)
            .show()
    }

    private fun sendEmailToDeveloper() {
        val intent = Intent(Intent.ACTION_SENDTO).apply {
            data = Uri.parse("mailto:eakecn@qq.com")
            putExtra(Intent.EXTRA_SUBJECT, "GhostLocation 反馈")
        }
        try {
            startActivity(intent)
        } catch (e: Exception) {
            Toast.makeText(this, "无法打开邮件客户端", Toast.LENGTH_SHORT).show()
        }
    }

    private fun updatePowerBehaviorText(isOn: Boolean) {
        tvPowerBehavior.text = if (isOn) {
            "后台常驻保活（推荐）：保证锁屏/后台模拟稳定，会增加少量耗电"
        } else {
            "省电模式：允许系统休眠，后台模拟可能偶发失效"
        }
    }

    /**
     * 后台保活增强的状态文案。
     * 用系统级判据（读 Settings.Secure）而不是服务内实例 —— 进页时服务可能还没绑定完，
     * 用 instance 判会误显示「未开启」。
     */
    private fun updateKeepaliveText() {
        tvKeepalive.text = if (MockAccessibilityService.isEnabledInSystem(this)) {
            "已开启：避免后台被系统冻结导致定位中断"
        } else {
            "未开启：后台可能被系统冻结、导致定位中断，建议开启"
        }
    }

    /** 从系统无障碍页返回后刷新状态 */
    override fun onResume() {
        super.onResume()
        if (::tvKeepalive.isInitialized) {
            updateKeepaliveText()
        }
    }

    private fun updateSslVerifyHint(isStrict: Boolean) {
        tvSslVerifyHint.text = if (isStrict) {
            "已开启：所有网络请求严格校验 HTTPS 证书（推荐）"
        } else {
            "已关闭：信任所有证书，可用于抓包调试（存在中间人攻击风险）"
        }
    }

    private fun maybeShowPowerBehaviorConsent() {
        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (prefs.getBoolean(KEY_POWER_BEHAVIOR_CONSENT, false)) return
        // 软件默认：开启后台常驻保活（保证模拟在锁屏/后台也能稳定生效）
        AlertDialog.Builder(this, R.style.Theme_GhostLocation_Dialog)
            .setTitle("耗电行为控制")
            .setMessage(
                "为保证虚拟定位在锁屏、后台也能稳定生效，软件默认开启「后台常驻保活」" +
                "（保持 CPU 唤醒），这会占用极少量额外电量。\n\n" +
                "是否同意采用此默认设置？\n" +
                "· 同意：采用推荐默认（后台常驻保活）\n" +
                "· 自定义：可改为省电模式（允许系统休眠，但后台模拟可能偶发失效）"
            )
            .setPositiveButton("同意（默认）") { _, _ ->
                prefs.edit().putBoolean(KEY_POWER_BEHAVIOR_CONSENT, true)
                    .putBoolean(KEY_POWER_BEHAVIOR, true).apply()
                switchPowerBehavior.isChecked = true
                updatePowerBehaviorText(true)
            }
            .setNegativeButton("自定义") { _, _ ->
                prefs.edit().putBoolean(KEY_POWER_BEHAVIOR_CONSENT, true).apply()
                // 不改动默认，交由此处开关由用户自行设置
            }
            .setCancelable(false)
            .show()
    }

    private fun saveSetting(key: String, value: Any) {
        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val editor = prefs.edit()
        when (value) {
            is Int -> editor.putInt(key, value)
            is Float -> editor.putFloat(key, value)
            is Boolean -> editor.putBoolean(key, value)
            is String -> editor.putString(key, value)
        }
        editor.apply()
    }
}
