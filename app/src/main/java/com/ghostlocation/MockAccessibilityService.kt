package com.ghostlocation

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Intent
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent

/**
 * code 14：无障碍保活服务 —— 免 root 下唯一能稳定穿透 OPPO/ColorOS 深度冻结的机制。
 *
 * ===== 为什么需要它（实测证据，2026-09-10 10:12）=====
 * 现象：App 切后台后，OPPO 会把**整个进程**冻住。实测 MockLocWorker / MockLocDiag /
 * MockHealWatch 三条独立 HandlerThread 的 CPU 执行时间 37 秒内**零增长**，
 * `dumpsys location` 的 `et` 冻结在 +10d2h25m33s880ms 不动，logcat 完全静默。
 * 但系统仍显示：屏幕亮 + 非 Doze(deviceidle ACTIVE) + 前台服务在位 + WakeLock 在手
 * —— 即 OPPO 完全无视前台服务与 wakelock，照样停 CPU。
 *
 * code 12 的 AlarmManager 看门狗**挡不住**：alarm 的广播投递本身也被挂起，
 * 实测切桌面静置 3.5 分钟零唤醒，回前台的瞬间才补触发（同时守望器报「停滞 240875ms」）。
 * 10:16 又一次实测：冻结 448482ms（7 分 28 秒），拉起 App 才恢复。
 *
 * ===== 为什么无障碍服务能破 =====
 * AccessibilityService 由 system_server 的 AccessibilityManagerService **主动绑定并持有**，
 * 绑定关系在 system_server 侧，OPPO 的冻结策略对本 App 进程连带豁免/降权。
 * 更关键的是：它是**事件驱动**的 —— 用户一打开目标 App，窗口事件立刻把本进程叫醒，
 * 我们在目标 App 完成定位 SDK 初始化之前就把坐标补推到位，于是「不用刷新 N 次」。
 *
 * ===== 与上一轮的 NULL 边界 =====
 * 本类只做「被唤醒 → 判停摆 → 复用既有自愈/推送」，不参与任何坐标计算、不改推送参数。
 */
class MockAccessibilityService : AccessibilityService() {

    companion object {
        private const val TAG = "MockLoc"

        @Volatile
        var instance: MockAccessibilityService? = null

        /** 无障碍服务是否已启用（进程内实例判据，服务绑定后为 true） */
        fun isEnabled(): Boolean = instance != null

        /**
         * 系统级判据：直接读 Settings.Secure，不依赖本进程内是否已绑定。
         * 用于 UI 显示与「开启模拟时提示」——进程刚起来、服务还没绑定完也能判准。
         */
        fun isEnabledInSystem(context: android.content.Context): Boolean {
            return try {
                val raw = Settings.Secure.getString(
                    context.contentResolver,
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
                )
                if (raw.isNullOrBlank()) {
                    false
                } else {
                    raw.split(':').any { entry ->
                        val pkg = entry.substringBefore('/')
                        pkg == context.packageName
                    }
                }
            } catch (_: Exception) {
                false
            }
        }

        /** 跳到系统无障碍设置页，用户手动开启本服务 */
        fun openSettings(context: android.content.Context) {
            try {
                context.startActivity(
                    Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            } catch (_: Exception) {
            }
        }
    }

    override fun onServiceConnected() {
        instance = this
        serviceInfo = AccessibilityServiceInfo().apply {
            // 只监听「窗口状态变化」：App 切换 / Activity 出现，开销极低，且正好覆盖用户操作时刻
            eventTypes = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
            feedbackType = AccessibilityServiceInfo.FEEDBACK_GENERIC
            notificationTimeout = 50L
        }
        android.util.Log.i(TAG, "无障碍保活服务已连接")
        healIfNeeded("无障碍-连接")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val pkg = event?.packageName?.toString() ?: return
        if (pkg == packageName) return         // 忽略自身界面切换，避免自激
        if (pkg == "com.android.systemui") return
        healIfNeeded("无障碍-窗口:$pkg")
    }

    override fun onInterrupt() {}

    override fun onUnbind(intent: Intent?): Boolean {
        instance = null
        android.util.Log.w(TAG, "无障碍保活服务被解绑")
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        instance = null
        super.onDestroy()
    }

    /**
     * 判停摆 → 就地恢复。绝不在主线程排队：本进程随时可能再次被冻结。
     * 复用 code 12 已验证的 onWatchdogTick 逻辑（读 lastPushMs 判 gap）。
     */
    private fun healIfNeeded(from: String) {
        val svc = MockWatchdog.serviceRef
        if (svc == null) {
            // 服务实例没了（进程被杀后重建）：best-effort 拉起，走完整启动流程
            MockWatchdog.restartServiceBestEffort(this)
            return
        }
        try {
            svc.onWatchdogTick(from)
        } catch (e: Exception) {
            android.util.Log.e(TAG, "保活判活异常（$from）：${e.message}")
        }
    }
}
