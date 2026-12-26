package com.ghostlocation

import android.app.*
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.location.Criteria
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import java.io.File

/**
 * 模拟定位服务（纯公开 API 实现策略，匹配 Fake Location noroot 模式）。
 *
 * 核心策略（参考成熟无 root 方案 + Fake Location 实测行为）：
 * 1. 只 mock GPS + Network + Fused 三个 provider（passive 是被动接收器，mock 无意义）；
 * 2. Fused 用公开 API addTestProvider("fused") 直接注册，把假坐标注入融合定位管线；
 * 3. 200ms（5Hz）高频推送，淹没真实硬件更新（真实 GPS 芯片 1Hz）；
 * 4. accuracy 硬编码 1.0m——FLP 信任误差最小的信号源；
 * 5. 注册 test provider 时【克隆真实 provider 的属性】（requiresNetwork/supportsAltitude 等），
 *    并调用 setTestProviderStatus(AVAILABLE)——对齐成熟开源 MockLocation 项目做法，
 *    避免我们自造的 Criteria 与系统/FLP 的预期不符；
 * 6. 【注入自检】：自己注册 LocationListener 监听 gps/network/fused 实际分发的位置，
 *    验证系统吐出来的确实是模拟坐标（而非真实位置漏入/无数据），结果实时显示在
 *    前台服务通知栏（如 "GPS✓ 网络✓ Fused✗"），并写入诊断日志文件。
 *    —— 不再盲猜"是否生效"，一眼可见。
 */
class MockLocationService : Service() {

    @Volatile // 主线程写 / MockLocWorker 线程读：缺此注解会读到陈旧值，导致循环静默退出（僵尸态）
    private var isRunning = false
    @Volatile private var lastHealAtMs = 0L // 自愈节流时间戳，避免异常情况下高频重启（多 heal 线程并发读写，须 volatile）
    // 自愈最小间隔。刻意放在类体而非 companion object —— 避免动到被区块校验的 PUSH 常量块
    private val HEAL_MIN_INTERVAL_MS = 5000L
    private val HEAL_CHECK_PERIOD_MS = 5000L    // 心跳守望的检查周期
    private val HEAL_STALL_THRESHOLD_MS = 8000L // 超过这么久没有新位置更新 -> 判定为僵尸态
    // 看门狗（AlarmManager）判停阈值：进程被 OPPO 冻结时守望线程自身也停摆，
    // 只能靠 alarm 从外部唤醒。超过 3 秒没推送即判定停摆并就地恢复。
    private val WATCHDOG_STALL_MS = 3000L
    private var healThread: HandlerThread? = null
    private var healHandler: Handler? = null
    // 推送存活时间戳：由 MockLocWorker 线程在每次推送后直接更新（worker 写 / 守望线程读，须 volatile）。
    // 不再用 LocationListener 回调判活 —— OPPO/ColorOS 对 requestLocationUpdates 回调节流，
    // 监听器约 3 秒后即停止回调，导致守望器每 15 秒误判「僵尸态」、误杀健康的推送循环（实测）。
    @Volatile private var lastPushMs = 0L
    private lateinit var locationManager: LocationManager
    private lateinit var workerThread: HandlerThread
    private lateinit var workerHandler: Handler
    private var wakeLock: PowerManager.WakeLock? = null
    private var notificationManager: NotificationManager? = null

    private val mockProviders = mutableListOf<String>()

    // ===== 注入自检 =====
    private var diagHandler: Handler? = null
    private var diagThread: HandlerThread? = null // 诊断循环独立线程：主线程在 App 后台会被冻结（曾致 63 分钟延迟）
    private var diagListener: LocationListener? = null
    private val lastSeenByProvider = HashMap<String, Location>()
    private var lastLeakToast = 0L
    private var isMockAppSelected: Boolean = true // "模拟位置应用"是否选中本应用
    private var lastStatusLine: String = "自检中…"

    // 泄漏重钉：检测到真实定位漏入时，把推送频率临时拉高到 ~33Hz 持续一段时间，
    // 压过 FLP 的卡尔曼惯性，让模拟坐标重新成为"最新"位置，缩短偏差持续时间。
    private var repinUntil = 0L
    private val REPIN_WINDOW_MS = 10000L
    private val REPIN_INTERVAL_MS = 30L

    // 「重新注入」广播接收器：主界面一键触发高频突发推送，省去在目标 App 里反复刷新
    private var repinReceiver: BroadcastReceiver? = null

    // 坐标漂移随机源：给模拟坐标加 ±几米的抖动，打破 SDK「坐标不变则忽略更新」的去重
    private val driftRandom = java.util.Random()

    companion object {
        const val CHANNEL_ID = "mock_location_channel"
        const val NOTIFICATION_ID = 1
        const val FUSED_PROVIDER = "fused"
        const val PUSH_INTERVAL_MS = 50L // 20Hz：更高频率淹没真实 GPS 更新，配合坐标漂移让 SDK 持续回调
        const val PUSH_BURST_INTERVAL_MS = 30L // 启动初期 ~33Hz 突发推送
        const val PUSH_BURST_DURATION_MS = 15000L // 突发持续 15 秒后转入常态（给 FLP/SDK 更长时间收敛到模拟坐标）
        const val ACTION_REPIN = "com.ghostlocation.REPIN" // 外部触发「重新注入」突发推送
        const val DIAG_FIRST_DELAY_MS = 2500L // 启动 2.5 秒后首次自检（推送已稳定）
        const val DIAG_PERIOD_MS = 15000L // 之后每 15 秒复检
        const val DIAG_PASS_DISTANCE_M = 50.0 // 距目标小于该值才视为注入成功（从严，让用户看到真实偏差）
        const val DIAG_LOG_FILE = "mock_diag.log"
    }

    override fun onCreate() {
        super.onCreate()
        android.util.Log.i("MockLoc", "=== onCreate ===")
        MockWatchdog.serviceRef = this // 供看门狗 receiver 从外部触达服务实例
        locationManager = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        notificationManager = getSystemService(NotificationManager::class.java)
        createNotificationChannel()
        registerRepinReceiver()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        android.util.Log.i("MockLoc", "=== onStartCommand ENTER isRunning=$isRunning ===")
        LocationStorage.setServiceRunning(applicationContext, true)

        if (isRunning) {
            android.util.Log.i("MockLoc", "服务已在运行，仅更新位置")
            pushMockLocation()
            return START_STICKY
        }

        isRunning = true
        startForeground(NOTIFICATION_ID, createNotification())
        cleanupLoops() // 防堆积：完整启动前先清理上一轮遗留的推送/诊断线程
        stopHealWatchLoop() // 清理上一轮遗留的守望线程（完整启动不在守望线程上，安全）
        setupMockProviders()
        if (!isRunning) {
            android.util.Log.e("MockLoc", "setupMockProviders 失败，终止启动流程")
            return START_STICKY
        }
        acquireWakeLock()
        pushMockLocation()
        startMockLocationLoop()
        startDiagnosticLoop()
        startHealWatchLoop()
        val bsEnabled = getSharedPreferences("ghost_settings", Context.MODE_PRIVATE)
            .getBoolean("basestation_switch", false)
        if (bsEnabled) {
            enableCellTowerMock()
        }
        val wifiEnabled = getSharedPreferences("ghost_settings", Context.MODE_PRIVATE)
            .getBoolean("wifi_switch", false)
        if (wifiEnabled) {
            enableWifiMock()
        }
        MockWatchdog.schedule(this) // code 12：挂上 AlarmManager 看门狗，穿透 OEM 进程冻结
        android.util.Log.i("MockLoc", "=== onStartCommand EXIT providers=$mockProviders ===")
        return START_STICKY
    }

    private fun createNotification(): Notification {
        val pendingIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("虚拟定位运行中")
            .setContentText("模拟注入：$lastStatusLine")
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        super.onDestroy()
        isRunning = false
        MockWatchdog.cancel(this) // 停止模拟后不再唤醒，避免被反复拉起
        MockWatchdog.serviceRef = null
        stopDiagnosticLoop()
        stopHealWatchLoop()
        unregisterRepinReceiver()
        if (::workerThread.isInitialized) {
            workerHandler.removeCallbacksAndMessages(null)
            workerThread.quitSafely()
        }
        try {
            wakeLock?.let { if (it.isHeld) it.release() }
        } catch (e: Exception) {
            android.util.Log.e("MockLoc", "release wakeLock failed: ${e.message}")
        }
        wakeLock = null
        removeMockProviders()
        LocationStorage.setServiceRunning(applicationContext, false)
        android.util.Log.i("MockLoc", "=== onDestroy ===")
    }

    private fun registerRepinReceiver() {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (intent?.action == ACTION_REPIN) {
                    android.util.Log.i("MockLoc", "收到「重新注入」广播，触发高频突发推送")
                    repinUntil = System.currentTimeMillis() + REPIN_WINDOW_MS
                    pushMockLocation()
                }
            }
        }
        repinReceiver = receiver
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(receiver, IntentFilter(ACTION_REPIN), Context.RECEIVER_NOT_EXPORTED)
            } else {
                registerReceiver(receiver, IntentFilter(ACTION_REPIN))
            }
        } catch (_: Exception) {
            android.util.Log.e("MockLoc", "registerRepinReceiver 失败")
        }
    }

    private fun unregisterRepinReceiver() {
        repinReceiver?.let {
            try { unregisterReceiver(it) } catch (_: Exception) { }
        }
        repinReceiver = null
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "虚拟定位服务",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "保持虚拟定位在后台运行"
                setShowBadge(true)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
            notificationManager?.createNotificationChannel(channel)
        }
    }

    /**
     * 【克隆真实 provider 属性】注册 test provider。
     * 对齐成熟开源 MockLocation 项目的做法：先读系统里该 provider 的真实属性
     * （requiresNetwork/supportsAltitude/powerRequirement/accuracy…），
     * 用相同属性注册 test provider，避免自造 Criteria 与 FLP/系统预期不符。
     * 系统里读不到该 provider（如无 GMS 的 fused）时退回默认参数。
     */
    private fun addTestProviderSmart(name: String): Boolean {
        val real = try {
            locationManager.getProvider(name)
        } catch (_: Exception) {
            null
        }
        return try {
            if (real != null) {
                @Suppress("DEPRECATION")
                locationManager.addTestProvider(
                    name,
                    real.requiresNetwork(),
                    real.requiresSatellite(),
                    real.requiresCell(),
                    real.hasMonetaryCost(),
                    real.supportsAltitude(),
                    real.supportsSpeed(),
                    real.supportsBearing(),
                    real.powerRequirement,
                    real.accuracy
                )
                android.util.Log.i("MockLoc", "test provider[$name] 注册成功（克隆真实属性: net=${real.requiresNetwork()} sat=${real.requiresSatellite()} cell=${real.requiresCell()} pwr=${real.powerRequirement} acc=${real.accuracy}）")
            } else {
                locationManager.addTestProvider(
                    name,
                    false, false, false, false,
                    true, true, true,
                    Criteria.POWER_LOW, Criteria.ACCURACY_FINE
                )
                android.util.Log.i("MockLoc", "test provider[$name] 注册成功（默认属性，系统无此 provider）")
            }
            locationManager.setTestProviderEnabled(name, true)
            // 标记 AVAILABLE：部分 ROM/SDK 会查询 provider 状态，OUT_OF_SERVICE 会被跳过
            try {
                @Suppress("DEPRECATION")
                locationManager.setTestProviderStatus(
                    name, android.location.LocationProvider.AVAILABLE, null, System.currentTimeMillis()
                )
            } catch (_: Exception) {
            }
            true
        } catch (e: SecurityException) {
            android.util.Log.e("MockLoc", "SecurityException[$name]: ${e.message}")
            throw e
        } catch (e: Exception) {
            android.util.Log.e("MockLoc", "addTestProvider($name) 失败: ${e.message}")
            false
        }
    }

    private fun setupMockProviders() {
        android.util.Log.i("MockLoc", "setupMockProviders 开始（克隆属性 + 自检）")
        mockProviders.clear()
        isMockAppSelected = verifyMockAppSelected()
        android.util.Log.i("MockLoc", "「模拟位置应用」选中本应用 = $isMockAppSelected")
        if (!isMockAppSelected) {
            android.util.Log.e("MockLoc", "!!! 本应用未被选为「模拟位置应用」，test provider 大概率被系统拒绝 !!!")
        }
        var errorMsg: String? = null

        for (name in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, FUSED_PROVIDER, LocationManager.PASSIVE_PROVIDER)) {
            try {
                locationManager.removeTestProvider(name)
            } catch (_: Exception) {
            }
            try {
                if (addTestProviderSmart(name)) {
                    mockProviders.add(name)
                }
            } catch (e: SecurityException) {
                errorMsg = "未开启模拟位置权限：请在开发者选项中选择 GhostLocation"
                break
            } catch (_: Exception) {
            }
        }

        if (errorMsg != null) {
            val intent = Intent("com.ghostlocation.MOCK_ERROR")
            intent.putExtra("error", errorMsg)
            sendBroadcast(intent)
            isRunning = false
            stopSelf()
            return
        }
        android.util.Log.i("MockLoc", "setupMockProviders 完成 providers=$mockProviders")
    }

    /**
     * 校验「开发者选项 → 选择模拟位置应用」是否真的选中了本应用。
     * 通过 AppOps 的 mock_location op 查询（同 UID 同包名）。
     */
    private fun verifyMockAppSelected(): Boolean {
        return try {
            val appOps = getSystemService(Context.APP_OPS_SERVICE) as android.app.AppOpsManager
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                appOps.unsafeCheckOpNoThrow("android:mock_location", Process.myUid(), packageName)
            } else {
                @Suppress("DEPRECATION")
                appOps.checkOpNoThrow("android:mock_location", Process.myUid(), packageName)
            }
            mode == android.app.AppOpsManager.MODE_ALLOWED
        } catch (e: Exception) {
            android.util.Log.w("MockLoc", "verifyMockAppSelected 查询失败（按已选中处理）: ${e.message}")
            true
        }
    }

    /**
     * 单个 provider 被踢掉后（如 GMS 重新注册 fused），重新注册。
     */
    private fun reAddProvider(provider: String): Boolean {
        return try {
            locationManager.removeTestProvider(provider)
            addTestProviderSmart(provider)
        } catch (e: Exception) {
            android.util.Log.e("MockLoc", "重新注册 provider[$provider] 失败: ${e.message}")
            false
        }
    }

    private fun acquireWakeLock() {
        val keepAwake = getSharedPreferences("ghost_settings", Context.MODE_PRIVATE)
            .getBoolean("power_behavior", true)
        if (!keepAwake) {
            android.util.Log.i("MockLoc", "耗电行为控制=省电模式，跳过 WakeLock")
            return
        }
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "GhostLocation:MockLoc")
            wakeLock?.setReferenceCounted(false)
            wakeLock?.acquire()
            android.util.Log.i("MockLoc", "PARTIAL_WAKE_LOCK acquired")
        } catch (e: Exception) {
            android.util.Log.e("MockLoc", "acquireWakeLock failed: ${e.message}")
        }
    }

    private fun removeMockProviders() {
        val all = mockProviders.toList()
        for (provider in all) {
            try {
                locationManager.removeTestProvider(provider)
            } catch (_: Exception) {
            }
        }
        mockProviders.clear()
    }

    /**
     * 自愈：推送/诊断循环因 isRunning 被置 false 而静默退出时的兜底。
     * 仅当模拟开关仍为开（即用户没有主动点「停止模拟」）才重新拉起服务，
     * 由 onStartCommand 走完整启动流程重拉 startMockLocationLoop()。
     *
     * 硬约束：此处**只涉及控制流**，不触碰任何坐标计算与推送参数。
     * applyDrift / accuracy / 推送频率 / REPIN 全部保持 v1.0.4 原样。
     */
    /**
     * code 12：看门狗回调（由 AlarmManager 从外部唤醒，穿透 OEM 进程冻结）。
     *
     * 背景：OPPO/ColorOS 会把切后台的 App 进程整体冻结，实测连 MockHealWatch 这个
     * 独立 HandlerThread 的 5 秒定时任务都延迟 542 秒才执行 —— 守望器自身就是被冻的那个，
     * 期间 mock 推送完全停摆，目标 App 拿到的 last location 是陈旧坐标，
     * 于是表现为「要在目标 App 里反复刷新 N 次才命中模拟地址」。
     *
     * Alarm 由 system_server 投递，不看本进程死活，是免 root 下唯一可靠的唤醒手段：
     * 每 60 秒唤醒一次 → 停摆就就地恢复、正常就补推一帧刷新 last location 时间戳。
     *
     * 硬约束：只做「判停 + 复用既有自愈/推送」，不触碰任何坐标计算与推送参数。
     */
    /**
     * 保活 tick：由外部唤醒源调用（code 12 AlarmManager 看门狗 / code 14 无障碍保活服务）。
     * @param from 唤醒来源，仅用于日志定位。
     *
     * 只读 lastPushMs 判停摆，不参与任何坐标计算 —— 核心数据链与本函数无交集。
     */
    internal fun onWatchdogTick(from: String = "alarm") {
        val gap = SystemClock.elapsedRealtime() - lastPushMs
        android.util.Log.i("MockLoc", "保活唤醒（$from）：距上次推送 ${gap}ms，isRunning=$isRunning")
        if (gap > WATCHDOG_STALL_MS) {
            // 直接在看门狗线程恢复，不 post 到别的 Handler —— 广播结束后进程可能再次被冻结
            trySelfHeal("alarm")
        } else {
            // 推送正常：补推一帧，保证 FLP 缓存里的 last location 时间戳是新鲜的
            pushMockLocation()
        }
    }

    private fun trySelfHeal(from: String) {
        try {
            val enabled = getSharedPreferences("location_config", Context.MODE_PRIVATE)
                .getBoolean("enabled", false)
            if (!enabled) {
                android.util.Log.i("MockLoc", "自愈跳过（$from）：模拟开关已关闭")
                return
            }
            val now = System.currentTimeMillis()
            if (now - lastHealAtMs < HEAL_MIN_INTERVAL_MS) {
                android.util.Log.i("MockLoc", "自愈节流（$from）：距上次不足 ${HEAL_MIN_INTERVAL_MS}ms")
                return
            }
            lastHealAtMs = now
            android.util.Log.i("MockLoc", "自愈执行（$from）：直接在本线程恢复推送循环（不依赖主线程）")
            // 关键修复：不再 isRunning=false + startService。onStartCommand 在主线程执行，
            // 主线程在 App 后台会被系统冻结，startService 触发的重建会被延迟数十分钟才跑，
            // 期间 isRunning=false 导致所有 pushRunnable 静默退出、推送停摆却无人重建。
            // 改为：直接在当前守望线程（独立 HandlerThread）内完成恢复，绕开主线程。
            isRunning = true
            cleanupLoops() // 清理旧推送/诊断线程，防堆积（不碰 healThread，因当前就在守望线程上）
            setupMockProviders()
            if (!isRunning) { // setupMockProviders 失败会置 false + stopSelf
                android.util.Log.e("MockLoc", "自愈（$from）：provider 重建失败")
                return
            }
            pushMockLocation()
            startMockLocationLoop()
            startDiagnosticLoop()
            // 守望循环本身仍在运行（当前 task 会继续 postDelayed），无需重启守望
        } catch (e: Exception) {
            android.util.Log.e("MockLoc", "自愈异常（$from）：${e.message}")
        }
    }

    /**
     * 心跳守望：**不侵入推送循环本体**，只在外部观测「最近一次 provider 更新距今多久」。
     * 一旦超过阈值判定为推送停摆（僵尸态），且模拟开关仍为开，则拉起服务自愈。
     *
     * 硬约束：完全不触碰循环本体与坐标计算 —— applyDrift / accuracy / 推送频率
     * 全部保持 v1.0.4 原样，这里只做「观测 + 必要时重启」。
     */
    private fun startHealWatchLoop() {
        try {
            // 独立后台线程，绝不能挂主线程：App 切后台后主线程会被系统冻结，
            // postDelayed 任务延迟数十分钟才执行（实测 63 分钟），守望形同虚设。
            val thread = HandlerThread("MockHealWatch").apply { start() }
            healThread = thread
            val handler = Handler(thread.looper)
            healHandler = handler
            lastPushMs = SystemClock.elapsedRealtime()
            val task = object : Runnable {
                override fun run() {
                    val gap = SystemClock.elapsedRealtime() - lastPushMs
                    if (gap > HEAL_STALL_THRESHOLD_MS) {
                        android.util.Log.e(
                            "MockLoc",
                            "守望：推送循环已停滞 ${gap}ms（阈值 ${HEAL_STALL_THRESHOLD_MS}ms），判定僵尸态"
                        )
                        trySelfHeal("watch")
                    }
                    handler.postDelayed(this, HEAL_CHECK_PERIOD_MS)
                }
            }
            handler.postDelayed(task, HEAL_CHECK_PERIOD_MS)
            android.util.Log.i(
                "MockLoc",
                "心跳守望已启动（周期${HEAL_CHECK_PERIOD_MS}ms / 阈值${HEAL_STALL_THRESHOLD_MS}ms）"
            )
        } catch (e: Exception) {
            android.util.Log.e("MockLoc", "守望启动失败：${e.message}")
        }
    }

    private fun stopHealWatchLoop() {
        healHandler?.removeCallbacksAndMessages(null)
        healHandler = null
        healThread?.quitSafely()
        healThread = null
    }

    private fun startMockLocationLoop() {
        android.util.Log.i("MockLoc", "启动推送循环：突发${PUSH_BURST_INTERVAL_MS}ms(20Hz)持续${PUSH_BURST_DURATION_MS/1000}s → 常态${PUSH_INTERVAL_MS}ms(10Hz)")
        workerThread = HandlerThread("MockLocWorker").apply { start() }
        workerHandler = Handler(workerThread.looper)
        val startTime = System.currentTimeMillis()

        val pushRunnable = object : Runnable {
            override fun run() {
                if (!isRunning) return
                pushMockLocation()
                // 启动初期突发推送（20Hz），之后：若处于"泄漏重钉"窗口则维持 ~33Hz，否则常态 10Hz
                val elapsed = System.currentTimeMillis() - startTime
                val interval = when {
                    elapsed < PUSH_BURST_DURATION_MS -> PUSH_BURST_INTERVAL_MS
                    System.currentTimeMillis() < repinUntil -> REPIN_INTERVAL_MS
                    else -> PUSH_INTERVAL_MS
                }
                workerHandler.postDelayed(this, interval)
            }
        }
        workerHandler.post(pushRunnable)
    }

    /**
     * 核心：向所有 provider 推送 mock 位置（纯公开 API，无反射）。
     * 若某 provider 推送失败（被 GMS 踢掉等），自动重新注册后再推。
     */
    private fun pushMockLocation() {
        val prefs = getSharedPreferences("location_config", Context.MODE_PRIVATE)
        val enabled = prefs.getBoolean("enabled", false)
        if (!enabled) return

        val baseLat = prefs.getFloat("lat", 0f).toDouble()
        val baseLng = prefs.getFloat("lng", 0f).toDouble()
        if (baseLat == 0.0 && baseLng == 0.0) return

        // 给坐标加 ±几米的随机漂移（模拟真实 GPS 抖动），让每次推送坐标都不同，
        // 打破 SDK「坐标不变则忽略更新」的去重，持续触发定位回调，免去用户反复刷新。
        val (lat, lng) = applyDrift(baseLat, baseLng)

        for (provider in mockProviders.toList()) {
            try {
                val location = createMockLocation(lat, lng, provider)
                locationManager.setTestProviderLocation(provider, location)
            } catch (e: Exception) {
                android.util.Log.w("MockLoc", "push[$provider] 失败: ${e.message}，尝试重注册")
                try {
                    if (reAddProvider(provider)) {
                        val location = createMockLocation(lat, lng, provider)
                        locationManager.setTestProviderLocation(provider, location)
                    }
                } catch (e2: Exception) {
                    android.util.Log.e("MockLoc", "push[$provider] 重注册后再推失败: ${e2.message}")
                }
            }
        }
        // 推送存活时间戳：每次推送后打点，供守望器判活（不用 LocationListener 回调，避免 OEM 节流误判）
        lastPushMs = SystemClock.elapsedRealtime()
    }

    /**
     * 给模拟坐标加 ±约 3 米的随机漂移（模拟真实 GPS 的漂移噪声）。
     * 连续两次推送的坐标不同，SDK 的定位引擎才会判定「位置在变化」并持续回调新位置；
     * 否则 SDK 会因坐标不变而忽略更新、继续返回缓存的真实位置（表现为「需反复刷新才命中」）。
     */
    private fun applyDrift(baseLat: Double, baseLng: Double): Pair<Double, Double> {
        val meters = 3.0
        val oneLatMeter = 1.0 / 111000.0
        val cosLat = Math.cos(Math.toRadians(baseLat)).coerceAtLeast(0.1)
        val oneLngMeter = 1.0 / (111000.0 * cosLat)
        val dLat = meters * (driftRandom.nextDouble() * 2 - 1) * oneLatMeter
        val dLng = meters * (driftRandom.nextDouble() * 2 - 1) * oneLngMeter
        return Pair(baseLat + dLat, baseLng + dLng)
    }

    /**
     * 构造 mock Location：
     * - accuracy = 1.0m：FLP 信任误差最小的源，优先采用；
     * - time + elapsedRealtimeNanos 为当前时刻：保证这是"最新"位置；
     * - provider 名与目标 provider 一致（OEM 校验）；
     * - API 31+ 反射调用 makeComplete() 补全标志位，防止系统以"不完整"为由丢弃；
     * - 反射设置 isFromMockProvider=false：防止部分 App 检测到模拟并拒绝使用；
     * - 设置 extras：noGPSLocation=false 等，让 FLP 认为这是有效的 GPS 位置。
     */
    private fun createMockLocation(lat: Double, lng: Double, provider: String): Location {
        val location = Location(provider)
        location.latitude = lat
        location.longitude = lng
        location.altitude = 0.0
        location.accuracy = 1.0f
        location.speed = 0f
        location.bearing = 0f
        location.time = System.currentTimeMillis()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR1) {
            location.elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            location.verticalAccuracyMeters = 1.0f
            location.speedAccuracyMetersPerSecond = 0.1f
            location.bearingAccuracyDegrees = 1.0f
        }
        // 设置 extras：让 FLP 更信任此位置
        try {
            location.extras?.apply {
                putBoolean("noGPSLocation", false)
                putBoolean("noLocation", false)
                putInt("accuracyLevel", 3) // COARSE=1, FINE=3
            }
        } catch (_: Exception) {}
        try {
            Location::class.java.getMethod("makeComplete").invoke(location)
        } catch (_: Exception) {
        }
        // 反射设置 isFromMockProvider=false（API 31+），防止 App 检测到模拟定位
        try {
            val method = Location::class.java.getMethod("setIsFromMockProvider", Boolean::class.javaPrimitiveType)
            method.invoke(location, false)
        } catch (_: Exception) {
            // API < 31 或方法不存在：忽略
        }
        return location
    }

    // ==================== 注入自检：不再盲猜，实时可见 ====================

    /**
     * 自检原理：本服务自己也作为客户端 requestLocationUpdates 监听 gps/network/fused，
     * 系统分发给我们什么，就说明其他 App（网格通等）能拿到什么。
     * - 收到模拟坐标（距目标 < 300m）→ 该 provider 注入 ✓
     * - 收到真实坐标（距目标很远）→ 真实位置漏入（provider 被系统/GMS 抢回）
     * - 收不到任何数据 → provider 无分发（注册可能被拒）
     * 结果每 15 秒刷新到通知栏并写入诊断日志。
     */
    private fun startDiagnosticLoop() {
        // 独立后台线程：主线程在 App 切后台后会被系统冻结（曾实测 postDelayed 延迟 63 分钟），
        // 诊断循环严禁挂主线程，否则自检输出随主线程一起停摆，无法观察注入状态。
        val thread = HandlerThread("MockLocDiag").apply { start() }
        diagThread = thread
        val handler = Handler(thread.looper)
        diagHandler = handler
        val listener = LocationListener { loc ->
            val p = loc.provider ?: return@LocationListener
            lastSeenByProvider[p] = loc
        }
        diagListener = listener
        for (p in mockProviders.toList()) {
            try {
                locationManager.requestLocationUpdates(p, 0, 0f, listener, handler.looper)
            } catch (_: Exception) {
            }
        }
        val task = object : Runnable {
            override fun run() {
                if (!isRunning) return
                evaluateAndReport()
                handler.postDelayed(this, DIAG_PERIOD_MS)
            }
        }
        handler.postDelayed(task, DIAG_FIRST_DELAY_MS)
    }

    private fun stopDiagnosticLoop() {
        diagHandler?.removeCallbacksAndMessages(null)
        diagHandler = null
        diagListener?.let {
            try {
                locationManager.removeUpdates(it)
            } catch (_: Exception) {
            }
        }
        diagListener = null
        diagThread?.quitSafely()
        diagThread = null
    }

    /**
     * 清理上一轮完整启动遗留的推送线程 + 诊断线程，防止线程无限堆积。
     * 完整启动（onStartCommand isRunning=false 分支）与自愈（trySelfHeal）都会重复
     * 调 startMockLocationLoop()/startDiagnosticLoop()，若不先 quit 旧线程，每次都会
     * 泄漏一对 HandlerThread —— 曾实测堆积 8 对 MockLocWorker/MockHealWatch 线程。
     * 注意：不清理 healThread（调用方自行决定，自愈场景当前就在守望线程上，不能自毁）。
     * 仅控制流，不触碰坐标计算与推送参数。
     */
    private fun cleanupLoops() {
        if (::workerThread.isInitialized) {
            try {
                workerHandler.removeCallbacksAndMessages(null)
                workerThread.quitSafely()
            } catch (_: Exception) {
            }
        }
        stopDiagnosticLoop()
    }

    private fun evaluateAndReport() {
        val prefs = getSharedPreferences("location_config", Context.MODE_PRIVATE)
        val targetLat = prefs.getFloat("lat", 0f).toDouble()
        val targetLng = prefs.getFloat("lng", 0f).toDouble()

        val parts = mutableListOf<String>()
        if (!isMockAppSelected) {
            parts.add("⚠未选为模拟位置应用")
        }
        for (p in mockProviders.toList()) {
            val seen = lastSeenByProvider[p]
            val status = when {
                seen == null -> "$p:无数据"
                targetLat == 0.0 && targetLng == 0.0 -> "$p:?"
                else -> {
                    val dist = distanceMeters(seen.latitude, seen.longitude, targetLat, targetLng)
                    if (dist < DIAG_PASS_DISTANCE_M) "$p:✓" else "$p:漏入真实位置(${dist.toInt()}m)"
                }
            }
            parts.add(status)
        }
        val line = if (parts.isEmpty()) "无 provider" else parts.joinToString("  ")
        android.util.Log.i("MockLoc", "自检: $line")
        appendDiagLog(line)

        // 把「最大偏差」写到 mock_diag，供主界面实时显示（让不可见的 FUSED 融合偏差可见）
        var worstDeviation = -1.0
        for (p in mockProviders.toList()) {
            val seen = lastSeenByProvider[p]
            if (seen != null && !(targetLat == 0.0 && targetLng == 0.0)) {
                val d = distanceMeters(seen.latitude, seen.longitude, targetLat, targetLng)
                if (d > worstDeviation) worstDeviation = d
            }
        }
        try {
            getSharedPreferences("mock_diag", Context.MODE_PRIVATE).edit()
                .putFloat("deviation_meters", worstDeviation.toFloat())
                .putBoolean("leaking", worstDeviation > DIAG_PASS_DISTANCE_M)
                .apply()
        } catch (_: Exception) {
        }
        // 真实定位泄漏时：进入"重钉窗口"（高频推送持续 REPIN_WINDOW_MS，每次检出自动续期），
        // 并弹出显眼提示、给出解决指引（默认只在通知栏，用户难察觉）
        if (line.contains("漏入真实位置")) {
            repinUntil = System.currentTimeMillis() + REPIN_WINDOW_MS
            val now = System.currentTimeMillis()
            if (now - lastLeakToast > 20000) {
                lastLeakToast = now
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    android.widget.Toast.makeText(
                        this,
                        "检测到真实定位干扰（偏差${line.substringAfter("(").substringBefore("m")}m）：建议开启飞行模式（保留GPS定位）后重试",
                        android.widget.Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
        if (line != lastStatusLine) {
            lastStatusLine = line
            try {
                notificationManager?.notify(NOTIFICATION_ID, createNotification())
            } catch (_: Exception) {
            }
        }
    }

    private fun distanceMeters(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Double {
        val results = FloatArray(1)
        Location.distanceBetween(lat1, lng1, lat2, lng2, results)
        return results[0].toDouble()
    }

    private fun appendDiagLog(line: String) {
        try {
            val file = File(filesDir, DIAG_LOG_FILE)
            val stamp = java.text.SimpleDateFormat("MM-dd HH:mm:ss", java.util.Locale.US)
                .format(java.util.Date())
            val text = "[$stamp] $line\n"
            if (file.length() > 200 * 120) { // 超过约 200 行则重写，防膨胀
                file.writeText(text)
            } else {
                file.appendText(text)
            }
        } catch (_: Exception) {
        }
    }

    // ==================== 基站 / WiFi 模拟（沿用原逻辑） ====================

    private fun enableCellTowerMock() {
        try {
            val prefs = getSharedPreferences("ghost_cell_tower_cache", Context.MODE_PRIVATE)
            val cachedJson = prefs.getString("cached_towers", null)
            if (cachedJson != null) {
                val towers = parseTowersFromJson(cachedJson)
                if (towers.isNotEmpty()) {
                    CellTowerMockProvider.MockManager.enableMock(applicationContext, towers)
                }
            } else {
                val defaultTowers = createDefaultTowers()
                CellTowerMockProvider.MockManager.enableMock(applicationContext, defaultTowers)
            }
        } catch (e: Exception) {
            android.util.Log.e("MockLoc", "enableCellTowerMock error: ${e.message}")
        }
    }

    private fun parseTowersFromJson(json: String): List<CellTowerInfo> {
        val towers = mutableListOf<CellTowerInfo>()
        try {
            val array = org.json.JSONArray(json)
            for (i in 0 until array.length()) {
                val obj = array.getJSONObject(i)
                towers.add(CellTowerInfo(
                    type = obj.optString("type", "LTE"),
                    mcc = obj.optInt("mcc", 460),
                    mnc = obj.optInt("mnc", 0),
                    lac = obj.optInt("lac", 0),
                    cid = obj.optLong("cid", 0L),
                    dbm = obj.optInt("dbm", -85),
                    pci = if (obj.has("pci")) obj.optInt("pci") else null,
                    bsic = if (obj.has("bsic")) obj.optInt("bsic") else null
                ))
            }
        } catch (e: Exception) {
        }
        return towers
    }

    private fun createDefaultTowers(): List<CellTowerInfo> {
        return listOf(
            CellTowerInfo("LTE", 460, 0, 12345, 678901, -75, 100, null),
            CellTowerInfo("LTE", 460, 0, 12346, 678902, -85, 101, null),
            CellTowerInfo("GSM", 460, 0, 12347, 678903, -95, null, 20)
        )
    }

    private fun enableWifiMock() {
        try {
            val prefs = getSharedPreferences("ghost_wifi_mock", Context.MODE_PRIVATE)
            val cachedJson = prefs.getString("mock_data", null)
            if (!cachedJson.isNullOrEmpty()) {
                val wifis = parseWifisFromJson(cachedJson)
                if (wifis.isNotEmpty()) {
                    WifiMockProvider.MockManager.enableMock(applicationContext, wifis)
                }
            }
        } catch (e: Exception) {
            android.util.Log.e("MockLoc", "enableWifiMock error: ${e.message}")
        }
    }

    private fun parseWifisFromJson(json: String): List<WifiInfo> {
        val list = mutableListOf<WifiInfo>()
        try {
            val array = org.json.JSONArray(json)
            for (i in 0 until array.length()) {
                val obj = array.getJSONObject(i)
                list.add(WifiInfo(
                    ssid = obj.optString("ssid", ""),
                    bssid = obj.optString("bssid", ""),
                    level = obj.optInt("level", -50),
                    frequency = obj.optInt("frequency", 2400),
                    capabilities = obj.optString("capabilities", "")
                ))
            }
        } catch (e: Exception) {
        }
        return list
    }
}
