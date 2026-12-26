package com.ghostlocation

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.TimePicker
import android.widget.Toast
import android.widget.ToggleButton
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.core.content.ContextCompat

/**
 * 闹钟列表页：
 * - 闹钟已委托系统时钟 App（SystemAlarmBridge），息屏/锁屏由系统负责准时响铃
 * - 列表展示所有闹钟（时间/重复/自定义文案/启用开关）
 * - 点击条目编辑，删除图标/长按删除
 * - 右上角添加新闹钟
 */
class AlarmListActivity : AppCompatActivity() {

    private lateinit var listContainer: LinearLayout
    private lateinit var emptyHint: TextView

    // 星期按钮顺序：一 二 三 四 五 六 日
    private val dayButtonIds = intArrayOf(
        R.id.tb_day_1, R.id.tb_day_2, R.id.tb_day_3, R.id.tb_day_4,
        R.id.tb_day_5, R.id.tb_day_6, R.id.tb_day_7
    )
    // 对应 Calendar.DAY_OF_WEEK
    private val dayValues = intArrayOf(
        java.util.Calendar.MONDAY, java.util.Calendar.TUESDAY, java.util.Calendar.WEDNESDAY,
        java.util.Calendar.THURSDAY, java.util.Calendar.FRIDAY, java.util.Calendar.SATURDAY,
        java.util.Calendar.SUNDAY
    )
    private val dayNames = arrayOf("一", "二", "三", "四", "五", "六", "日")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_alarm_list)

        listContainer = findViewById(R.id.alarm_list_container)
        emptyHint = findViewById(R.id.alarm_empty_hint)

        findViewById<ImageButton>(R.id.btn_alarm_back).setOnClickListener { finish() }
        findViewById<ImageButton>(R.id.btn_alarm_add).setOnClickListener { showEditDialog(null) }
    }

    override fun onResume() {
        super.onResume()
        // 闹钟已委托系统时钟 App，由系统自行持久化与响铃，本应用不再重排，
        // 否则会与系统闹钟双响。
        refreshList()
    }

    private fun refreshList() {
        listContainer.removeAllViews()
        addSystemClockNote()
        val alarms = AlarmStore.getAll(this).filter { it.id < 880000 }
        emptyHint.visibility = if (alarms.isEmpty()) View.VISIBLE else View.GONE
        if (alarms.isEmpty()) listContainer.addView(emptyHint)
        val inflater = LayoutInflater.from(this)
        alarms.forEach { alarm ->
            val item = inflater.inflate(R.layout.item_alarm, listContainer, false)

            item.findViewById<TextView>(R.id.item_alarm_time).text =
                String.format("%02d:%02d", alarm.hour, alarm.minute)
            item.findViewById<TextView>(R.id.item_alarm_repeat).text = repeatText(alarm)
            val labelView = item.findViewById<TextView>(R.id.item_alarm_label)
            labelView.text = alarm.label.ifBlank { "闹钟提醒" }
            labelView.visibility = View.VISIBLE

            val nextView = item.findViewById<TextView>(R.id.item_alarm_next)
            if (alarm.enabled) {
                nextView.visibility = View.VISIBLE
                nextView.text = nextTriggerText(alarm)
            } else {
                nextView.visibility = View.GONE
            }

            val sw = item.findViewById<SwitchCompat>(R.id.item_alarm_switch)
            sw.isChecked = alarm.enabled
            sw.setOnCheckedChangeListener { _, checked ->
                val updated = alarm.copy(enabled = checked)
                AlarmStore.update(this, updated)
                if (checked) {
                    SystemAlarmBridge.setAlarm(this, updated)
                } else {
                    SystemAlarmBridge.dismissAlarm(this, updated)
                    Toast.makeText(this, "本应用已关闭该闹钟；若系统时钟里仍有，请到系统时钟手动删除", Toast.LENGTH_LONG).show()
                }
                refreshList()
            }

            // 卡片上的删除图标：点击直接弹确认框（ImageButton 自身消费点击，不触发编辑）
            item.findViewById<ImageButton>(R.id.item_alarm_delete).setOnClickListener {
                confirmDelete(alarm)
            }
            // 点击编辑（开关/删除图标自身消费点击，不冲突）
            item.setOnClickListener { showEditDialog(alarm) }
            // 长按删除（冗余入口）
            item.setOnLongClickListener {
                confirmDelete(alarm)
                true
            }

            listContainer.addView(item)
        }
    }

    /** 顶部说明：闹钟已委托系统时钟 App，息屏必响 */
    private fun addSystemClockNote() {
        val ok = SystemAlarmBridge.hasSystemClock(this)
        val tv = TextView(this)
        val lp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        )
        lp.bottomMargin = dp(12)
        tv.layoutParams = lp
        tv.setBackgroundResource(R.drawable.bg_alarm_item)
        tv.setPadding(dp(14), dp(12), dp(14), dp(12))
        tv.textSize = 12.5f
        tv.setLineSpacing(0f, 1.2f)
        if (ok) {
            tv.setTextColor(ContextCompat.getColor(this, R.color.theme_primary))
            tv.text = "✅ 点击右上角图标添加自定义闹钟"
        } else {
            tv.setTextColor(ContextCompat.getColor(this, R.color.error))
            tv.text = "⚠ 未找到系统时钟 App，无法委托系统闹钟，请改用其他方式。"
        }
        listContainer.addView(tv)
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun repeatText(alarm: Alarm): String {
        val days = alarm.repeatDays
        if (days.isEmpty()) return "仅一次"
        if (days.size == 7) return "每天"
        val sb = StringBuilder("每周 ")
        for (i in dayValues.indices) {
            if (days.contains(dayValues[i])) sb.append(dayNames[i]).append(" ")
        }
        return sb.toString().trim()
    }

    private fun confirmDelete(alarm: Alarm) {
        val dialog = AlertDialog.Builder(this, R.style.Theme_GhostLocation_Dialog)
            .setTitle("删除闹钟")
            .setMessage("确定删除 ${String.format("%02d:%02d", alarm.hour, alarm.minute)} 这个闹钟吗？")
            .            setPositiveButton("删除") { _, _ ->
                AlarmStore.delete(this, alarm.id)
                SystemAlarmBridge.dismissAlarm(this, alarm)
                refreshList()
                Toast.makeText(this, "已删除；若系统时钟里仍有对应闹钟，请手动删除", Toast.LENGTH_LONG).show()
            }
            .setNegativeButton("取消", null)
            .create()
        DialogStyleHelper.styleDialog(dialog)
        dialog.show()
    }

    /** 编辑/新增对话框。existing 为 null 表示新增。 */
    private fun showEditDialog(existing: Alarm?) {
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_alarm_edit, null)

        val picker = view.findViewById<TimePicker>(R.id.picker_alarm_time)
        picker.setIs24HourView(true)
        if (existing != null) {
            picker.hour = existing.hour
            picker.minute = existing.minute
        } else {
            val cal = java.util.Calendar.getInstance()
            picker.hour = cal.get(java.util.Calendar.HOUR_OF_DAY)
            picker.minute = cal.get(java.util.Calendar.MINUTE)
        }

        val dayButtons = dayButtonIds.map { view.findViewById<ToggleButton>(it) }
        dayButtons.forEachIndexed { i, btn ->
            btn.isChecked = existing?.repeatDays?.contains(dayValues[i]) ?: false
        }

        val labelEdit = view.findViewById<EditText>(R.id.et_alarm_label)
        labelEdit.setText(existing?.label ?: "")

        // 提醒文案快捷预设：点一下填进输入框，可继续手改；文案会作为闹钟标签伴随系统闹钟显示
        val presetChips = listOf(
            "小主打卡喽", "该打上班喽", "该下班啦",
            "该喝水啦", "该睡觉喽", "摸鱼时间到", "该起身活动"
        )
        val chipContainer = view.findViewById<LinearLayout>(R.id.chip_container)
        val teal = ContextCompat.getColor(this, R.color.teal_primary)
        presetChips.forEach { text ->
            val chip = TextView(this).apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = dp(8) }
                setBackgroundResource(R.drawable.bg_chip)
                setPadding(dp(14), dp(8), dp(14), dp(8))
                gravity = android.view.Gravity.CENTER
                setText(text)
                setTextColor(teal)
                textSize = 13f
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    labelEdit.setText(text)
                    labelEdit.setSelection(text.length)
                    labelEdit.requestFocus()
                }
            }
            chipContainer.addView(chip)
        }

        val vibrateSwitch = view.findViewById<SwitchCompat>(R.id.switch_alarm_vibrate)
        vibrateSwitch.isChecked = existing?.vibrate ?: true

        view.findViewById<TextView>(R.id.tv_alarm_dialog_title).text =
            if (existing == null) "添加闹钟" else "编辑闹钟"

        val dialog = AlertDialog.Builder(this, R.style.Theme_GhostLocation_Dialog)
            .setView(view)
            .create()

        view.findViewById<TextView>(R.id.btn_alarm_cancel).setOnClickListener { dialog.dismiss() }
        view.findViewById<TextView>(R.id.btn_alarm_save).setOnClickListener {
            val hour = picker.hour
            val minute = picker.minute
            val repeat = mutableSetOf<Int>()
            dayButtons.forEachIndexed { i, btn ->
                if (btn.isChecked) repeat.add(dayValues[i])
            }
            val label = labelEdit.text.toString().trim().ifBlank { "闹钟提醒" }
            val vibrate = vibrateSwitch.isChecked

            if (existing == null) {
                val alarm = AlarmStore.insert(
                    this, Alarm(0, hour, minute, repeat, true, label, vibrate)
                )
                SystemAlarmBridge.setAlarm(this, alarm)
                Toast.makeText(this, "闹钟已添加并同步到系统时钟", Toast.LENGTH_SHORT).show()
            } else {
                val alarm = existing.copy(
                    hour = hour, minute = minute,
                    repeatDays = repeat, label = label, vibrate = vibrate
                )
                AlarmStore.update(this, alarm)
                if (alarm.enabled) {
                    SystemAlarmBridge.setAlarm(this, alarm)
                } else {
                    SystemAlarmBridge.dismissAlarm(this, alarm)
                }
                Toast.makeText(this, "已同步到系统时钟（改过时间请到系统时钟删旧闹钟）", Toast.LENGTH_LONG).show()
            }
            dialog.dismiss()
            refreshList()
        }

        dialog.show()
        // 编辑对话框左右加宽，接近屏幕宽度，避免显得过窄小家子气
        dialog.window?.setLayout(
            (resources.displayMetrics.widthPixels * 0.92).toInt(),
            WindowManager.LayoutParams.WRAP_CONTENT
        )
    }

    /** 下次触发时间（纯计算，不依赖自建排程记录）：repeatDays 为空表示仅一次 */
    private fun nextTriggerAt(hour: Int, minute: Int, repeatDays: Set<Int>): Long {
        val nowMs = System.currentTimeMillis()
        val next = java.util.Calendar.getInstance().apply {
            set(java.util.Calendar.HOUR_OF_DAY, hour)
            set(java.util.Calendar.MINUTE, minute)
            set(java.util.Calendar.SECOND, 0)
            set(java.util.Calendar.MILLISECOND, 0)
        }
        if (repeatDays.isEmpty()) {
            if (next.timeInMillis <= nowMs) {
                next.add(java.util.Calendar.DAY_OF_YEAR, 1)
            }
            return next.timeInMillis
        }
        // 重复闹钟：向后找最近的匹配星期（最多查 8 天覆盖整周）
        var guard = 0
        while (guard < 8) {
            if (next.timeInMillis > nowMs &&
                repeatDays.contains(next.get(java.util.Calendar.DAY_OF_WEEK))
            ) {
                return next.timeInMillis
            }
            next.add(java.util.Calendar.DAY_OF_YEAR, 1)
            guard++
        }
        return next.timeInMillis
    }

    /** 下次触发的绝对时间与倒计时 */
    private fun nextTriggerText(alarm: Alarm): String {
        val at = nextTriggerAt(alarm.hour, alarm.minute, alarm.repeatDays)
        val diff = at - System.currentTimeMillis()
        if (diff <= 0) return "即将触发"

        val target = java.util.Calendar.getInstance().apply { timeInMillis = at }
        val dayText = when (dayOffset(at)) {
            0L -> "今天"
            1L -> "明天"
            2L -> "后天"
            else -> String.format(
                "%d月%d日",
                target.get(java.util.Calendar.MONTH) + 1,
                target.get(java.util.Calendar.DAY_OF_MONTH)
            )
        }
        val hours = diff / 3_600_000
        val minutes = (diff % 3_600_000) / 60_000
        val remain = when {
            hours > 0 -> "还有 $hours 小时 $minutes 分"
            minutes > 0 -> "还有 $minutes 分"
            else -> "不到 1 分钟"
        }
        return "下次 $dayText ${String.format(
            "%02d:%02d",
            target.get(java.util.Calendar.HOUR_OF_DAY),
            target.get(java.util.Calendar.MINUTE)
        )}　·　$remain"
    }

    /** 目标时间戳与今天相隔几个自然日 */
    private fun dayOffset(at: Long): Long {
        fun startOfDay(ms: Long): Long = java.util.Calendar.getInstance().apply {
            timeInMillis = ms
            set(java.util.Calendar.HOUR_OF_DAY, 0)
            set(java.util.Calendar.MINUTE, 0)
            set(java.util.Calendar.SECOND, 0)
            set(java.util.Calendar.MILLISECOND, 0)
        }.timeInMillis
        return (startOfDay(at) - startOfDay(System.currentTimeMillis())) / 86_400_000L
    }
}
