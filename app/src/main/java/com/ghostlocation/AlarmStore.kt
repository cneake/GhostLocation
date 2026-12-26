package com.ghostlocation

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

/**
 * 闹钟持久化（SharedPreferences + org.json）
 * 所有闹钟存于同一个 JSONArray，键 "alarms"。
 */
object AlarmStore {

    private const val PREFS_NAME = "ghost_alarms"
    private const val KEY_ALARMS = "alarms"
    private const val KEY_SEQ = "id_seq"

    private fun prefs(ctx: Context): SharedPreferences =
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun toJson(a: Alarm): JSONObject = JSONObject().apply {
        put("id", a.id)
        put("hour", a.hour)
        put("minute", a.minute)
        put("enabled", a.enabled)
        put("label", a.label)
        put("vibrate", a.vibrate)
        put("ringtone", a.ringtone)
        val arr = JSONArray()
        a.repeatDays.forEach { arr.put(it) }
        put("repeatDays", arr)
    }

    private fun fromJson(o: JSONObject): Alarm = Alarm(
        id = o.getInt("id"),
        hour = o.getInt("hour"),
        minute = o.getInt("minute"),
        enabled = if (o.has("enabled")) o.getBoolean("enabled") else true,
        label = if (o.has("label")) o.getString("label") else "闹钟提醒",
        vibrate = if (o.has("vibrate")) o.getBoolean("vibrate") else true,
        ringtone = if (o.has("ringtone")) o.getBoolean("ringtone") else true,
        repeatDays = run {
            val set = mutableSetOf<Int>()
            val arr = o.optJSONArray("repeatDays") ?: JSONArray()
            for (i in 0 until arr.length()) set.add(arr.getInt(i))
            set
        }
    )

    private fun readAll(ctx: Context): MutableList<Alarm> {
        val raw = prefs(ctx).getString(KEY_ALARMS, "[]") ?: "[]"
        val arr = JSONArray(raw)
        val list = mutableListOf<Alarm>()
        for (i in 0 until arr.length()) list.add(fromJson(arr.getJSONObject(i)))
        return list
    }

    private fun writeAll(ctx: Context, list: List<Alarm>) {
        val arr = JSONArray()
        list.forEach { arr.put(toJson(it)) }
        prefs(ctx).edit().putString(KEY_ALARMS, arr.toString()).apply()
    }

    fun getAll(ctx: Context): List<Alarm> = readAll(ctx).sortedWith(compareBy({ it.hour }, { it.minute }))

    fun get(ctx: Context, id: Int): Alarm? = readAll(ctx).firstOrNull { it.id == id }

    /** 新增：分配自增 id 并写入 */
    fun insert(ctx: Context, alarm: Alarm): Alarm {
        val seq = prefs(ctx).getInt(KEY_SEQ, 0) + 1
        prefs(ctx).edit().putInt(KEY_SEQ, seq).apply()
        val withId = if (alarm.id == 0) alarm.copy(id = seq) else alarm
        val list = readAll(ctx).toMutableList().apply { add(withId) }
        writeAll(ctx, list)
        return withId
    }

    fun update(ctx: Context, alarm: Alarm) {
        val list = readAll(ctx).map { if (it.id == alarm.id) alarm else it }
        writeAll(ctx, list)
    }

    fun delete(ctx: Context, id: Int) {
        val list = readAll(ctx).filter { it.id != id }
        writeAll(ctx, list)
    }
}
