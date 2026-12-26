package com.ghostlocation

import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.AlarmClock
import java.util.ArrayList
import java.util.Calendar

/**
 * 系统闹钟桥接：把 GhostLocation 的闹钟直接委托给系统时钟 App（com.android.deskclock 等）。
 *
 * 为什么这么做：系统时钟 App 是系统级应用，息屏 / 锁屏 / 省电策略都拦不住它，
 * 到点必然响铃、亮屏、全屏、震动——这是所有 OEM ROM 上最可靠的闹钟通道。
 * 之前的方案在广播里自己播放铃声 + 拉全屏页，会被国产 ROM 的后台冻结 / 后台启动 Activity 限制拦截，
 * 表现为「息屏后只剩声音 / 通知、没有全屏页」甚至不响。
 *
 * 注意：
 * - 系统闹钟由系统时钟 App 自行持久化（跨重启、跨息屏都在），本应用无需重排。
 * - 关闭 / 删除本应用闹钟时，尽力用 ACTION_DISMISS_ALARM 取消；部分 ROM 不支持自动取消，
 *   需引导用户到系统时钟 App 手动删除（App 内提供「打开系统时钟」入口）。
 */
object SystemAlarmBridge {

    /** 设备是否有可处理「设置闹钟」Intent 的系统时钟 App */
    fun hasSystemClock(context: Context): Boolean {
        val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
            putExtra(AlarmClock.EXTRA_HOUR, 0)
            putExtra(AlarmClock.EXTRA_MINUTES, 0)
        }
        return intent.resolveActivity(context.packageManager) != null
    }

    /** 生成系统闹钟的标识文案：只保留用户自定义文案，ID 与品牌均隐藏（系统时钟无法控制字号/颜色，纯文本最干净） */
    private fun labelOf(alarm: Alarm): String {
        return alarm.label.ifBlank { "闹钟提醒" }
    }

    /** 把一条 GhostLocation 闹钟推送到系统时钟 App（重复 / 单次均支持） */
    fun setAlarm(context: Context, alarm: Alarm): Boolean {
        return setAlarmAt(
            context, alarm.hour, alarm.minute, labelOf(alarm),
            alarm.repeatDays, alarm.vibrate
        )
    }

    /** 在 minutes 分钟后设一个一次性系统闹钟（用于「测试响铃」） */
    fun setInMinutesFromNow(context: Context, minutes: Int, label: String): Boolean {
        val c = Calendar.getInstance().apply { add(Calendar.MINUTE, minutes) }
        return setAlarmAt(
            context,
            c.get(Calendar.HOUR_OF_DAY),
            c.get(Calendar.MINUTE),
            label, emptySet(), true
        )
    }

    private fun setAlarmAt(
        context: Context,
        hour: Int,
        minute: Int,
        label: String,
        repeatDays: Set<Int>,
        vibrate: Boolean
    ): Boolean {
        return try {
            val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
                putExtra(AlarmClock.EXTRA_HOUR, hour)
                putExtra(AlarmClock.EXTRA_MINUTES, minute)
                putExtra(AlarmClock.EXTRA_MESSAGE, label)
                putExtra(AlarmClock.EXTRA_VIBRATE, vibrate)
                putExtra(AlarmClock.EXTRA_RINGTONE, true)
                putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                if (repeatDays.isNotEmpty()) {
                    val days = ArrayList<Int>()
                    repeatDays.forEach { days.add(it) }
                    putIntegerArrayListExtra(AlarmClock.EXTRA_DAYS, days)
                }
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            AlarmLog.log(context, "已委托系统闹钟：$label @ %02d:%02d".format(hour, minute))
            true
        } catch (e: Exception) {
            AlarmLog.log(context, "委托系统闹钟失败：${e.message}")
            false
        }
    }

    /** 尽力取消系统时钟里对应的闹钟（部分 ROM 不支持自动取消，需手动） */
    fun dismissAlarm(context: Context, alarm: Alarm): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                val intent = Intent(AlarmClock.ACTION_DISMISS_ALARM).apply {
                    putExtra(AlarmClock.EXTRA_ALARM_SEARCH_MODE, "android.intent.extra.alarm.SEARCH_MODE_LABEL")
                    putExtra(AlarmClock.EXTRA_MESSAGE, labelOf(alarm))
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
                AlarmLog.log(context, "已请求系统取消闹钟：${labelOf(alarm)}")
                return true
            } catch (e: Exception) {
                AlarmLog.log(context, "请求系统取消闹钟失败（请手动到系统时钟删除）：${e.message}")
            }
        }
        return false
    }

    /** 打开系统时钟 App，方便用户查看 / 管理 / 删除 GhostLocation 闹钟 */
    fun openSystemClock(context: Context): Boolean {
        try {
            val intent = Intent(AlarmClock.ACTION_SHOW_ALARMS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (intent.resolveActivity(context.packageManager) != null) {
                context.startActivity(intent)
                return true
            }
        } catch (_: Exception) { }
        // 退而求其次：直接用 SET_ALARM 打开时钟 App
        try {
            val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
                putExtra(AlarmClock.EXTRA_HOUR, 0)
                putExtra(AlarmClock.EXTRA_MINUTES, 0)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            return true
        } catch (_: Exception) { }
        return false
    }
}
