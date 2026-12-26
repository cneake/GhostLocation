package com.ghostlocation

import android.content.Context
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 闹钟链路日志：排程 → 触发 → 震动 → 铃声 → 提醒页，每个环节留痕。
 * 存 SharedPreferences 环形缓冲（最近 12 条），闹钟列表页诊断条展示最近几条，
 * 用于定位「闹钟不响」到底断在哪一环。
 */
object AlarmLog {
    private const val PREF = "alarm_diag"
    private const val KEY = "chain_log"
    private const val MAX = 12

    private val fmt = SimpleDateFormat("MM-dd HH:mm:ss", Locale.US)

    fun log(ctx: Context, msg: String) {
        try {
            val p = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            val lines = (p.getString(KEY, "") ?: "")
                .split('\n').filter { it.isNotBlank() }.toMutableList()
            lines.add("${fmt.format(Date())}  $msg")
            val kept = if (lines.size > MAX) lines.takeLast(MAX) else lines
            p.edit().putString(KEY, kept.joinToString("\n")).apply()
        } catch (_: Exception) {
            // 日志自身绝不能影响主流程
        }
    }

    /** 最近 n 条链路事件（老→新），无记录返回空串 */
    fun tail(ctx: Context, n: Int = 3): String =
        try {
            (ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString(KEY, "") ?: "")
                .split('\n').filter { it.isNotBlank() }
                .takeLast(n).joinToString("\n")
        } catch (_: Exception) {
            ""
        }
}
