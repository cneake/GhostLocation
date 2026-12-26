package com.ghostlocation

/**
 * 闹钟数据模型
 *
 * @param id          自增主键（同时作为 AlarmManager PendingIntent 的 requestCode）
 * @param hour        触发小时 0-23
 * @param minute      触发分钟 0-59
 * @param repeatDays  重复星期集合，存 Calendar.DAY_OF_WEEK（Calendar.SUNDAY=1 .. Calendar.SATURDAY=7）
 *                    为空表示「仅一次」
 * @param enabled     是否启用（关闭则不调度）
 * @param label       用户自定义的提醒文案
 * @param vibrate     触发时是否震动
 * @param ringtone    触发时是否播放默认铃声
 */
data class Alarm(
    val id: Int,
    val hour: Int,
    val minute: Int,
    val repeatDays: Set<Int>,
    val enabled: Boolean,
    val label: String,
    val vibrate: Boolean,
    val ringtone: Boolean = true
)
