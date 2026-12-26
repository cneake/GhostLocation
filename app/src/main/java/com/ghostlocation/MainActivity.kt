package com.ghostlocation


import android.Manifest
import androidx.appcompat.app.AlertDialog
import android.content.*
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.Uri
import android.telephony.TelephonyManager
import android.net.wifi.WifiManager
import android.net.wifi.ScanResult
import android.text.Html
import android.text.Spanned
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.drawerlayout.widget.DrawerLayout
import com.google.android.material.navigation.NavigationView
import com.google.android.material.internal.NavigationMenuView
import kotlinx.coroutines.*
import com.ghostlocation.R.*
import com.ghostlocation.R.id.*
import com.ghostlocation.R.layout.*
import com.ghostlocation.R.style.*

@Suppress("UNUSED_PARAMETER", "MemberVisibilityCanBePrivate")
class MainActivity : AppCompatActivity() {

    companion object {
        private const val PREF_THEME = "user_theme"
        private const val PREF_APPEARANCE = "appearance"
        private const val TAG = "MainActivity"
        const val THEME_CYAN = "cyan"
        const val THEME_ORANGE = "orange"
        const val THEME_PINK = "pink"
        const val THEME_PURPLE = "purple"
        const val REQUEST_OPEN_DOCUMENT = 1001
        const val REQUEST_MAP_PICKER = 1002

        /** 启动参数：要求进入时自动展开指定抽屉 */
        const val EXTRA_OPEN_DRAWER = "ghost_open_drawer"
        const val DRAWER_MAIN = "main"   // 左抽屉（功能设置/会员中心等）
        const val DRAWER_MORE = "more"   // 右抽屉（更多/条款：用户协议·隐私政策等）
        const val REQUEST_PERMISSIONS = 1003
        const val REQUEST_CELL = 1004
        const val REQUEST_WIFI = 1005
        const val REQUEST_SETUP_LOCATION = 1006
        const val REQUEST_SETUP_BATTERY = 1007
    }

    // === 状态变量 ===
    private var currentMode: String = "noroot"
    private var isSimulating: Boolean = false
    private var tvDeviation: TextView? = null
    private var deviationHandler: Handler? = null
    private val deviationRunnable = object : Runnable {
        override fun run() {
            updateDeviationUI()
            deviationHandler?.postDelayed(this, 1000)
        }
    }
    private var pendingImportFilePath: String? = null
    private val mainScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var importDialog: AlertDialog? = null
    private var pendingCellScan: (() -> Unit)? = null
    private var pendingWifiScan: (() -> Unit)? = null

    // === UI 控件 ===
    private lateinit var btnModeNoRoot: TextView
    private lateinit var btnModeRoot: TextView
    private lateinit var btnToggleSimulation: Button
    private var btnRepin: Button? = null
    private lateinit var tvEmptyHistory: TextView
    private lateinit var historyList: android.widget.LinearLayout
    private lateinit var navView: NavigationView
    private lateinit var drawerLayout: androidx.drawerlayout.widget.DrawerLayout
    private lateinit var btnMenu: ImageView
    private lateinit var btnSettings: ImageView
    private lateinit var navViewMore: NavigationView

    // === BroadcastReceiver ===
    private val mockErrorReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val error = intent?.getStringExtra("error") ?: return

        }
    }

    // ════ 生命周期 ════

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(layout.activity_main)
        UserManager.init(this)
        NativeInjector.init(this)
        // 应用 SSL 证书校验策略（设置页开关，默认严格校验）
        SslManager.init(this)
        initViews()
        // 首启（或条款版本升级）强制阅读并同意用户协议与隐私政策
        if (TermsManager.needsConsent(this)) {
            showTermsConsentDialog { enterApp() }
        } else {
            enterApp()
        }
        // 启动参数：要求进入时自动展开指定抽屉（来自设置页「隐私协议」等入口）
        handleOpenDrawerIntent(intent)
        // 拉黑检查与后台同步已迁移到 enterApp()（打开即用本地缓存立即弹封禁提示，再异步刷新）
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleOpenDrawerIntent(intent)
    }

    /** 若启动参数携带 EXTRA_OPEN_DRAWER，则自动展开对应抽屉 */
    private fun handleOpenDrawerIntent(intent: Intent?) {
        val which = intent?.getStringExtra(EXTRA_OPEN_DRAWER)
        if (which == DRAWER_MORE) {
            drawerLayout.openDrawer(android.view.Gravity.END)
        } else if (which == DRAWER_MAIN) {
            drawerLayout.openDrawer(android.view.Gravity.START)
        }
    }

    /** 通过条款同意后进入应用：游客可直接进入（设置向导 → 刷新主界面）；登录仅用于会员/支付等按需场景 */
    private fun enterApp() {
        afterAuth()
    }

    /** 登录/注册通过后：设置向导 → 刷新主界面；并打开即弹封禁提示 */
    private fun afterAuth() {
        if (SetupWizard.needsSetup(this)) {
            SetupWizard.startWizard(this) { refreshAll() }
        } else {
            refreshAll()
        }
        checkAnnouncements()
        // 启动静默检查更新（24h 限频，有新版本才弹窗）
        UpdateManager.maybeAutoCheck(this)
        // 打开即检查封禁：本地缓存优先弹窗，再异步刷新服务端最新提示（仅拦截模拟，其余主界面功能不限制）
        checkBlockedOnLaunch()
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode == RESULT_OK) {
            when (requestCode) {
                REQUEST_OPEN_DOCUMENT -> {
                    data?.data?.let { uri -> handleSelectedImportFile(uri) }
                }
                REQUEST_MAP_PICKER -> {
                    data?.let { intent ->
                        val lat = intent.getDoubleExtra("extra_lat", 0.0)
                        val lng = intent.getDoubleExtra("extra_lng", 0.0)
                        val addr = intent.getStringExtra("extra_addr") ?: ""
                        if (lat != 0.0 && lng != 0.0) {
                            val name = addr.ifEmpty { "地图位置" }
                            if (!enforceFreeAddressLimit()) return@let
                            val result = LocationStorage.addLocation(this, name, addr, lat, lng, isPaid = MembershipManager.isPaid(this))
                            if (result != null) {
                                LocationStorage.setCurrentLocation(this, result.id)
                                renderHistoryList()
                                refreshAll()
                                // 仅设为当前模拟目标，不自动启动；启动模拟必须由用户手动点击
                                android.widget.Toast.makeText(this, "已添加位置，请手动点击「开启模拟」启动", android.widget.Toast.LENGTH_SHORT).show()
                            } else {
                                android.util.Log.w("GL", "addLocation returned null (free limit?)")
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_PERMISSIONS) {
            if (grantResults.isNotEmpty() && grantResults.all { it == PackageManager.PERMISSION_GRANTED }) {
                checkServiceStatus()
            }
        } else if (requestCode == REQUEST_SETUP_LOCATION) {
            SetupWizard.onLocationPermissionResult(this, grantResults)
        } else if (requestCode == REQUEST_CELL) {
            pendingCellScan?.invoke()
            pendingCellScan = null
        } else if (requestCode == REQUEST_WIFI) {
            pendingWifiScan?.invoke()
            pendingWifiScan = null
        }
    }

    /** remember_last：本进程内仅自动恢复一次，避免 onResume 反复触发 */
    private var didAutoRestore = false

    override fun onResume() {
        super.onResume()
        checkPaidStatus()
        refreshAll()
        updateNavHeader()
        // registerReceiver 按 SDK 版本
        try {
            val filter = IntentFilter("com.ghostlocation.MOCK_ERROR")
            if (android.os.Build.VERSION.SDK_INT >= 33) {
                try {
                    val flag = Class.forName("android.content.Context").getField("RECEIVER_NOT_EXPORTED").getInt(null)
                    registerReceiver(mockErrorReceiver, filter, flag)
                } catch (_: Exception) {
                    registerReceiver(mockErrorReceiver, filter)
                }
            } else {
                registerReceiver(mockErrorReceiver, filter)
            }
        } catch (_: Exception) { }
        // 从 SharedPreferences 恢复模拟状态
        val prefs = getSharedPreferences("location_config", Context.MODE_PRIVATE)
        isSimulating = prefs.getBoolean("enabled", false)
        checkServiceStatus()

        // remember_last：本次进入仅尝试一次自动恢复上次模拟点（前提是开启了该开关且上次在模拟）
        if (!didAutoRestore) {
            didAutoRestore = true
            maybeAutoRestoreLastLocation()
        }
        checkAnnouncements()

        // 从悬浮窗权限设置页返回后，自动启用摇杆（减少用户操作：无需再点一次）
        if (pendingJoystickStart && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.M
            && Settings.canDrawOverlays(this)) {
            pendingJoystickStart = false
            try {
                startService(Intent(this, JoystickService::class.java))
                Toast.makeText(this, "摇杆已启动", Toast.LENGTH_SHORT).show()
            } catch (_: Exception) { }
        }
        // 封禁兜底：回到前台时若仍被封且弹窗未显示，立即拦截（防旋转/其它路径绕过）
        if (DeviceTrialStore.isBlocked(this) && blockedDialog == null) {
            showBlockedDialog(DeviceTrialStore.getBlockedMessage(this))
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        try { unregisterReceiver(mockErrorReceiver) } catch (_: Exception) { }
        mainScope.cancel()
    }

    // ════ 初始化 ════

    private fun initViews() {
        drawerLayout = findViewById(id.drawer_layout)
        btnMenu = findViewById(id.btn_menu)
        btnSettings = findViewById(id.btn_settings)
        btnMenu.setOnClickListener { drawerLayout.openDrawer(android.view.Gravity.START) }
        btnSettings.setOnClickListener { startActivity(Intent(this, SettingsActivity::class.java)) }
        btnToggleSimulation = findViewById(id.btn_toggle_simulation)
        tvDeviation = findViewById(id.tv_deviation)
        btnToggleSimulation.setOnClickListener { toggleSimulation() }
        btnRepin = findViewById(id.btn_repin)
        btnRepin?.setOnClickListener { repinLocation() }
        btnModeNoRoot = findViewById(id.btn_mode_noroot)
        btnModeRoot = findViewById(id.btn_mode_root)
        btnModeRoot.setOnClickListener { onModeSelected(it) }
        btnModeNoRoot.setOnClickListener { onModeSelected(it) }
        tvEmptyHistory = findViewById(id.tv_empty_history)
        historyList = findViewById(id.history_list)
        navView = findViewById(id.nav_view)
        removeNavDividers(navView)

        // 右侧快捷图标 - 点击事件（基站/摇杆/WiFi 均为会员专属）
        // 注意：点击事件绑定到图标+文字的父布局，避免点文字时事件冒泡到卡片触发编辑弹窗
        findViewById<View>(id.layout_basestation)?.setOnClickListener {
            requireFeature(MembershipManager.Feature.BASESTATION_MOCK) { showCellTowerDialog() }
        }
        findViewById<View>(id.layout_joystick)?.setOnClickListener {
            requireFeature(MembershipManager.Feature.JOYSTICK) { showJoystickSetupDialog() }
        }
        findViewById<View>(id.layout_add)?.setOnClickListener { showAddLocationMenu() }
        findViewById<ImageView>(id.btn_search_history)?.setOnClickListener { showHistoryLocationsDialog() }
        findViewById<View>(id.card_current_location)?.setOnClickListener {
            val current = LocationStorage.getCurrentLocation(this)
            if (current != null) showEditLocationDialog(current) else showAddLocationMenu()
        }

        syncModeUI()
        renderHistoryList()
        navViewMore = findViewById(id.nav_view_more)
        removeNavDividers(navViewMore)
        setupNavigationDrawer()
        setupMoreDrawer()
    }

    private fun setupNavigationDrawer() {
        navView.setNavigationItemSelectedListener { item ->
            when (item.itemId) {
                id.nav_location_sim -> showAddLocationMenu()
                id.nav_route_sim -> showAddLocationMenu()
                id.nav_wifi_sim -> requireFeature(MembershipManager.Feature.WIFI_MOCK) { showWifiScanDialog() }
                id.nav_indep_sim -> showModeSwitchDialog()
                id.nav_gps -> showAddLocationMenu()
                id.nav_basestation -> requireFeature(MembershipManager.Feature.BASESTATION_MOCK) { showCellTowerDialog() }
                id.nav_wifi -> requireFeature(MembershipManager.Feature.WIFI_MOCK) { showWifiScanDialog() }
                id.nav_vip -> showVipCenterDialog()
                id.nav_settings -> startActivity(Intent(this, SettingsActivity::class.java))
                id.nav_mode -> showModeSwitchDialog()
                id.nav_appearance -> showAppearanceDialog()
                id.nav_update_interval -> showUpdateIntervalDialog()
                id.nav_more_share -> shareApp()
                id.nav_more_feedback -> sendFeedback()
                id.nav_more_report -> showReportDialog()
                id.nav_more_faq -> showFaqDialog()
                id.nav_alarm -> startActivity(Intent(this, AlarmListActivity::class.java))
            }
            true
        }
    }

    private fun setupMoreDrawer() {
        navViewMore.setNavigationItemSelectedListener { item ->
            when (item.itemId) {
                id.nav_terms_user_agreement -> showDocDialog("user_agreement", "用户协议")
                id.nav_terms_privacy -> showDocDialog("privacy", "隐私政策")
                id.nav_terms_membership -> showDocDialog("membership", "会员服务条款")
                id.nav_terms_disclaimer -> showDocDialog("disclaimer", "免责声明")
                id.nav_terms_acceptable -> showDocDialog("acceptable_use", "合法使用规范")
                id.nav_terms_announcement -> showAnnouncementsPage()
                id.nav_terms_changelog -> showDocDialog("changelog", "更新日志")
                id.nav_terms_about -> showDocDialog("about", "关于我们")
            }
            drawerLayout.closeDrawer(android.view.Gravity.END)
            true
        }
    }

    /** 移除 NavigationView 默认 item 分隔线，让 group 之间保持干净 */
    private fun removeNavDividers(nav: NavigationView) {
        val menuView = nav.getChildAt(0) as? NavigationMenuView ?: return
        try {
            while (menuView.itemDecorationCount > 0) {
                menuView.removeItemDecorationAt(0)
            }
        } catch (_: Exception) { }
    }

    private fun showUpdateIntervalDialog() {
        val prefs = getSharedPreferences("ghost_settings", Context.MODE_PRIVATE)
        val labels = arrayOf(
            "极速（约 10 毫秒/次）",
            "快速（约 50 毫秒/次）",
            "普通（约 200 毫秒/次）",
            "慢速（约 1000 毫秒/次）"
        )
        val values = intArrayOf(10, 50, 200, 1000)
        val current = prefs.getInt("mock_update_interval", 50).coerceAtLeast(5)
        val checked = values.indexOfFirst { it >= current }.let { if (it < 0) 1 else it }
        AlertDialog.Builder(this)
            .setTitle("位置模拟更新频率")
            .setMessage("频率越高越流畅、压制真实定位回弹越强，但更耗电且易引起设备卡顿；频率越低越省电。默认「快速(50ms)」已足够，不建议选极速。")
            .setSingleChoiceItems(labels, checked) { d, which ->
                prefs.edit().putInt("mock_update_interval", values[which]).apply()
                d.dismiss()
                Toast.makeText(this, "更新频率已设为：${labels[which]}", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("取消", null)
            .create().also { DialogStyleHelper.styleDialog(it) }
            .show()
    }

    // ════ 业务方法 ════

    private fun renderHistoryList() {
        val locations = LocationStorage.getAllLocations(this)
        historyList.removeAllViews()
        if (locations.isEmpty()) {
            tvEmptyHistory.visibility = View.VISIBLE
        } else {
            tvEmptyHistory.visibility = View.GONE
            // 设备真实 GPS 位置（已过滤 mock），用于计算「实际位置 ↔ 该地址」的距离
            val realGps = getRealGpsLocation()
            locations.take(20).forEach { loc ->
                val itemView = layoutInflater.inflate(layout.item_history_location, historyList, false)
                itemView.findViewById<TextView>(id.tv_name)?.text = loc.name
                itemView.findViewById<TextView>(id.tv_address)?.text = loc.address
                itemView.findViewById<TextView>(id.tv_coords)?.text = String.format("%.6f, %.6f", loc.latitude, loc.longitude)
                // 距离 = 真实 GPS 位置 → 该位置（正在模拟的那项即「真实位置 ↔ 模拟地址」距离）
                val distTv = itemView.findViewById<TextView>(id.tv_distance)
                if (realGps != null) {
                    val km = haversine(realGps.first, realGps.second, loc.latitude, loc.longitude)
                    distTv?.visibility = View.VISIBLE
                    distTv?.text = "距真实位置 ${formatDistance(km)}"
                    distTv?.setTextColor(resources.getColor(R.color.teal_light, null))
                } else {
                    distTv?.visibility = View.VISIBLE
                    distTv?.text = "--"
                    distTv?.setTextColor(resources.getColor(R.color.text_secondary, null))
                }
                itemView.setOnClickListener { switchToLocation(loc) }
                itemView.setOnLongClickListener { showEditLocationDialog(loc); true }
                // 删除按钮：移除该历史位置；若删除的是正在模拟的当前位置，先停止模拟
                itemView.findViewById<View>(id.btn_delete)?.setOnClickListener {
                    val wasCurrent = LocationStorage.getCurrentLocation(this)?.id == loc.id
                    LocationStorage.removeLocation(this, loc.id)
                    if (wasCurrent && isSimulating) {
                        stopSimulation()
                    }
                    Toast.makeText(this, "已删除「${loc.name}」", Toast.LENGTH_SHORT).show()
                    refreshAll()
                }
                historyList.addView(itemView)
            }
        }
    }

    /** Haversine 公式计算两点间球面距离（单位：km） */
    private fun haversine(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Double {
        val R = 6371.0
        val dLat = Math.toRadians(lat2 - lat1)
        val dLng = Math.toRadians(lng2 - lng1)
        val sinDLat = Math.sin(dLat / 2)
        val sinDLng = Math.sin(dLng / 2)
        val a = sinDLat * sinDLat +
                Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2)) *
                sinDLng * sinDLng
        val c = 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a))
        return R * c
    }

    /** 格式化距离：<1 显示一位小数(m)，≥1 显示一位小数(km) */
    private fun formatDistance(km: Double): String {
        return if (km < 1.0) String.format("%.0fm", km * 1000) else String.format("%.1fkm", km)
    }

    /** 获取真实 GPS 位置（自动跳过 mock 位置，模拟中回退到缓存），返回 Pair<纬度, 经度> 或 null */
    private fun getRealGpsLocation(): Pair<Double, Double>? {
        return try {
            val lm = getSystemService(Context.LOCATION_SERVICE) as? android.location.LocationManager
                ?: return cachedRealGps()
            val providers = listOf(
                android.location.LocationManager.GPS_PROVIDER,
                android.location.LocationManager.NETWORK_PROVIDER,
                android.location.LocationManager.PASSIVE_PROVIDER
            )
            var best: android.location.Location? = null
            for (p in providers) {
                val l = try { lm.getLastKnownLocation(p) } catch (_: SecurityException) { null } ?: continue
                @Suppress("DEPRECATION")
                val isMock = try { l.isFromMockProvider } catch (_: Exception) { false }
                if (isMock) continue          // 跳过被模拟污染的位置
                val cur = best
                if (cur == null || l.time > cur.time) best = l
            }
            val real = best
            if (real != null) {
                // 缓存真实位置：模拟启动后各 provider 全被 mock 覆盖时仍可算距离
                getSharedPreferences("real_gps_cache", Context.MODE_PRIVATE).edit()
                    .putFloat("lat", real.latitude.toFloat())
                    .putFloat("lng", real.longitude.toFloat())
                    .apply()
                Pair(real.latitude, real.longitude)
            } else cachedRealGps()
        } catch (_: Exception) { cachedRealGps() }
    }

    /** 读取上次成功获取的真实 GPS 位置缓存 */
    private fun cachedRealGps(): Pair<Double, Double>? {
        val p = getSharedPreferences("real_gps_cache", Context.MODE_PRIVATE)
        val lat = p.getFloat("lat", Float.NaN)
        val lng = p.getFloat("lng", Float.NaN)
        return if (!lat.isNaN() && !lng.isNaN()) Pair(lat.toDouble(), lng.toDouble()) else null
    }

    private fun syncModeUI() {
        val isNoRoot = currentMode == "noroot"
        // 选中项：teal 实心背景 + 亮色文字；未选项：灰色描边 + 次要文字
        if (isNoRoot) {
            btnModeNoRoot.setBackgroundResource(R.drawable.mode_tab_active)
            btnModeNoRoot.setTextColor(resources.getColor(R.color.text_primary, null))
            btnModeRoot.setBackgroundResource(R.drawable.mode_tab_normal)
            btnModeRoot.setTextColor(resources.getColor(R.color.text_secondary, null))
        } else {
            btnModeRoot.setBackgroundResource(R.drawable.mode_tab_active)
            btnModeRoot.setTextColor(resources.getColor(R.color.text_primary, null))
            btnModeNoRoot.setBackgroundResource(R.drawable.mode_tab_normal)
            btnModeNoRoot.setTextColor(resources.getColor(R.color.text_secondary, null))
        }
        updateFeatureAccess()
    }

    private var pendingJoystickStart = false

    /** 摇杆设置弹窗：带真实设置项（默认值已填好），点「同意并启用」即默认设置完成并启动 */
    private fun showJoystickSetupDialog() {
        val view = layoutInflater.inflate(layout.dialog_joystick_setup, null)
        val dialog = AlertDialog.Builder(this).setView(view).create()
        DialogStyleHelper.styleDialog(dialog)

        // 速度档预设
        val speedPresets = arrayOf(
            1.0f to "1.0 m/s 步行",
            1.5f to "1.5 m/s 快走",
            3.0f to "3.0 m/s 跑步",
            10.0f to "10.0 m/s 开车",
            30.0f to "30.0 m/s 飞机"
        )
        var speedIdx = 0
        // 方向基准：north / device
        var directionNorth = true
        var locked = false
        var stepFreq = false

        // 读取已保存设置作为默认显示
        val saved = getSharedPreferences("joystick_settings", Context.MODE_PRIVATE)
        val savedSpeed = saved.getFloat("speed_preset", 1.0f)
        speedIdx = speedPresets.indexOfFirst { it.first == savedSpeed }.let { if (it < 0) 0 else it }
        directionNorth = (saved.getString("direction_base", "north") ?: "north") == "north"
        locked = saved.getBoolean("locked", false)
        stepFreq = saved.getBoolean("step_freq", false)

        val fieldSpeed = view.findViewById<TextView>(id.field_speed)
        val fieldDirection = view.findViewById<TextView>(id.field_direction)
        val swLock = view.findViewById<androidx.appcompat.widget.SwitchCompat>(id.sw_lock)
        val swStep = view.findViewById<androidx.appcompat.widget.SwitchCompat>(id.sw_step)

        fun refreshFields() {
            fieldSpeed?.text = speedPresets[speedIdx].second
            fieldDirection?.text = if (directionNorth) "相对于正北" else "相对于设备"
        }
        refreshFields()
        swLock?.isChecked = locked
        swStep?.isChecked = stepFreq

        fieldSpeed?.setOnClickListener {
            speedIdx = (speedIdx + 1) % speedPresets.size
            refreshFields()
        }
        fieldDirection?.setOnClickListener {
            directionNorth = !directionNorth
            refreshFields()
        }
        swLock?.setOnCheckedChangeListener { _, isChecked -> locked = isChecked }
        swStep?.setOnCheckedChangeListener { _, isChecked -> stepFreq = isChecked }

        view.findViewById<View>(id.btn_joystick_cancel)?.setOnClickListener { dialog.dismiss() }
        view.findViewById<View>(id.btn_joystick_enable)?.setOnClickListener {
            // 保存设置（默认值已填好，点同意即默认完成）
            saved.edit()
                .putFloat("speed_preset", speedPresets[speedIdx].first)
                .putString("direction_base", if (directionNorth) "north" else "device")
                .putBoolean("locked", locked)
                .putBoolean("step_freq", stepFreq)
                .apply()
            dialog.dismiss()
            startJoystickService()
        }
        dialog.show()
        dialog.window?.setLayout(
            (resources.displayMetrics.widthPixels * 0.92).toInt(),
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
    }

    /** 启动悬浮摇杆：无悬浮窗权限时跳应用详情页并标记为待启动，返回后 onResume 自动启用 */
    private fun startJoystickService() {
        // JoystickService 是悬浮窗 Service，需 SYSTEM_ALERT_WINDOW 权限
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.M && !Settings.canDrawOverlays(this)) {
            pendingJoystickStart = true
            try {
                // ColorOS 等国产 ROM 的通用悬浮窗列表经常不显示未授权应用，
                // 跳到应用详情页（权限管理）最稳，用户能找到「悬浮窗」开关。
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
                Toast.makeText(this, "请进入权限管理 → 悬浮窗，允许后返回将自动启用摇杆", Toast.LENGTH_LONG).show()
            } catch (_: Exception) { }
            return
        }
        try {
            startService(Intent(this, JoystickService::class.java))
            Toast.makeText(this, "摇杆已启动", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) { }
    }

    private fun toggleSimulation() {
        // 从 SharedPreferences 读取当前状态，决定是启动还是停止
        val prefs = getSharedPreferences("location_config", Context.MODE_PRIVATE)
        val enabled = prefs.getBoolean("enabled", false)
        if (enabled) {
            stopSimulation()
        } else {
            startSimulation()
        }
    }

    private fun startSimulation() {
        android.util.Log.i("GL", "startSimulation: ENTER")
        // 拉黑门禁：服务端标记禁用后，任何情况下都不允许开模拟，弹出后台自定义提示
        if (DeviceTrialStore.isBlocked(this)) {
            showBlockedDialog(DeviceTrialStore.getBlockedMessage(this))
            return
        }
        val current = LocationStorage.getCurrentLocation(this)
        android.util.Log.i("GL", "startSimulation: current=$current")
        if (current == null) {
            android.util.Log.i("GL", "startSimulation: no location, showing menu")
            showAddLocationMenu()
            return
        }
        // 会员/试用门禁：免费档 + 注册奖励均用完后，提示登录/注册或开通会员
        if (!MembershipManager.canSimulate(this)) {
            AlertDialog.Builder(this, R.style.Theme_GhostLocation_Dialog)
                .setTitle("免费试用已用完")
                .setMessage("您的免费试用额度已用完。登录或注册账号可再获 5 次模拟额度，或开通会员享受无限模拟。")
                .setPositiveButton("登录") { _, _ -> showLoginDialog(mustLogin = true) { showVipCenterDialog() } }
                .setNegativeButton("开通会员") { _, _ -> showVipCenterDialog() }
                .setCancelable(true)
                .create()
                .also { DialogStyleHelper.styleDialog(it) }
                .show()
            return
        }
        // 游客门禁：未与服务端同步过则不允许开模拟（避免离线新装白嫖），触发一次同步后提示重试
        if (!MembershipManager.isPaid(this) && !DeviceTrialStore.isServerSynced(this)) {
            DeviceTrialStore.syncFromServer(this)
            android.widget.Toast.makeText(this, "首次使用需联网激活免费试用，请稍候重试", android.widget.Toast.LENGTH_LONG).show()
            return
        }
        // 免费用户：消耗一次试用额度并提示剩余（免费池 + 注册奖励池合计）
        if (!MembershipManager.isPaid(this)) {
            MembershipManager.consumeSim(this)
            val remain = MembershipManager.getTotalRemainingSims(this)
            android.widget.Toast.makeText(this, "免费试用剩余 $remain 次", android.widget.Toast.LENGTH_SHORT).show()
        }
        // 后台省电模式提醒：关闭「后台常驻保活」后，开模拟自动提示一次（可勾选不再提示）
        val powerPrefs = getSharedPreferences("ghost_settings", Context.MODE_PRIVATE)
        val keepAwake = powerPrefs.getBoolean("power_behavior", true)
        val tipDismissed = powerPrefs.getBoolean("power_behavior_tip_dismissed", false)
        if (!keepAwake && !tipDismissed) {
            showPowerBehaviorTip { beginSimulation(current) }
            return
        }
        beginSimulation(current)
    }

    /** 封禁弹窗引用：用于解封时关闭、避免重复弹出 */
    private var blockedDialog: AlertDialog? = null

    /** 进入应用即检查封禁：本地缓存优先立即弹窗，再异步同步服务端最新提示（消息变化才重弹，避免重复） */
    private fun checkBlockedOnLaunch() {
        val localMsg = DeviceTrialStore.getBlockedMessage(this)
        if (DeviceTrialStore.isBlocked(this)) {
            showBlockedDialog(localMsg)
        }
        DeviceTrialStore.syncFromServer(this) { blocked, message ->
            runOnUiThread {
                if (blocked) {
                    // 仍被封：未弹过或文案变化才重弹（避免闪烁）
                    if (message != localMsg || blockedDialog == null) showBlockedDialog(message)
                } else {
                    // 服务端已解封：关闭封禁弹窗并恢复正常主界面
                    blockedDialog?.dismiss()
                    blockedDialog = null
                    refreshAll()
                }
            }
        }
    }

    /** 设备被拉黑：弹出后台自定义禁用提示（服务端 gl_trial_blocked_message 配置），并阻止一切模拟；点“我知道了”仅关闭弹窗，主界面其它功能不受影响 */
    private fun showBlockedDialog(message: String) {
        val msg = if (message.isBlank()) "你因违反使用规则，已被系统禁用。" else message
        blockedDialog?.dismiss()
        blockedDialog = AlertDialog.Builder(this, R.style.Theme_GhostLocation_Dialog)
            .setTitle("账号已被禁用")
            .setMessage(msg)
            .setPositiveButton("我知道了", null)
            .setCancelable(false)
            .create()
            .also { DialogStyleHelper.styleDialog(it); it.show() }
    }

    // 真正执行开启模拟（在省电提醒确认后调用）
    private fun beginSimulation(current: LocationStorage.SavedLocation) {
        isSimulating = true
        android.util.Log.i("GL", "startSimulation: lat=${current.latitude} lng=${current.longitude}")
        getSharedPreferences("location_config", Context.MODE_PRIVATE)
            .edit()
            .putBoolean("enabled", true)
            .putFloat("lat", current.latitude.toFloat())
            .putFloat("lng", current.longitude.toFloat())
            .apply()
        try {
            android.util.Log.i("GL", "startSimulation: calling startForegroundService")
            ContextCompat.startForegroundService(this, Intent(this, MockLocationService::class.java))
            android.util.Log.i("GL", "startSimulation: startService OK")
        } catch (e: Exception) {
            android.util.Log.e("GL", "startSimulation: startService EXCEPTION", e)
            e.printStackTrace()
        }
        startDeviationPoll()
        // 未开启「后台保活增强」时提示一次：不开的话长时间后台可能被系统冻结，定位会中断
        if (!MockAccessibilityService.isEnabledInSystem(this)) {
            Toast.makeText(
                this,
                "未开启「后台保活增强」，长时间后台可能被系统冻结导致定位中断，可在设置中开启",
                Toast.LENGTH_LONG
            ).show()
        }
        btnToggleSimulation.text = "停止模拟"
        syncSimulationUI(true)
        // 开模拟 → 热身 → 自动拉起目标应用（网格通等），免去手动来回切换
        scheduleAutoLaunchTarget()
    }

    /**
     * 自动拉起目标应用：开启模拟后热身 4 秒再打开网格通等目标 App。
     * 原理：Android 定位是"拉"模式，目标 App 只有进入/刷新时才会重新取位置；
     * 先让模拟位置以 20Hz 突发推送约 32 轮、成为 FLP 缓存中的最新位置，再拉起目标 App，
     * 其首次定位请求即直接命中模拟坐标——用户全程只点一次"开始模拟"。
     */
    private fun scheduleAutoLaunchTarget() {
        mainScope.launch {
            kotlinx.coroutines.delay(4000)
            if (!isSimulating) return@launch // 热身期间用户已停止模拟则不拉起
            launchFirstInstalledTarget()
        }
    }

    /**
     * 切换到指定历史位置（所有入口统一走这里，防回归铁律 1）。
     *
     * 正在模拟时：除更新 UI 外，必须把新坐标写入 location_config（服务每帧从这里读），
     * 并触发「重新注入」突发推送 + 自动拉起目标应用 —— 否则 UI 显示新目标、
     * 服务却还在推旧坐标，目标 App 会一直显示旧位置（2026-09-10 实测踩坑：
     * 用户切到「大屯路7号」但服务仍推「兴屯」坐标，网格通显示「超出范围」）。
     */
    private fun switchToLocation(loc: LocationStorage.SavedLocation) {
        LocationStorage.setCurrentLocation(this, loc.id)
        if (isSimulating) {
            getSharedPreferences("location_config", Context.MODE_PRIVATE)
                .edit()
                .putFloat("lat", loc.latitude.toFloat())
                .putFloat("lng", loc.longitude.toFloat())
                .apply()
            repinLocation() // 高频突发推送压过旧坐标 + 1.5s 后自动拉起目标应用
        }
        refreshAll()
    }

    /**
     * 重新注入定位：一键触发 MockLocationService 高频突发推送（10 秒），
     * 短暂延迟后重新拉起目标 App 重新取位置——把"在目标里反复刷新"收敛为"回这里点一下"。
     */
    private fun repinLocation() {
        if (!isSimulating) return
        try {
            sendBroadcast(Intent("com.ghostlocation.REPIN"))
        } catch (_: Exception) { }
        android.widget.Toast.makeText(this, "正在重新注入定位，稍后自动打开目标应用…", android.widget.Toast.LENGTH_SHORT).show()
        mainScope.launch {
            kotlinx.coroutines.delay(1500)
            if (!isSimulating) return@launch
            launchFirstInstalledTarget()
        }
    }

    /**
     * remember_last：若开启了「记忆上次位置」且上次退出时正在模拟、且存在当前激活位置，
     * 则在启动后自动恢复（重新开启模拟并拉起目标应用），实现"下次启动自动恢复"。
     * 自动恢复时仍经过封禁/会员/试用门禁（startSimulation 内部已处理）。
     * 受 didAutoRestore 一次性标志约束，避免 onResume 反复触发。
     */
    private fun maybeAutoRestoreLastLocation() {
        val remember = getSharedPreferences("ghost_settings", Context.MODE_PRIVATE)
            .getBoolean("remember_last", true)
        if (!remember) return
        val wasEnabled = getSharedPreferences("location_config", Context.MODE_PRIVATE)
            .getBoolean("enabled", false)
        if (!wasEnabled) return
        if (LocationStorage.getCurrentLocation(this) == null) return
        // 略延迟，等主界面与门禁检查就绪后再恢复，避免抢在封禁弹窗之前
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
            if (!isFinishing) startSimulation()
        }, 700)
    }

    /** 按优先级拉起第一个已安装的目标应用（网格通 > 钉钉 > 飞书）；微信不自动打开 */
    private fun launchFirstInstalledTarget() {
        val settings = getSharedPreferences("ghost_settings", Context.MODE_PRIVATE)
        val hideOnStart = settings.getBoolean("hide_on_start", false)
        val restartRoot = settings.getBoolean("restart_app_root", false)
        val rootFeature = settings.getBoolean("root_feature", false)
        val candidates = NativeInjector.TARGET_APPS.filter { it.packageName != "com.tencent.mm" }
        for (target in candidates) {
            try {
                val intent = packageManager.getLaunchIntentForPackage(target.packageName) ?: continue
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (restartRoot && rootFeature) {
                    // ROOT 重启目标应用：先 force-stop 清掉旧进程，再拉起使其重新读取模拟位置
                    mainScope.launch {
                        val code = RootCommand.restartApp(this@MainActivity, target.packageName)
                        if (code == 0) {
                            Toast.makeText(this@MainActivity, "已 ROOT 重启${target.displayName}", Toast.LENGTH_SHORT).show()
                        } else {
                            // 失败回退普通启动，避免无任何反应
                            try { startActivity(intent) } catch (_: Exception) {}
                            val msg = when (code) {
                                1 -> "未检测到 ROOT 权限，无法重启目标应用"
                                2 -> "ROOT 重启失败（force-stop 失败）"
                                else -> "ROOT 重启失败"
                            }
                            Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show()
                        }
                    }
                    // 无论重启是否成功，均把本应用退到后台（模拟APP启动后隐藏）
                    if (hideOnStart) moveTaskToBack(true)
                    return
                }
                // 普通启动
                startActivity(intent)
                Toast.makeText(this, "模拟已生效，正在打开${target.displayName}", Toast.LENGTH_SHORT).show()
                // 模拟APP启动后隐藏本应用
                if (hideOnStart) moveTaskToBack(true)
                return
            } catch (_: Exception) {
            }
        }
        // 未安装任何目标应用：静默跳过，不打扰用户
    }

    // 关闭「后台常驻保活」后，开模拟时自动提醒（一次性 / 可不再提示）
    private fun showPowerBehaviorTip(onProceed: () -> Unit) {
        val prefs = getSharedPreferences("ghost_settings", Context.MODE_PRIVATE)
        AlertDialog.Builder(this, R.style.Theme_GhostLocation_Dialog)
            .setTitle("后台省电模式已开启")
            .setMessage(
                "你已关闭「后台常驻保活」。在锁屏或后台运行时，系统可能休眠本应用，" +
                "导致虚拟定位偶发失效（需重新进入才恢复）。\n\n" +
                "建议保持「后台常驻保活」开启，以保证模拟在锁屏/后台也稳定生效。"
            )
            .setPositiveButton("开启保活（推荐）") { _, _ ->
                prefs.edit().putBoolean("power_behavior", true).apply()
                onProceed()
            }
            .setNeutralButton("不再提示") { _, _ ->
                prefs.edit().putBoolean("power_behavior_tip_dismissed", true).apply()
                onProceed()
            }
            .setNegativeButton("仍继续") { _, _ -> onProceed() }
            .setCancelable(false)
            .create()
            .also { DialogStyleHelper.styleDialog(it) }
            .show()
    }

    private fun stopSimulation() {
        isSimulating = false
        getSharedPreferences("location_config", Context.MODE_PRIVATE)
            .edit().putBoolean("enabled", false).apply()
        // 停止 MockLocationService
        try {
            stopService(Intent(this, MockLocationService::class.java))
        } catch (e: Exception) {
            e.printStackTrace()
        }
        stopDeviationPoll()
        btnToggleSimulation.text = "开启模拟"
        syncSimulationUI(false)
    }

    /** 同步模拟状态 UI：状态标签文字/样式、按钮文字/颜色、底部状态条 */
    private fun syncSimulationUI(running: Boolean) {
        val tvStatus = findViewById<TextView>(id.tv_simulation_status)
        val btnToggle = findViewById<Button>(id.btn_toggle_simulation)
        val tvSimDist = findViewById<TextView>(id.tv_sim_distance)

        if (running) {
            tvStatus?.text = "已成功模拟"
            tvStatus?.setBackgroundResource(R.drawable.border_status_green)
            tvStatus?.setTextColor(resources.getColor(R.color.teal_light, null))
            btnToggle?.text = "停止模拟"
            btnToggle?.setBackgroundTintList(android.content.res.ColorStateList.valueOf(
                resources.getColor(R.color.orange_primary, null)))
            // 目标位置地址行后显示距离（参考点：当前模拟位置）
            tvSimDist?.text = "· 距模拟位置 0m"
            tvSimDist?.visibility = View.VISIBLE
            btnRepin?.visibility = View.VISIBLE
        } else {
            tvStatus?.text = "未模拟"
            tvStatus?.setBackgroundResource(R.drawable.border_status_gray)
            tvStatus?.setTextColor(resources.getColor(R.color.text_secondary, null))
            btnToggle?.text = "启动模拟"
            btnToggle?.setBackgroundTintList(android.content.res.ColorStateList.valueOf(
                resources.getColor(R.color.teal_primary, null)))
            tvSimDist?.visibility = View.GONE
            btnRepin?.visibility = View.GONE
        }
        // 刷新历史列表距离（模拟态变化后距离会变）
        renderHistoryList()
    }

    /** 启动偏差轮询：每 1s 读 MockLocationService 自检写入的 mock_diag，实时显示偏差米数 */
    private fun startDeviationPoll() {
        stopDeviationPoll()
        deviationHandler = Handler(Looper.getMainLooper())
        deviationHandler?.post(deviationRunnable)
    }

    private fun stopDeviationPoll() {
        deviationHandler?.removeCallbacks(deviationRunnable)
        deviationHandler = null
        tvDeviation?.visibility = View.GONE
    }

    /** 把自检算出的偏差显示出来：偏差大 → 红字警告（多为真实 GPS 被 FUSED 融合），归零 → 绿字正常 */
    private fun updateDeviationUI() {
        val tv = tvDeviation ?: return
        if (!isSimulating) { tv.visibility = View.GONE; return }
        val prefs = getSharedPreferences("mock_diag", Context.MODE_PRIVATE)
        val dev = prefs.getFloat("deviation_meters", -1f)
        val leaking = prefs.getBoolean("leaking", false)
        if (dev < 0f) { tv.visibility = View.GONE; return }
        tv.visibility = View.VISIBLE
        val meters = dev.toInt()
        if (leaking) {
            tv.text = "⚠ 偏差约 ${meters}m：真实定位被融合，建议开飞行模式(保留GPS定位)"
            tv.setTextColor(0xFFE53935.toInt()) // 红
        } else {
            tv.text = "✓ 模拟生效，偏差约 ${meters}m"
            tv.setTextColor(0xFF4CAF50.toInt()) // 绿
        }
    }

    private fun refreshAll() {
        checkServiceStatus()
        syncModeUI()
        renderHistoryList()
        updateCurrentLocationCard()
        updateFeatureAccess()
        syncSimulationUI(isSimulating)
    }

    private fun updateCurrentLocationCard() {
        val cur = LocationStorage.getCurrentLocation(this)
        if (cur != null) {
            findViewById<TextView>(id.tv_current_name)?.text = cur.name
            findViewById<TextView>(id.tv_current_address)?.text = if (cur.address.isNotBlank()) cur.address else "已保存位置"
            findViewById<TextView>(id.tv_current_coords)?.text = String.format("经纬度: %.6f, %.6f", cur.latitude, cur.longitude)
        } else {
            findViewById<TextView>(id.tv_current_name)?.text = "未设置位置"
            findViewById<TextView>(id.tv_current_address)?.text = "点击右下角 + 添加位置"
            findViewById<TextView>(id.tv_current_coords)?.text = "经纬度: --"
        }
    }

    private fun applyTheme(theme: String) {
        getSharedPreferences("theme", Context.MODE_PRIVATE).edit().putString(PREF_THEME, theme).apply()
    }

    private fun updateFeatureAccess() {
        // View 分组三项对所有用户可见
    }

    /**
     * 功能门禁：付费用户直接执行；免费用户仅 [MembershipManager.Feature.MOCK_LOCATION] 可用，
     * 其余功能触发升级弹窗。
     */
    private fun requireFeature(feature: MembershipManager.Feature, action: () -> Unit) {
        if (MembershipManager.hasFeature(this, feature)) {
            action()
        } else {
            // 诊断信息：帮助定位为何付费后功能仍被拦截
            val info = UserManager.getUserInfo()
            val diag = "用户名=${info?.username} | 管理员=${MembershipManager.isAdmin(this)} | 付费=${PaymentManager.isPaidLocal(this)}"
            android.util.Log.d("GhostLocation", "requireFeature($feature) 被拦截: $diag")
            // 临时诊断 Toast（定位后删除）
            android.widget.Toast.makeText(this, diag, android.widget.Toast.LENGTH_LONG).show()
            // 正常引导
            android.widget.Toast.makeText(this, "该功能为会员专属，开通会员后使用", android.widget.Toast.LENGTH_SHORT).show()
            showVipCenterDialog()
        }
    }

    /**
     * 免费用户地址上限门禁：已达 [LocationStorage.FREE_LOCATION_LIMIT] 个地址时拦截并引导升级。
     * 返回 true 表示可继续添加。
     */
    private fun enforceFreeAddressLimit(): Boolean {
        if (MembershipManager.isPaid(this)) return true
        if (LocationStorage.getAllLocations(this).size >= LocationStorage.FREE_LOCATION_LIMIT) {
            android.widget.Toast.makeText(
                this,
                "免费版最多保存 ${LocationStorage.FREE_LOCATION_LIMIT} 个地址，开通会员解锁无限",
                android.widget.Toast.LENGTH_LONG
            ).show()
            showVipCenterDialog()
            return false
        }
        return true
    }

    private fun applyPaidTheme() {
        applyTheme(THEME_ORANGE)
    }

    private fun shareApp() {
        val refCode = UserManager.getUserInfo()?.userId?.toString() ?: "guest"
        val shareUrl = "https://agent.eake.cn/?ref=$refCode"
        val shareText = "推荐你使用 GhostLocation，位置模拟神器！$shareUrl"
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, shareText)
        }
        startActivity(Intent.createChooser(intent, "分享应用"))
    }

    private fun showAddLocationMenu() {
        val items = arrayOf("地图选点", "GPS坐标", "手动输入", "导入文件")
        val dialog = AlertDialog.Builder(this)
            .setTitle("添加位置")
            .setItems(items) { _, which ->
                when (which) {
                    0 -> openMapPicker()
                    1 -> showGpsLocationDialog()
                    2 -> showManualInputDialog()
                    3 -> showImportDialog()
                }
            }
            .create()
        DialogStyleHelper.styleDialog(dialog)
        dialog.show()
    }

    private fun openMapPicker() {
        val intent = Intent(this, MapPickerActivity::class.java)
        startActivityForResult(intent, REQUEST_MAP_PICKER)
    }

    private fun showModeSwitchDialog() {
        val dialog = AlertDialog.Builder(this)
            .setTitle("切换模式")
            .setPositiveButton("NoRoot模式") { _, _ -> currentMode = "noroot"; syncModeUI() }
            .setNegativeButton("Root模式") { _, _ ->
                requireFeature(MembershipManager.Feature.ROOT_MODE) {
                    currentMode = "root"; syncModeUI()
                }
            }
            .setNeutralButton("取消", null)
            .create()
        DialogStyleHelper.styleDialog(dialog)
        dialog.show()

    }

    private fun showReportDialog() {
        val view = layoutInflater.inflate(layout.dialog_report, null)
        val dialog = AlertDialog.Builder(this).setView(view).create()
        DialogStyleHelper.styleDialog(dialog)
        dialog.show()
        view.findViewById<View>(id.btn_report_cancel)?.setOnClickListener { dialog.dismiss() }
        view.findViewById<View>(id.btn_report_submit)?.setOnClickListener {

            dialog.dismiss()
        }
        DialogStyleHelper.styleDialog(dialog)
        dialog.show()

    }

    private fun showSecurityDialog() {
        val dialog = AlertDialog.Builder(this)
            .setTitle("安全提示")
            .setMessage("请勿用于非法用途，违规使用后果自负")
            .setPositiveButton("我知道了", null)
            .create()
        DialogStyleHelper.styleDialog(dialog)
        dialog.show()

    }

    /** 以原生 TextView 渲染条款 HTML（远程优先、本地兜底），彻底绕开 WebView 白板问题 */
    private fun showDocDialog(key: String, title: String) {
        val view = layoutInflater.inflate(layout.dialog_terms, null)
        val dialog = AlertDialog.Builder(this).setView(view).create()
        DialogStyleHelper.styleDialog(dialog)
        val tvTitle = view.findViewById<TextView>(id.tv_terms_title)
        val tvContent = view.findViewById<TextView>(id.tv_terms_content)
        tvTitle.text = title

        val flags = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.N)
            Html.FROM_HTML_MODE_COMPACT else 0

        // 同步先显示本地兜底，保证立刻有内容（不依赖网络、不依赖 WebView）
        val local = TermsManager.getLocalHtml(this, key)
        tvContent.text = if (!local.isNullOrBlank())
            Html.fromHtml(preprocessTerms(local), flags) else "内容加载中…"

        // 异步拉取远程最新内容，成功则刷新
        TermsManager.getDocHtml(this, key) { html ->
            runOnUiThread {
                if (!html.isNullOrBlank()) {
                    tvContent.text = Html.fromHtml(preprocessTerms(html), flags)
                }
            }
        }
        view.findViewById<View>(id.btn_terms_close).setOnClickListener { dialog.dismiss() }
        dialog.show()
        dialog.window?.setLayout(
            (resources.displayMetrics.widthPixels * 0.92).toInt(),
            (resources.displayMetrics.heightPixels * 0.85).toInt()
        )
    }

    /**
     * 「系统公告」菜单：优先走 WordPress 后台公告接口。
     * - 新插件 /announcements 直接返回含正文的数组；
     * - 旧插件 /announcements/history 仅返回标题等元信息（无 content），
     *   此时回退到 /announcements/current（含正文）渲染单条；
     * - 两者都不可用再回退静态条款页。
     */
    private fun showAnnouncementsPage() {
        val view = layoutInflater.inflate(layout.dialog_terms, null)
        val dialog = AlertDialog.Builder(this).setView(view).create()
        DialogStyleHelper.styleDialog(dialog)
        val tvTitle = view.findViewById<TextView>(id.tv_terms_title)
        val tvContent = view.findViewById<TextView>(id.tv_terms_content)
        tvTitle.text = "系统公告"
        tvContent.text = "加载中…"
        val flags = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.N)
            Html.FROM_HTML_MODE_COMPACT else 0

        // 立即弹出（先显示「加载中…」），避免等网络回来才 show 造成的 3 秒空白延迟
        view.findViewById<View>(id.btn_terms_close).setOnClickListener { dialog.dismiss() }
        dialog.show()
        dialog.window?.setLayout(
            (resources.displayMetrics.widthPixels * 0.92).toInt(),
            (resources.displayMetrics.heightPixels * 0.85).toInt()
        )

        AnnouncementManager.fetchAnnouncementList(this) { list ->
            val listHasContent = list != null && list.isNotEmpty() && list.any { it.content.isNotBlank() }
            if (listHasContent) {
                runOnUiThread { renderAnnouncements(tvContent, list!!, flags) }
            } else {
                // 列表无正文（旧插件）→ 拉取「当前公告」(含正文)
                AnnouncementManager.fetchCurrentAnnouncement(this) { cur ->
                    runOnUiThread {
                        if (cur != null) {
                            renderAnnouncements(tvContent, listOf(cur), flags)
                        } else {
                            // 后台无公告或接口不可用 → 回退旧链路
                            val local = TermsManager.getLocalHtml(this, "announcement")
                            tvContent.text = if (!local.isNullOrBlank())
                                fromHtmlSafe(preprocessTerms(local), flags) else fromHtmlSafe("暂无公告", flags)
                            TermsManager.getDocHtml(this, "announcement") { html ->
                                runOnUiThread {
                                    if (!html.isNullOrBlank()) tvContent.text = fromHtmlSafe(preprocessTerms(html), flags)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    /** 把公告列表渲染进 TextView（HTML 正文，不转义；图片以透明占位避免灰块） */
    private fun renderAnnouncements(
        tv: TextView,
        list: List<AnnouncementManager.Announcement>,
        flags: Int
    ) {
        val sb = StringBuilder()
        for (ann in list) {
            val levelTag = when (ann.level) {
                "warning" -> "【警告】"
                "error" -> "【重要】"
                "success" -> "【通知】"
                else -> ""
            }
            sb.append("<h2>").append(levelTag).append(ann.title).append("</h2>")
            // 保留后台 HTML；无标签时把换行转 <br>
            val body = if (ann.content.contains(Regex("(?i)<(p|br|div|b|strong|li|ul|ol|h[1-6])"))) {
                ann.content
            } else {
                ann.content.replace("\n", "<br>")
            }
            sb.append("<p>").append(body).append("</p>")
            val expire = ann.expireText()
            val dateLine = ann.updatedAt.take(10).let { if (it.isNotEmpty()) "发布于 $it" else "" }
            val meta = listOf(dateLine, if (expire == "永久有效") "" else expire)
                .filter { it.isNotEmpty() }.joinToString(" · ")
            if (meta.isNotEmpty()) sb.append("<p><small>").append(meta).append("</small></p>")
            sb.append("<br>")
        }
        tv.text = fromHtmlSafe(preprocessTerms(sb.toString()), flags)
    }

    /** 安全渲染公告 HTML：TextView 无法加载远程图片，传入 0 尺寸透明 drawable，避免出现灰色方块占位 */
    private fun fromHtmlSafe(html: String, flags: Int): Spanned {
        val empty = object : android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT) {
            override fun getIntrinsicWidth(): Int = 0
            override fun getIntrinsicHeight(): Int = 0
        }
        return Html.fromHtml(html, flags, Html.ImageGetter { _ -> empty }, null)
    }

    /** 把条款 HTML（含 inline style 的 div）转成 TextView 可良好渲染的语义标签 */
    private fun preprocessTerms(html: String): String {
        var s = html
        // 去除 DOCTYPE / head / style 噪声
        s = s.replace(Regex("(?is)<!(DOCTYPE|doctype)[^>]*>"), "")
        s = s.replace(Regex("(?is)<head>.*?</head>"), "")
        s = s.replace(Regex("(?is)<style>.*?</style>"), "")
        // 标题性 div（粗体或大字号）→ h2（整段匹配，保证开闭配对）
        s = s.replace(
            Regex("(?is)<div\\s+[^>]*?(?:font-weight:\\s*bold|font-size:\\s*(?:1[6-9]|[2-9]\\d)\\w*)[^>]*>(.*?)</div>"),
            "<h2>$1</h2>"
        )
        // 其余 div → p
        s = s.replace(Regex("(?is)<div\\s*[^>]*>(.*?)</div>"), "<p>$1</p>")
        // 清理空标签
        s = s.replace(Regex("(?is)<p>\\s*</p>"), "")
        return s
    }

    /** 首启强制同意：用户协议 + 隐私政策 均需勾选后方可继续 */
    private fun showTermsConsentDialog(onAgreed: () -> Unit) {
        val view = layoutInflater.inflate(layout.dialog_terms_consent, null)
        val dialog = AlertDialog.Builder(this).setView(view).create()
        dialog.setCancelable(false)
        dialog.setCanceledOnTouchOutside(false)
        DialogStyleHelper.styleDialog(dialog)

        val cbAgreement = view.findViewById<CheckBox>(id.cb_agreement)
        val cbPrivacy = view.findViewById<CheckBox>(id.cb_privacy)
        val btnAgree = view.findViewById<TextView>(id.btn_consent_agree)
        val btnExit = view.findViewById<TextView>(id.btn_consent_exit)

        fun updateAgreeState() {
            val ok = cbAgreement.isChecked && cbPrivacy.isChecked
            btnAgreementEnabled(btnAgree, ok)
        }
        updateAgreeState()
        cbAgreement.setOnCheckedChangeListener { _, _ -> updateAgreeState() }
        cbPrivacy.setOnCheckedChangeListener { _, _ -> updateAgreeState() }

        view.findViewById<View>(id.btn_view_agreement).setOnClickListener {
            showDocDialog("user_agreement", "用户协议")
        }
        view.findViewById<View>(id.btn_view_privacy).setOnClickListener {
            showDocDialog("privacy", "隐私政策")
        }
        btnExit.setOnClickListener { finish() }
        btnAgree.setOnClickListener {
            TermsManager.markAgreed(this)
            dialog.dismiss()
            onAgreed()
        }
        dialog.show()
        dialog.window?.setLayout(
            (resources.displayMetrics.widthPixels * 0.92).toInt(),
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
    }

    private fun btnAgreementEnabled(btn: TextView, enabled: Boolean) {
        btn.isEnabled = enabled
        btn.alpha = if (enabled) 1f else 0.4f
    }

    private fun showFaqDialog() {
        val faqs = arrayOf(
            "Q1: 如何开始模拟位置？",
            "Q2: 为什么模拟不生效？",
            "Q3: 如何购买付费会员？",
            "Q4: 支持哪些App？"
        )
        val dialog = AlertDialog.Builder(this)
            .setTitle("常见问题")
            .setItems(faqs, null)
            .setPositiveButton("确定", null)
            .create()
        DialogStyleHelper.styleDialog(dialog)
        dialog.show()

    }

    private fun showAboutDialog() {
        val dialog = AlertDialog.Builder(this)
            .setTitle("关于我们")
            .setMessage("GhostLocation v1.0.0\n\n感谢使用虚拟定位应用")
            .setPositiveButton("确定", null)
            .create()
        DialogStyleHelper.styleDialog(dialog)
        dialog.show()

    }

    private fun showCollectDialog() {
        val items = arrayOf("基站定位", "WiFi定位", "GPS定位")
        AlertDialog.Builder(this)
            .setTitle("采集位置")
            .setItems(items) { _, which ->
                when (which) {
                    0 -> requireFeature(MembershipManager.Feature.BASESTATION_MOCK) { showCellTowerDialog() }
                    1 -> requireFeature(MembershipManager.Feature.WIFI_MOCK) { showWifiScanDialog() }
                    2 -> showGpsLocationDialog()
                }
            }.let { val d = it.create(); DialogStyleHelper.styleDialog(d); d }.show()
    }

    private fun showAppMenu() {
        val items = arrayOf("使用手册", "常见问题", "隐私政策", "用户协议", "关于我们")
        AlertDialog.Builder(this)
            .setTitle("更多选项")
            .setItems(items) { _, which ->
                when (which) {
                    0 -> showManualInputDialog()
                    1 -> showFaqDialog()
                    2 -> showDocDialog("privacy", "隐私政策")
                    3 -> showDocDialog("user_agreement", "用户协议")
                    4 -> showAboutDialog()
                }
            }.let { val d = it.create(); DialogStyleHelper.styleDialog(d); d }.show()
    }

    private fun checkServiceStatus() {
        val lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val isEnabled = lm.isProviderEnabled(LocationManager.GPS_PROVIDER)
        if (!isEnabled) {
            val dialog = AlertDialog.Builder(this)
                .setTitle("提示")
                .setMessage("请开启位置服务以使用本应用")
                .setPositiveButton("去设置") { _, _ -> startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)) }
                .setNegativeButton("取消", null)
                .create()
            DialogStyleHelper.styleDialog(dialog)
            dialog.show()
        }
    }

    private fun checkAndRequestPermissions() {
        val perms = mutableListOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION
        )
        // Android 13+：通知权限是锁屏闹钟全屏提醒的兜底通道，越早拿到越好
        if (Build.VERSION.SDK_INT >= 33) {
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        val missing = perms.filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) {
            ActivityCompat.requestPermissions(this, missing.toTypedArray(), REQUEST_PERMISSIONS)
        }
    }

    private fun refreshStatus() {
        updateFeatureAccess()
    }

    private fun checkAnnouncements() {
        AnnouncementManager.checkAnnouncements(this, false) { ann ->
            if (ann != null) {
                showAnnouncementDialog(ann)
            }
        }
    }

    private fun checkPaidStatus() {
        mainScope.launch {
            try {
                val isPaid = PaymentManager.checkPaid(this@MainActivity)
                withContext(Dispatchers.Main) {
                    if (isPaid) applyPaidTheme()
                    updateFeatureAccess()
                    // 关键：服务端结果写回本地缓存后，必须重绘抽屉头部「付费/免费」文案，
                    // 否则 onResume 里同步调用的 updateNavHeader 读到的是旧值，登录后仍显示「免费用户」
                    updateNavHeader()
                }
            } catch (e: Exception) { e.printStackTrace() }
        }
    }

    private fun fetchGpsLocation(view: View, dialog: AlertDialog) {
        if (ActivityCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            checkAndRequestPermissions()
            return
        }
        val progress = dialog.findViewById<ProgressBar>(id.progress_gps)
        val tvStatus = dialog.findViewById<TextView>(id.tv_gps_status)
        val tvCoords = dialog.findViewById<TextView>(id.tv_gps_coords)
        progress?.visibility = View.VISIBLE
        tvStatus?.text = "定位中..."
        mainScope.launch {
            try {
                val lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
                val loc = withContext(Dispatchers.IO) {
                    lm.getLastKnownLocation(LocationManager.GPS_PROVIDER)
                        ?: lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)
                }
                withContext(Dispatchers.Main) {
                    progress?.visibility = View.GONE
                    if (loc != null) {
                        tvStatus?.text = "定位成功"
                        tvCoords?.text = String.format("%.6f, %.6f", loc.latitude, loc.longitude)
                        view.findViewById<View>(id.card_gps_info)?.visibility = View.VISIBLE
                        val acc = view.findViewById<TextView>(id.tv_gps_accuracy)
                        acc?.text = String.format("精度: %.0f m", loc.accuracy)
                        val time = view.findViewById<TextView>(id.tv_gps_time)
                        time?.text = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault()).format(java.util.Date(loc.time))
                    } else {
                        tvStatus?.text = "定位失败，请检查GPS"
                    }
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    progress?.visibility = View.GONE
                    tvStatus?.text = "定位异常"
                }
            }
        }
    }

    private fun submitReportToServer(type: String, content: String, contact: String) {
        mainScope.launch { try { } catch (e: Exception) { e.printStackTrace() } }
    }

    private fun recordShare(userId: String, shareUrl: String) {}

    private fun submitFeedbackToWordPress(category: String, content: String, contact: String) {
        mainScope.launch { try { } catch (e: Exception) { e.printStackTrace() } }
    }

    private fun updateNavHeader() {
        val header = navView.getHeaderView(0) ?: return
        // 点击 header：未登录直接弹登录框；已登录则打开会员中心（内含「退出登录 / 切换账号」入口）
        // 关键：header 根 FrameLayout 不是真正可点击目标，内部 nav_header_container（clickable=true）
        // 会吃掉点击事件，必须把监听挂到 nav_header_container 上，否则点击毫无反应。
        val onHeaderClick = View.OnClickListener {
            if (!UserManager.isLoggedIn()) {
                showLoginDialog(mustLogin = true) { afterAuth() }
            } else {
                showVipCenterDialog()
            }
        }
        header.setOnClickListener(onHeaderClick)
        header.findViewById<View>(id.nav_header_container)?.setOnClickListener(onHeaderClick)
        val tvUser = header.findViewById<TextView>(id.tv_username)
        val tvLevel = header.findViewById<TextView>(id.tv_member_level)
        val tvLogout = header.findViewById<TextView>(id.tv_logout)
        val btnRecharge = header.findViewById<TextView>(id.btn_recharge)
        if (UserManager.isLoggedIn()) {
            val info = UserManager.getUserInfo()
            val isVip = info?.isVip == true || MembershipManager.isAdmin(this) || PaymentManager.isPaidLocal(this)
            tvUser?.text = info?.username ?: "已登录"
            tvLevel?.visibility = View.VISIBLE
            tvLevel?.text = if (isVip) "付费用户" else "免费用户"
            tvLogout?.visibility = View.VISIBLE
            tvLogout?.setOnClickListener {
                UserManager.logout()
                PaymentManager.clearCache(this)
                updateFeatureAccess()
                updateNavHeader()
                showLoginDialog(mustLogin = true) { afterAuth() }
            }
            // 免费用户显示充值入口；付费用户隐藏（已开通无需充值）
            if (isVip) {
                btnRecharge?.visibility = View.GONE
            } else {
                btnRecharge?.visibility = View.VISIBLE
                btnRecharge?.setOnClickListener {
                    startActivity(Intent(this, PayActivity::class.java))
                }
            }
        } else {
            tvUser?.text = "登录，获取更多功能"
            tvLevel?.visibility = View.GONE
            tvLogout?.visibility = View.GONE
            btnRecharge?.visibility = View.GONE
        }
    }

    // ════ 登录注册 ════

    private fun showLoginDialog(mustLogin: Boolean = false, onSuccess: (() -> Unit)? = null) {
        val view = layoutInflater.inflate(layout.dialog_login, null)
        val dialog = AlertDialog.Builder(this).setView(view).create()
        DialogStyleHelper.styleDialog(dialog)
        dialog.show()
        // 登录/注册框始终可取消：点空白处、返回键、关闭按钮都能关闭，避免卡死无法退出
        dialog.setCancelable(true)
        dialog.setCanceledOnTouchOutside(true)
        view.findViewById<View>(id.btn_close)?.setOnClickListener {
            dialog.dismiss()
        }
        view.findViewById<View>(id.btn_login)?.setOnClickListener {
            val username = view.findViewById<EditText>(id.et_username)?.text?.toString()?.trim() ?: ""
            val password = view.findViewById<EditText>(id.et_password)?.text?.toString() ?: ""
            if (username.isEmpty() || password.isEmpty()) {
                android.widget.Toast.makeText(this@MainActivity, "请输入用户名和密码", android.widget.Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            mainScope.launch {
                val result = UserManager.login(this@MainActivity, username, password)
                withContext(Dispatchers.Main) {
                    result.onSuccess {
                        updateFeatureAccess()
                        updateNavHeader()
                        dialog.dismiss()
                        // 首次绑定账号（登录）一次性发放注册奖励
                        if (MembershipManager.grantRegisterBonus(this@MainActivity)) {
                            android.widget.Toast.makeText(this@MainActivity, "已为您赠送 5 次模拟额度", android.widget.Toast.LENGTH_LONG).show()
                        }
                        onSuccess?.invoke()
                        checkPaidStatus()
                    }.onFailure {
                        android.widget.Toast.makeText(this@MainActivity, "登录失败：${it.message}", android.widget.Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
        view.findViewById<View>(id.tv_register)?.setOnClickListener {
            dialog.dismiss()
            showRegisterDialog(mustLogin = mustLogin, onSuccess = onSuccess)
        }

    }

    private fun showRegisterDialog(mustLogin: Boolean = false, onSuccess: (() -> Unit)? = null) {
        val view = layoutInflater.inflate(layout.dialog_register, null)
        val dialog = AlertDialog.Builder(this).setView(view).create()
        DialogStyleHelper.styleDialog(dialog)
        dialog.show()
        // 登录/注册框始终可取消：点空白处、返回键、关闭按钮都能关闭，避免卡死无法退出
        dialog.setCancelable(true)
        dialog.setCanceledOnTouchOutside(true)
        view.findViewById<View>(id.btn_close)?.setOnClickListener {
            dialog.dismiss()
        }
        view.findViewById<View>(id.btn_register)?.setOnClickListener {
            val username = view.findViewById<EditText>(id.et_username)?.text?.toString()?.trim() ?: ""
            val password = view.findViewById<EditText>(id.et_password)?.text?.toString() ?: ""
            val password2 = view.findViewById<EditText>(id.et_password2)?.text?.toString() ?: ""
            if (username.isEmpty() || password.isEmpty()) {
                android.widget.Toast.makeText(this@MainActivity, "请输入用户名和密码", android.widget.Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            if (password != password2) {
                android.widget.Toast.makeText(this@MainActivity, "两次密码不一致", android.widget.Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            mainScope.launch {
                val result = UserManager.register(this@MainActivity, username, password)
                withContext(Dispatchers.Main) {
                    result.onSuccess {

                        dialog.dismiss()
                        // 首次绑定账号（注册）一次性发放注册奖励
                        if (MembershipManager.grantRegisterBonus(this@MainActivity)) {
                            android.widget.Toast.makeText(this@MainActivity, "已为您赠送 5 次模拟额度", android.widget.Toast.LENGTH_LONG).show()
                        }
                        updateFeatureAccess()
                        updateNavHeader()
                        onSuccess?.invoke()
                    }.onFailure {
                        android.widget.Toast.makeText(this@MainActivity, "注册失败：${it.message}", android.widget.Toast.LENGTH_LONG).show()
                    }
                }
            }
        }

    }

    // ════ VIP ════

    private fun showVipCenterDialog() {
        val view = layoutInflater.inflate(layout.dialog_vip_center, null)
        val dialog = AlertDialog.Builder(this).setView(view).create()
        DialogStyleHelper.styleDialog(dialog)
        // 约束弹窗尺寸：不铺满屏幕，居中显示
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dialog.setOnShowListener {
            val window = dialog.window ?: return@setOnShowListener
            val dm = resources.displayMetrics
            val maxWidth = (dm.widthPixels * 0.88f).toInt()
            val maxHeight = (dm.heightPixels * 0.80f).toInt()
            // 仅约束宽度与最大高度；弹窗内部内容高度由布局自身决定
            // （根布局 wrap_content + ScrollView 设了 maxHeight，故不会再塌成 0dp），
            // 这样会员中心全部内容（含未登录时的「登录/注册」按钮）都能正常显示与滚动。
            window.setLayout(maxWidth, maxHeight)
        }
        dialog.show()
        view.findViewById<View>(id.btn_close)?.setOnClickListener { dialog.dismiss() }
        val btnOpenMonthly = view.findViewById<View>(id.btn_open_monthly)
        val btnOpenAnnual = view.findViewById<View>(id.btn_open_annual)
        if (UserManager.isLoggedIn()) {
            view.findViewById<View>(id.card_user_info)?.visibility = View.VISIBLE
            view.findViewById<View>(id.tv_login_hint)?.visibility = View.GONE
            val info = UserManager.getUserInfo()
            view.findViewById<TextView>(id.tv_username)?.text = info?.username ?: ""
            val isVipCenter = info?.isVip == true || MembershipManager.isAdmin(this) || PaymentManager.isPaidLocal(this)
            view.findViewById<TextView>(id.tv_member_level)?.text = if (isVipCenter) "付费用户" else "免费用户"
            // 已登录：按钮作为「退出登录」入口，点击后退出并重新弹出登录框（便于切换账号/复测）
            val btnLogin = view.findViewById<Button>(id.btn_login)
            btnLogin?.visibility = View.VISIBLE
            btnLogin?.text = "退出登录"
            btnLogin?.setOnClickListener {
                UserManager.logout()
                PaymentManager.clearCache(this)
                updateFeatureAccess()
                updateNavHeader()
                dialog.dismiss()
                showLoginDialog(mustLogin = true) { afterAuth() }
            }
            // 已登录才显示充值入口
            btnOpenMonthly?.visibility = View.VISIBLE
            btnOpenAnnual?.visibility = View.VISIBLE
            btnOpenMonthly?.setOnClickListener { dialog.dismiss(); openPay("monthly") }
            btnOpenAnnual?.setOnClickListener { dialog.dismiss(); openPay("annual") }
        } else {
            view.findViewById<View>(id.tv_login_hint)?.visibility = View.VISIBLE
            view.findViewById<View>(id.btn_login)?.visibility = View.VISIBLE
            view.findViewById<View>(id.btn_login)?.setOnClickListener { dialog.dismiss(); showLoginDialog() }
            // 未登录隐藏充值入口，先引导登录
            btnOpenMonthly?.visibility = View.GONE
            btnOpenAnnual?.visibility = View.GONE
        }

    }

    /** 跳转支付页并预选档位 */
    private fun openPay(product: String) {
        val intent = Intent(this, PayActivity::class.java)
        intent.putExtra("product", product)
        startActivity(intent)
    }

    private fun showUserInfo() {
        val info = UserManager.getUserInfo()
        val msg = "用户名: ${info?.username ?: "未登录"}\n会员: ${if (info?.isVip == true || PaymentManager.isPaidLocal(this)) "付费用户" else "免费"}"
        AlertDialog.Builder(this)
            .setTitle("用户信息")
            .setMessage(msg)
            .setPositiveButton("确定", null)
            .setNeutralButton("注销") { _, _ ->
                UserManager.logout()
                PaymentManager.clearCache(this)
                updateFeatureAccess()
                // 注销后重新强制登录（免费用户也必须登录才能使用）
                showLoginDialog(mustLogin = true) { afterAuth() }
            }
            .create()
            .also { DialogStyleHelper.styleDialog(it) }
            .show()
    }

    // ════ 位置添加 ════

    private fun showGpsLocationDialog() {
        val view = layoutInflater.inflate(layout.dialog_gps_location, null)
        val dialog = AlertDialog.Builder(this).setView(view).create()
        DialogStyleHelper.styleDialog(dialog)
        dialog.show()
        view.findViewById<View>(id.btn_gps_close)?.setOnClickListener { dialog.dismiss() }
        view.findViewById<View>(id.btn_gps_refresh)?.setOnClickListener { fetchGpsLocation(view, dialog) }
        view.findViewById<View>(id.btn_copy_coords)?.setOnClickListener {
            val coords = view.findViewById<TextView>(id.tv_gps_coords)?.text?.toString()
            if (!coords.isNullOrEmpty()) {
                val clip = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clip.setPrimaryClip(ClipData.newPlainText("坐标", coords))

            }
        }
        view.findViewById<View>(id.btn_set_mock)?.setOnClickListener {
            val coords = view.findViewById<TextView>(id.tv_gps_coords)?.text?.toString()
            if (coords.isNullOrEmpty() || coords == "--") {

                return@setOnClickListener
            }
            val parts = coords.split(",")
            val lat = parts.getOrNull(0)?.trim()?.toDoubleOrNull()
            val lng = parts.getOrNull(1)?.trim()?.toDoubleOrNull()
            if (lat != null && lng != null) {
                if (!enforceFreeAddressLimit()) return@setOnClickListener
                val addr = view.findViewById<TextView>(id.tv_gps_address)?.text?.toString() ?: ""
                val result = LocationStorage.addLocation(this, "GPS位置", addr, lat, lng, isPaid = MembershipManager.isPaid(this))
                if (result != null) {
                    LocationStorage.setCurrentLocation(this, result.id)

                    dialog.dismiss()
                    renderHistoryList()
                    refreshAll()
                } else {
                }
            } else {
            }
        }
        DialogStyleHelper.styleDialog(dialog)
        dialog.show()

    }

    private fun showManualInputDialog() {
        val view = layoutInflater.inflate(layout.dialog_manual_input, null)
        val dialog = AlertDialog.Builder(this).setView(view).create()
        DialogStyleHelper.styleDialog(dialog)
        dialog.show()
        view.findViewById<View>(id.btn_manual_cancel)?.setOnClickListener { dialog.dismiss() }
        view.findViewById<View>(id.btn_manual_confirm)?.setOnClickListener {
            val name = view.findViewById<EditText>(id.et_name)?.text?.toString()?.trim() ?: ""
            val lat = view.findViewById<EditText>(id.et_lat)?.text?.toString()?.toDoubleOrNull()
            val lng = view.findViewById<EditText>(id.et_lng)?.text?.toString()?.toDoubleOrNull()
            if (name.isNotBlank() && lat != null && lng != null) {
                if (!enforceFreeAddressLimit()) return@setOnClickListener
                val result = LocationStorage.addLocation(this, name, "", lat, lng, isPaid = MembershipManager.isPaid(this))
                if (result != null) {
                    LocationStorage.setCurrentLocation(this, result.id)

                    dialog.dismiss()
                    renderHistoryList()
                    refreshAll()
                } else {
                }
            } else {
            }
        }
        DialogStyleHelper.styleDialog(dialog)
        dialog.show()

    }

    private fun showHistoryLocationsDialog() {
        val view = layoutInflater.inflate(layout.dialog_history_locations, null)
        val dialog = AlertDialog.Builder(this).setView(view).create()
        DialogStyleHelper.styleDialog(dialog)
        dialog.show()
        val container = view.findViewById<LinearLayout>(id.list_locations)
        view.findViewById<View>(id.btn_close)?.setOnClickListener { dialog.dismiss() }
        val locations = LocationStorage.getAllLocations(this)
        locations.forEach { loc ->
            val itemView = layoutInflater.inflate(layout.item_history_location, container, false)
            itemView.findViewById<TextView>(id.tv_name)?.text = loc.name
            itemView.findViewById<TextView>(id.tv_address)?.text = loc.address
            itemView.findViewById<TextView>(id.tv_coords)?.text = String.format("%.6f, %.6f", loc.latitude, loc.longitude)
            itemView.setOnClickListener {
                dialog.dismiss()
                switchToLocation(loc) // 修复：此前只 dismiss 不切换，点条目等于没点（防回归铁律 1）
            }
            itemView.findViewById<View>(id.btn_delete)?.setOnClickListener {
                LocationStorage.removeLocation(this, loc.id)
                container.removeView(itemView)
            }
            container.addView(itemView)
        }
        if (locations.isEmpty()) {
            view.findViewById<View>(id.layout_empty)?.visibility = View.VISIBLE
        }
        // 注意：dialog.show() 只能在开头调用一次，重复 show 会抛「Dialog already showing」
    }

    private fun showEditLocationDialog(loc: LocationStorage.SavedLocation) {
        val view = layoutInflater.inflate(layout.dialog_manual_input, null)
        val dialog = AlertDialog.Builder(this).setView(view).create()
        DialogStyleHelper.styleDialog(dialog)
        dialog.show()
        view.findViewById<EditText>(id.et_name)?.setText(loc.name)
        view.findViewById<EditText>(id.et_lat)?.setText(loc.latitude.toString())
        view.findViewById<EditText>(id.et_lng)?.setText(loc.longitude.toString())
        view.findViewById<View>(id.btn_manual_cancel)?.setOnClickListener { dialog.dismiss() }
        view.findViewById<View>(id.btn_manual_confirm)?.setOnClickListener {
            // 将其设为当前模拟目标
            LocationStorage.setCurrentLocation(this, loc.id)

            dialog.dismiss()
            refreshAll()
        }
        DialogStyleHelper.styleDialog(dialog)
        dialog.show()

    }

    // ════ 基站/WiFi ════

    private data class SelectableCell(val info: CellTowerInfo, var selected: Boolean = true)
    private data class SelectableWifi(val info: WifiInfo, var selected: Boolean = true)

    private fun showCellTowerDialog() {
        val view = layoutInflater.inflate(layout.dialog_cell_tower, null)
        val dialog = AlertDialog.Builder(this).setView(view).create()
        DialogStyleHelper.styleDialog(dialog)
        dialog.show()
        val tvStatus = view.findViewById<TextView>(id.tv_cell_status)
        val tvCount = view.findViewById<TextView>(id.tv_cell_count)
        val progress = view.findViewById<ProgressBar>(id.progress_scan)
        val cellList = view.findViewById<LinearLayout>(id.cell_list)
        val towers = mutableListOf<SelectableCell>()

        fun refreshCount() {
            tvCount?.text = "已选 ${towers.count { it.selected }} / 共 ${towers.size} 项"
        }
        fun render() {
            cellList.removeAllViews()
            if (towers.isEmpty()) {
                val empty = TextView(this@MainActivity).apply {
                    text = "暂无基站，点「扫描」或「手动添加」"
                    setPadding(16, 16, 16, 16)
                    setTextColor(resources.getColor(color.text_secondary, null))
                }
                cellList.addView(empty)
            }
            towers.forEach { sel ->
                val item = layoutInflater.inflate(layout.item_cell, cellList, false)
                item.findViewById<TextView>(id.tv_cell_title).text = sel.info.displayName()
                item.findViewById<TextView>(id.tv_cell_sub).text =
                    "MCC ${sel.info.mcc} · MNC ${sel.info.mnc}" +
                            (sel.info.dbm?.let { " · $it dBm" } ?: "")
                val cb = item.findViewById<CheckBox>(id.cb_cell)
                cb.isChecked = sel.selected
                cb.setOnCheckedChangeListener { _, c -> sel.selected = c; refreshCount() }
                item.findViewById<View>(id.tv_cell_delete).setOnClickListener {
                    towers.remove(sel); render()
                }
                cellList.addView(item)
            }
            refreshCount()
        }

        view.findViewById<View>(id.btn_cell_close)?.setOnClickListener { dialog.dismiss() }
        view.findViewById<View>(id.btn_cell_refresh)?.setOnClickListener {
            scanAndShowTowers(towers, tvStatus, progress, ::render)
        }
        view.findViewById<View>(id.btn_cell_add)?.setOnClickListener {
            showEditCellDialog(null) { info -> towers.add(SelectableCell(info)); render() }
        }
        view.findViewById<View>(id.btn_cell_clear)?.setOnClickListener {
            towers.clear(); render()
        }
        view.findViewById<View>(id.btn_cell_apply)?.setOnClickListener {
            val chosen = towers.filter { it.selected }.map { it.info }
            applyCellTowerMock(chosen)
            dialog.dismiss()
        }
        // 打开即自动扫描一次
        scanAndShowTowers(towers, tvStatus, progress, ::render)
    }

    private fun showWifiScanDialog() {
        val view = layoutInflater.inflate(layout.dialog_wifi_scan, null)
        val dialog = AlertDialog.Builder(this).setView(view).create()
        DialogStyleHelper.styleDialog(dialog)
        val tvStatus = view.findViewById<TextView>(id.tv_wifi_status)
        val tvCount = view.findViewById<TextView>(id.tv_wifi_count)
        val progress = view.findViewById<ProgressBar>(id.progress_wifi)
        val wifiList = view.findViewById<LinearLayout>(id.wifi_list)
        val wifis = mutableListOf<SelectableWifi>()

        fun refreshCount() {
            tvCount?.text = "已选 ${wifis.count { it.selected }} / 共 ${wifis.size} 项"
        }
        fun render() {
            wifiList.removeAllViews()
            if (wifis.isEmpty()) {
                val empty = TextView(this@MainActivity).apply {
                    text = "暂无 WiFi，点「扫描」或「手动添加」"
                    setPadding(16, 16, 16, 16)
                    setTextColor(resources.getColor(color.text_secondary, null))
                }
                wifiList.addView(empty)
            }
            wifis.forEach { sel ->
                val item = layoutInflater.inflate(layout.item_wifi, wifiList, false)
                item.findViewById<TextView>(id.tv_wifi_ssid).text = sel.info.displayName()
                item.findViewById<TextView>(id.tv_wifi_bssid).text = sel.info.bssid
                item.findViewById<TextView>(id.tv_wifi_meta).text = "${sel.info.frequency} MHz"
                item.findViewById<TextView>(id.tv_wifi_level).text = "${sel.info.level} dBm"
                item.findViewById<TextView>(id.tv_wifi_band).text =
                    if (sel.info.frequency in 4900..5900) "5G" else "2.4G"
                val cb = item.findViewById<CheckBox>(id.cb_wifi)
                cb.isChecked = sel.selected
                cb.setOnCheckedChangeListener { _, c -> sel.selected = c; refreshCount() }
                item.findViewById<View>(id.tv_wifi_delete).setOnClickListener {
                    wifis.remove(sel); render()
                }
                wifiList.addView(item)
            }
            refreshCount()
        }

        view.findViewById<View>(id.btn_wifi_close)?.setOnClickListener { dialog.dismiss() }
        view.findViewById<View>(id.btn_wifi_refresh)?.setOnClickListener {
            scanAndShowWifis(wifis, tvStatus, progress, ::render)
        }
        view.findViewById<View>(id.btn_wifi_add)?.setOnClickListener {
            showEditWifiDialog(null) { info -> wifis.add(SelectableWifi(info)); render() }
        }
        view.findViewById<View>(id.btn_wifi_clear)?.setOnClickListener {
            wifis.clear(); render()
        }
        view.findViewById<View>(id.btn_wifi_save)?.setOnClickListener {
            val chosen = wifis.filter { it.selected }.map { it.info }
            applyWifiMock(chosen)
            dialog.dismiss()
        }
        dialog.show()
        // 打开即自动扫描一次
        scanAndShowWifis(wifis, tvStatus, progress, ::render)
    }

    /**
     * 扫描真实附近基站（N 个），展示并暂存到 out 列表。
     * 采用 CellTowerHelper.scanAsync：读到的 N 个真实塔会同时写入本地缓存，
     * 供「应用为模拟基站」与 MockLocationService 注入使用。
     */
    private fun scanAndShowTowers(
        towers: MutableList<SelectableCell>,
        tvStatus: TextView?,
        progress: ProgressBar?,
        render: () -> Unit
    ) {
        val missing = mutableListOf<String>()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_PHONE_STATE)
            != PackageManager.PERMISSION_GRANTED
        ) {
            missing.add(Manifest.permission.READ_PHONE_STATE)
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
            != PackageManager.PERMISSION_GRANTED
        ) {
            missing.add(Manifest.permission.ACCESS_FINE_LOCATION)
        }
        if (missing.isNotEmpty()) {
            pendingCellScan = {
                if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED
                    && ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
                ) {
                    scanAndShowTowers(towers, tvStatus, progress, render)
                } else {
                    tvStatus?.text = "缺少必要权限，无法扫描基站"
                    Toast.makeText(this, "需要电话状态和定位权限才能扫描基站", Toast.LENGTH_LONG).show()
                }
            }
            ActivityCompat.requestPermissions(this, missing.toTypedArray(), REQUEST_CELL)
            return
        }
        pendingCellScan = null
        progress?.visibility = View.VISIBLE
        tvStatus?.text = "正在扫描真实基站..."
        CellTowerHelper.scanAsync(this) { scanned, err ->
            progress?.visibility = View.GONE
            if (scanned.isEmpty()) {
                tvStatus?.text = err ?: "未读到基站（请插入 SIM 卡并开启数据连接）"
                return@scanAsync
            }
            tvStatus?.text = "扫描到 ${scanned.size} 个真实基站（均为附近真实信号）"
            towers.clear()
            towers.addAll(scanned.map { SelectableCell(it) })
            render()
        }
    }

    /**
     * 把扫描到的 N 个真实基站应用为模拟基站集：
     * 1) 写入模拟 Provider（让 NoRoot 模式对外暴露）
     * 2) 扫描时已写入本地缓存（MockLocationService 启动时会注入）
     * 3) 持久化开关与数量，设置页同步显示
     */
    private fun applyCellTowerMock(towers: List<CellTowerInfo>) {
        if (towers.isEmpty()) {
            Toast.makeText(this, "请至少勾选一个基站", Toast.LENGTH_SHORT).show()
            return
        }
        CellTowerMockProvider.MockManager.enableMock(this, towers)
        getSharedPreferences("ghost_settings", Context.MODE_PRIVATE).edit()
            .putBoolean("basestation_switch", true)
            .putInt("cell_mock_count", towers.size)
            .apply()
        Toast.makeText(
            this,
            "已应用 ${towers.size} 个基站为模拟数据（开启基站模拟后生效）",
            Toast.LENGTH_LONG
        ).show()
    }

    /**
     * 手动添加 / 编辑一条基站，existing 为空表示新增。
     */
    private fun showEditCellDialog(existing: CellTowerInfo?, onDone: (CellTowerInfo) -> Unit) {
        val view = layoutInflater.inflate(layout.dialog_edit_cell, null)
        val spinType = view.findViewById<Spinner>(id.spin_cell_type)
        val etMcc = view.findViewById<EditText>(id.et_cell_mcc)
        val etMnc = view.findViewById<EditText>(id.et_cell_mnc)
        val etLac = view.findViewById<EditText>(id.et_cell_lac)
        val etCid = view.findViewById<EditText>(id.et_cell_cid)
        val etDbm = view.findViewById<EditText>(id.et_cell_dbm)
            spinType.adapter = ArrayAdapter(
                this, android.R.layout.simple_spinner_item, arrayOf("GSM", "LTE", "WCDMA", "NR")
            ).apply { setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
        existing?.let {
            spinType.setSelection(arrayOf("GSM", "LTE", "WCDMA").indexOf(it.type).coerceAtLeast(0))
            etMcc.setText(it.mcc.toString())
            etMnc.setText(it.mnc.toString())
            etLac.setText(it.lac.toString())
            etCid.setText(it.cid.toString())
            etDbm.setText((it.dbm ?: -85).toString())
        }
        val dialog = AlertDialog.Builder(this)
            .setView(view)
            .setPositiveButton("确定") { _, _ ->
                val type = spinType.selectedItem?.toString() ?: "LTE"
                val mcc = etMcc.text.toString().toIntOrNull() ?: 460
                val mnc = etMnc.text.toString().toIntOrNull() ?: 0
                val lac = etLac.text.toString().toIntOrNull() ?: 0
                val cid = etCid.text.toString().toLongOrNull() ?: 0L
                val dbm = etDbm.text.toString().toIntOrNull() ?: -85
                onDone(CellTowerInfo(type, mcc, mnc, lac, cid, dbm))
            }
            .setNegativeButton("取消", null)
            .create()
        DialogStyleHelper.styleDialog(dialog)
        dialog.show()
    }

    /**
     * 扫描真实附近 WiFi（N 个），用 item_wifi 行展示，并暂存到 out 列表。
     * 同时把扫描结果写入本地缓存（ghost_wifi_mock），供「保存为指纹」与
     * MockLocationService 注入使用。
     */
    private fun scanAndShowWifis(
        wifis: MutableList<SelectableWifi>,
        tvStatus: TextView?,
        progress: ProgressBar?,
        render: () -> Unit
    ) {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
            != PackageManager.PERMISSION_GRANTED
        ) {
            pendingWifiScan = {
                if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
                    scanAndShowWifis(wifis, tvStatus, progress, render)
                } else {
                    tvStatus?.text = "缺少定位权限，无法扫描 WiFi"
                    Toast.makeText(this, "需要定位权限才能扫描 WiFi", Toast.LENGTH_LONG).show()
                }
            }
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.ACCESS_FINE_LOCATION), REQUEST_WIFI)
            return
        }
        pendingWifiScan = null
        progress?.visibility = View.VISIBLE
        tvStatus?.text = "正在扫描附近 WiFi..."
        mainScope.launch {
            try {
                val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
                wm.startScan()
                delay(2500)
                val results = wm.scanResults ?: emptyList()
                withContext(Dispatchers.Main) {
                    progress?.visibility = View.GONE
                    if (results.isEmpty()) {
                        tvStatus?.text = "未扫描到 WiFi（请确认已开启 WiFi 并保持定位权限）"
                        return@withContext
                    }
                    tvStatus?.text = "扫描到 ${results.size} 个真实 WiFi（均为附近真实热点）"
                    wifis.clear()
                    wifis.addAll(results.map { r ->
                        SelectableWifi(
                            WifiInfo(
                                ssid = r.SSID ?: "",
                                bssid = r.BSSID ?: "",
                                level = r.level,
                                frequency = r.frequency,
                                capabilities = r.capabilities ?: ""
                            )
                        )
                    })
                    render()
                }
            } catch (e: Exception) {
                e.printStackTrace()
                withContext(Dispatchers.Main) {
                    progress?.visibility = View.GONE
                    tvStatus?.text = "扫描失败：${e.message}"
                }
            }
        }
    }

    /**
     * 把扫描到的 N 个真实 WiFi 应用为模拟 WiFi 集：
     * 1) 写入模拟 Provider（让 NoRoot 模式对外暴露）
     * 2) 扫描时已写入本地缓存（MockLocationService 启动时会注入）
     * 3) 持久化开关与数量，设置页同步显示
     */
    private fun applyWifiMock(wifis: List<WifiInfo>) {
        if (wifis.isEmpty()) {
            Toast.makeText(this, "请至少勾选一个 WiFi", Toast.LENGTH_SHORT).show()
            return
        }
        WifiMockProvider.MockManager.enableMock(this, wifis)
        getSharedPreferences("ghost_settings", Context.MODE_PRIVATE).edit()
            .putBoolean("wifi_switch", true)
            .putInt("wifi_mock_count", wifis.size)
            .apply()
        Toast.makeText(
            this,
            "已应用 ${wifis.size} 个 WiFi 为模拟数据（开启 WiFi 模拟后生效）",
            Toast.LENGTH_LONG
        ).show()
    }

    /**
     * 手动添加 / 编辑一条 WiFi，existing 为空表示新增。
     */
    private fun showEditWifiDialog(existing: WifiInfo?, onDone: (WifiInfo) -> Unit) {
        val view = layoutInflater.inflate(layout.dialog_edit_wifi, null)
        val etSsid = view.findViewById<EditText>(id.et_wifi_ssid)
        val etBssid = view.findViewById<EditText>(id.et_wifi_bssid)
        val etLevel = view.findViewById<EditText>(id.et_wifi_level)
        val etFreq = view.findViewById<EditText>(id.et_wifi_freq)
        val etCap = view.findViewById<EditText>(id.et_wifi_cap)
        val dialog = AlertDialog.Builder(this)
            .setView(view)
            .setPositiveButton("确定") { _, _ ->
                val ssid = etSsid.text.toString().trim()
                val bssid = etBssid.text.toString().trim()
                val level = etLevel.text.toString().toIntOrNull() ?: -50
                val freq = etFreq.text.toString().toIntOrNull() ?: 2400
                val cap = etCap.text.toString().trim()
                onDone(WifiInfo(ssid, bssid, level, freq, cap))
            }
            .setNegativeButton("取消", null)
            .create()
        DialogStyleHelper.styleDialog(dialog)
        existing?.let {
            etSsid.setText(it.ssid)
            etBssid.setText(it.bssid)
            etLevel.setText(it.level.toString())
            etFreq.setText(it.frequency.toString())
            etCap.setText(it.capabilities)
        }
        dialog.show()
    }

    // ════ 主题 ════

    private fun showThemeDialog() {
        val view = layoutInflater.inflate(layout.dialog_theme, null)
        val dialog = AlertDialog.Builder(this).setView(view).create()
        DialogStyleHelper.styleDialog(dialog)
        dialog.show()
        view.findViewById<View>(id.theme_cyan)?.setOnClickListener { applyTheme(THEME_CYAN); dialog.dismiss() }
        view.findViewById<View>(id.theme_orange)?.setOnClickListener {
            if (PaymentManager.isPaidLocal(this)) {
                applyTheme(THEME_ORANGE); dialog.dismiss()
            } else {
                showVipCenterDialog()
            }
        }
        view.findViewById<View>(id.theme_purple)?.setOnClickListener { applyTheme(THEME_PURPLE); dialog.dismiss() }
        view.findViewById<View>(id.theme_pink)?.setOnClickListener {

        }
        DialogStyleHelper.styleDialog(dialog)
        dialog.show()

    }

    // ════ 外观设置（深色 / 浅色 / 跟随系统） ════

    private fun showAppearanceDialog() {
        val options = arrayOf("深色", "浅色", "跟随系统")
        val current = getAppearanceMode()
        val dialog = AlertDialog.Builder(this, Theme_GhostLocation_Dialog)
            .setTitle("外观设置")
            .setSingleChoiceItems(options, current) { dialog, which ->
                applyAppearance(which)
                dialog.dismiss()
            }
            .setNegativeButton("取消", null)
            .create()
        DialogStyleHelper.styleDialog(dialog)
        dialog.show()
    }

    private fun getAppearanceMode(): Int {
        return when (getSharedPreferences(PREF_APPEARANCE, Context.MODE_PRIVATE).getString(PREF_APPEARANCE, "system")) {
            "light" -> 1
            "system" -> 2
            else -> 0
        }
    }

    private fun applyAppearance(which: Int) {
        val (mode, key) = when (which) {
            1 -> AppCompatDelegate.MODE_NIGHT_NO to "light"
            2 -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM to "system"
            else -> AppCompatDelegate.MODE_NIGHT_YES to "dark"
        }
        getSharedPreferences(PREF_APPEARANCE, Context.MODE_PRIVATE).edit().putString(PREF_APPEARANCE, key).apply()
        AppCompatDelegate.setDefaultNightMode(mode)
    }

    // ════ 公告/反馈 ════

    private fun showAnnouncementDialog(ann: AnnouncementManager.Announcement) {
        val view = layoutInflater.inflate(layout.dialog_announcement, null)
        val dialog = AlertDialog.Builder(this).setView(view).create()

        // 标题
        view.findViewById<TextView>(id.tv_announcement_title)?.text = ann.title

        // 日期（之前漏设，导致日期区空白）
        val dateText = if (ann.updatedAt.isNotEmpty()) "发布于 ${ann.updatedAt}" else ""
        view.findViewById<TextView>(id.tv_announcement_date)?.text = dateText

        // 正文：服务器返回的是 HTML，用 fromHtmlSafe 渲染（图片以透明占位，避免灰色方块）
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) Html.FROM_HTML_MODE_COMPACT else 0
        view.findViewById<TextView>(id.tv_announcement_content)?.text = fromHtmlSafe(ann.content, flags)

        view.findViewById<View>(id.btn_announcement_ok)?.setOnClickListener { dialog.dismiss() }
        DialogStyleHelper.styleDialog(dialog)
        dialog.show()

    }

    private fun sendFeedback() {
        val view = layoutInflater.inflate(layout.dialog_feedback, null)
        val dialog = AlertDialog.Builder(this).setView(view).create()
        view.findViewById<View>(id.btn_feedback_cancel)?.setOnClickListener { dialog.dismiss() }
        view.findViewById<View>(id.btn_feedback_submit)?.setOnClickListener {
            val content = view.findViewById<EditText>(id.et_feedback_content)?.text?.toString() ?: ""
            if (content.isNotBlank()) {

                dialog.dismiss()
            }
        }
        DialogStyleHelper.styleDialog(dialog)
        dialog.show()

    }

    // ════ 导入 ════

    private fun showImportDialog() {
        val view = layoutInflater.inflate(layout.dialog_import_location, null)
        val dialog = AlertDialog.Builder(this).setView(view).create()
        view.findViewById<View>(id.btn_import_cancel)?.setOnClickListener { dialog.dismiss() }
        view.findViewById<View>(id.btn_import_confirm)?.setOnClickListener {
            val code = view.findViewById<EditText>(id.et_import_code)?.text?.toString() ?: ""
            if (code.isNotBlank()) {

                dialog.dismiss()
            }
        }
        DialogStyleHelper.styleDialog(dialog)
        dialog.show()

    }

    private fun handleSelectedImportFile(uri: Uri) {
        pendingImportFilePath = uri.toString()

    }

    private fun captureCurrentLocation() {
        if (ActivityCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            checkAndRequestPermissions()
            return
        }
        val lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        try {
            val loc = lm.getLastKnownLocation(LocationManager.GPS_PROVIDER)
                ?: lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)
            if (loc != null) {
            }
        } catch (e: Exception) { e.printStackTrace() }
    }

    // ════ 兼容方法 ════

    /** 检测设备是否已获取 Root 权限 */
    private fun isDeviceRooted(): Boolean {
        val paths = arrayOf("/system/app/Superuser.apk", "/sbin/su", "/system/bin/su", "/system/xbin/su")
        for (p in paths) { if (java.io.File(p).exists()) return true }
        try {
            val process = Runtime.getRuntime().exec(arrayOf("/system/xbin/which", "su"))
            process.inputStream.readBytes()
            if (process.waitFor() == 0) return true
        } catch (_: Exception) {}
        try {
            val process = Runtime.getRuntime().exec("su")
            process.outputStream.write("exit\n".toByteArray())
            process.outputStream.flush()
            if (process.waitFor() == 0) return true
        } catch (_: Exception) {}
        return false
    }

    public fun onModeSelected(view: View) {
        val newMode = if (view.id == id.btn_mode_root) "root" else "noroot"
        if (newMode == currentMode) return
        // 会员门禁：Root 模式需付费
        if (newMode == "root" && !MembershipManager.hasFeature(this, MembershipManager.Feature.ROOT_MODE)) {
            android.widget.Toast.makeText(this, "Root 模式为付费用户专属功能", android.widget.Toast.LENGTH_SHORT).show()
            showVipCenterDialog()
            return
        }
        // Root 权限检测：设备未 root 时阻止切换，提示用 NoRoot
        if (newMode == "root" && !isDeviceRooted()) {
            AlertDialog.Builder(this)
                .setTitle("未检测到 Root 权限")
                .setMessage("您的设备尚未获取 Root 权限，Root 模式无法使用。\n\n建议使用 NoRoot 模式（开发者选项→模拟位置应用）。")
                .setPositiveButton("切换到 NoRoot") { _, _ ->
                    onModeSelected(btnModeNoRoot)
                }
                .setNegativeButton("去开通会员") { _, _ ->
                    showVipCenterDialog()
                }
                .setNeutralButton("取消", null)
                .let { val d = it.create(); DialogStyleHelper.styleDialog(d); d }.show()
            return
        }
        if (isSimulating) stopSimulation()
        currentMode = newMode
        getSharedPreferences("location_config", Context.MODE_PRIVATE)
            .edit().putString("sim_mode", newMode).apply()
        syncModeUI()
        if (currentMode == "root") showRootModeHintDialog()
        else if (!isMockLocationApp()) showNoRootModeHintDialog()
    }

    private fun showRootModeHintDialog() {
        AlertDialog.Builder(this)
            .setTitle("Root 模式提示")
            .setMessage("Root 模式需要设备已获取 Root 权限方可使用")
            .setPositiveButton("确定", null)
            .let { val d = it.create(); DialogStyleHelper.styleDialog(d); d }.show()

    }

    private fun showNoRootModeHintDialog() {
        AlertDialog.Builder(this)
            .setTitle("NoRoot 模式提示")
            .setMessage("NoRoot 模式无需 Root 权限，请确保在开发者选项中开启了「允许模拟位置」")
            .setPositiveButton("去设置") { _, _ ->
                startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS))
            }
            .setNegativeButton("取消", null)
            .let { val d = it.create(); DialogStyleHelper.styleDialog(d); d }.show()

    }

    private fun isMockLocationApp(): Boolean = false

    private fun handleProductClick(productId: String) {
        when (productId) {
            "vip" -> showVipCenterDialog()
            "share" -> shareApp()
        }
    }
}
