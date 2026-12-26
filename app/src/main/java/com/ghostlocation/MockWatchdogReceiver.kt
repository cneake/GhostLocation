package com.ghostlocation

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock

/**
 * code 12：看门狗（AlarmManager 唤醒，穿透 OEM 进程冻结）。
 *
 * 解决的核心问题：「目标 App 要反复刷新 N 次才命中模拟地址」。
 *
 * 根因：OPPO/ColorOS 会把切后台的 App 进程整体冻结。实测 2026-09-10 08:36~08:45，
 * 推送/诊断/守望三条独立 HandlerThread 的 CPU 执行时间全部零增长，守望器本该 5 秒一检，
 * 实际延迟 **542387ms** 才执行 —— 守望器自己就是被冻住的那个。
 * 期间 mock 推送完全停摆，系统缓存里的 last location 变成陈旧坐标（甚至回落真实位置），
 * 目标 App 每次刷新拿到的都是旧值，于是要刷 N 次、靠用户来回切换唤醒进程才命中。
 *
 * 对策：AlarmManager 由 system_server 投递，**不看本进程死活**，
 * 是免 root 下唯一能穿透进程冻结把本进程叫醒的机制。每 60 秒唤醒一次：
 *   - 停摆（gap > 3s）→ 就地恢复推送循环
 *   - 正常 → 补推一帧，刷新 last location 的时间戳，保证目标 App 取到的是新鲜坐标
 *
 * 硬约束：全程只做「唤醒 + 判停 + 复用既有自愈/推送」，不参与任何坐标计算与推送参数。
 */
object MockWatchdog {
    const val ACTION_WATCHDOG = "com.ghostlocation.WATCHDOG"
    const val WATCHDOG_PERIOD_MS = 60_000L // 每 60 秒唤醒一次

    /** 服务实例引用（onDestroy 会置空，避免泄漏） */
    @Volatile
    var serviceRef: MockLocationService? = null

    private fun watchdogIntent(context: Context): Intent =
        Intent(context, MockWatchdogReceiver::class.java).setAction(ACTION_WATCHDOG)

    private fun watchdogPendingIntent(context: Context): PendingIntent =
        PendingIntent.getBroadcast(
            context, 1001, watchdogIntent(context),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

    /** 调度下一次唤醒（alarm 是一次性的，每次触发后必须重新调度，否则唤醒链断掉） */
    fun schedule(context: Context) {
        try {
            val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            val trigger = SystemClock.elapsedRealtime() + WATCHDOG_PERIOD_MS
            val pi = watchdogPendingIntent(context)
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S && am.canScheduleExactAlarms()) {
                am.setExact(AlarmManager.ELAPSED_REALTIME_WAKEUP, trigger, pi)
            } else {
                am.setWindow(AlarmManager.ELAPSED_REALTIME_WAKEUP, trigger, 30_000L, pi)
            }
        } catch (e: Exception) {
            android.util.Log.e("MockLoc", "看门狗调度失败：${e.message}")
        }
    }

    fun cancel(context: Context) {
        try {
            val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            am.cancel(watchdogPendingIntent(context))
            android.util.Log.i("MockLoc", "看门狗已取消")
        } catch (e: Exception) {
            android.util.Log.e("MockLoc", "看门狗取消失败：${e.message}")
        }
    }

    /** 进程被杀后 alarm 仍会触发：服务实例不存在时 best-effort 拉起（Android 12+ 后台启 FGS 可能被拒，忽略） */
    fun restartServiceBestEffort(context: Context) {
        try {
            val enabled = context.getSharedPreferences("location_config", Context.MODE_PRIVATE)
                .getBoolean("enabled", false)
            if (!enabled) return
            val i = Intent(context, MockLocationService::class.java)
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                context.startForegroundService(i)
            } else {
                context.startService(i)
            }
            android.util.Log.i("MockLoc", "看门狗：服务不存在，已尝试拉起")
        } catch (e: Exception) {
            android.util.Log.w("MockLoc", "看门狗拉起服务失败（可忽略）：${e.message}")
        }
    }
}

/**
 * 看门狗接收器：静态注册（进程被杀后仍能被系统拉起），exported=false（外部应用无法触发）。
 */
class MockWatchdogReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        // code 17 关键修复：**先同步排下一次唤醒，再干活**。
        // 原实现把 schedule() 放在子线程末尾：进程一旦在广播处理途中被冻结，
        // 线程没跑完 ⇒ 下一次 alarm 没排上 ⇒ 唤醒链永久断裂（2026-09-12 实测 26 分钟零唤醒）。
        // 提到 onReceive 同步路径后，无论后续是否被冻结，唤醒链都不会断。
        try {
            MockWatchdog.schedule(context)
        } catch (e: Exception) {
            android.util.Log.e("MockLoc", "看门狗排期失败：${e.message}")
        }
        val result = goAsync()
        Thread {
            try {
                val svc = MockWatchdog.serviceRef
                if (svc != null) {
                    svc.onWatchdogTick()
                } else {
                    MockWatchdog.restartServiceBestEffort(context)
                }
            } catch (e: Exception) {
                android.util.Log.e("MockLoc", "看门狗回调异常：${e.message}")
            } finally {
                try {
                    result.finish()
                } catch (_: Exception) {
                }
            }
        }.start()
    }
}
