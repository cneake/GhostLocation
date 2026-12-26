package com.ghostlocation

import android.animation.ValueAnimator
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.PointF
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 悬浮摇杆服务
 *
 * UI:
 *  - 摇杆圆盘：4 方向三角 (N=红、E/W=空心、S=白实心) + 中心旋钮 + 推力连线
 *  - 底部设置面板：方向基准、速度档、摇杆锁定、步频模拟、模拟开关、关闭摇杆
 *
 * 功能：
 *  - 拖动摇杆：按偏移距离算移动速度 (中心 0, 最远 1.0 m/s)
 *  - 速度档：步行 1.0 / 快走 1.5 / 跑步 3.0 / 开车 10.0 / 飞机 30.0 (m/s)
 *  - 方向基准：相对于正北（地图方向） / 相对于设备（陀螺仪）
 *  - 摇杆锁定：松开手指后保持方向
 *  - 步频模拟：以 ~1Hz 节奏推送（模拟步行）
 *  - 模拟开关：启停 MockLocationService
 */
class JoystickService : Service() {

    private lateinit var windowManager: WindowManager
    private lateinit var floatingView: View

    private val handler = Handler(Looper.getMainLooper())

    // 当前目标位置
    private var currentLat = 0.0
    private var currentLng = 0.0

    // 摇杆参数
    private val baseRadiusDp = 90       // 底座半径
    private val knobRadiusDp = 22       // 旋钮半径
    private var baseRadiusPx = 0
    private var knobRadiusPx = 0
    private var centerX = 0f
    private var centerY = 0f
    private var knobX = 0f              // 旋钮偏移
    private var knobY = 0f

    // 设置
    private var directionBase = "north" // north / device
    private var speedPreset = 1.0f      // 当前速度档 m/s
    private var joystickLocked = false  // 松手后保持方向
    private var stepFrequency = false   // 步频模拟 (~1Hz)
    private var simulating = false      // 模拟开关
    private var isJoystickActive = false

    // 推力方向（用于"摇杆锁定"模式）
    private var lockedAngle = 0.0       // 弧度
    private var lockedStrength = 0.0    // 0..1

    private var settingsPanel: View? = null
    private var tvCoords: TextView? = null
    private var swSimulateRef: Switch? = null

    private val moveRunnable = object : Runnable {
        override fun run() {
            val moving = isJoystickActive ||
                    (joystickLocked && lockedStrength > 0) ||
                    simulating
            val ddx = (knobX - centerX).toDouble()
            val ddy = (knobY - centerY).toDouble()
            val knobOff = sqrt(ddx * ddx + ddy * ddy) > dp(8)
            if (moving && knobOff) {
                updateLocation()
            }
            handler.postDelayed(this, 100)
        }
    }

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        loadCurrentLocation()
        createFloatingView()
        loadSettings()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacks(moveRunnable)
        // 停止模拟
        stopMockService()
        if (::floatingView.isInitialized) {
            try { windowManager.removeView(floatingView) } catch (e: Exception) {}
        }
    }

    private fun dp(dp: Int): Int = (dp * resources.displayMetrics.density).toInt()
    private fun dpF(dp: Float): Float = dp * resources.displayMetrics.density

    private fun loadCurrentLocation() {
        val prefs = getSharedPreferences("location_config", Context.MODE_PRIVATE)
        currentLat = prefs.getFloat("lat", 0f).toDouble()
        currentLng = prefs.getFloat("lng", 0f).toDouble()
        if (currentLat == 0.0 && currentLng == 0.0) {
            val loc = LocationStorage.getCurrentLocation(this)
            if (loc != null) {
                currentLat = loc.latitude
                currentLng = loc.longitude
            }
        }
    }

    private fun createFloatingView() {
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            else
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.END
            x = dp(16)
            y = dp(40)
        }

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(8), 0, dp(8))
        }

        // 摇杆圆盘
        val joystick = JoystickView(this)
        joystick.layoutParams = FrameLayout.LayoutParams(
            dp(baseRadiusDp * 2 + 16), dp(baseRadiusDp * 2 + 16)
        )
        container.addView(joystick)

        // 底部设置面板
        settingsPanel = createSettingsPanel()
        container.addView(settingsPanel)

        floatingView = container
        windowManager.addView(floatingView, params)
        Toast.makeText(this, "摇杆窗口可拖动到任意位置", Toast.LENGTH_SHORT).show()

        // 仅顶部把手可拖动整个窗口，面板控件正常响应点击
        settingsPanel?.findViewById<View>(R.id.drag_handle)?.setOnTouchListener { _, event ->
            handleContainerTouch(event, params)
            true
        }

        // 启动推位置循环
        handler.post(moveRunnable)
    }

    /**
     * 自绘摇杆：底座圆 + 4 方向三角 + 中心旋钮 + 推力连线
     */
    private inner class JoystickView(context: Context) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val bgColor = Color.parseColor("#CC2A2A2A")     // 半透明深灰
        private val ringColor = Color.parseColor("#80000000")
        private val northColor = Color.parseColor("#FF4466")    // N 红
        private val southColor = Color.WHITE
        private val eastWestColor = Color.parseColor("#AAFFFFFF")
        private val knobColor = Color.WHITE
        private val lineColor = Color.parseColor("#66FFFFFF")

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            centerX = w / 2f
            centerY = h / 2f
            baseRadiusPx = (min(w, h) / 2f - dpF(8f)).toInt()
            knobRadiusPx = dp(knobRadiusDp)
            knobX = centerX
            knobY = centerY
        }

        override fun onDraw(canvas: Canvas) {
            // 底座圆形
            paint.color = bgColor
            canvas.drawCircle(centerX, centerY, baseRadiusPx.toFloat(), paint)

            // 边框
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = dpF(1.5f)
            paint.color = ringColor
            canvas.drawCircle(centerX, centerY, baseRadiusPx.toFloat(), paint)
            paint.style = Paint.Style.FILL

            // 4 方向三角
            val triSize = dpF(12f)
            val triOffset = baseRadiusPx - dpF(28f)
            // N（北）
            drawTriangle(canvas, centerX, centerY - triOffset, triSize, northColor, 0f)
            // E（东）
            drawTriangle(canvas, centerX + triOffset, centerY, triSize, eastWestColor, 90f)
            // S（南）
            drawTriangle(canvas, centerX, centerY + triOffset, triSize, southColor, 180f)
            // W（西）
            drawTriangle(canvas, centerX - triOffset, centerY, triSize, eastWestColor, 270f)

            // 推力连线（仅当旋钮偏离中心时）
            if (knobX != centerX || knobY != centerY) {
                paint.color = lineColor
                paint.strokeWidth = dpF(2f)
                canvas.drawLine(centerX, centerY, knobX, knobY, paint)
            }

            // 中心旋钮
            paint.color = knobColor
            canvas.drawCircle(knobX, knobY, knobRadiusPx.toFloat(), paint)
            // 旋钮边框
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = dpF(1.5f)
            paint.color = Color.parseColor("#33000000")
            canvas.drawCircle(knobX, knobY, knobRadiusPx.toFloat(), paint)
            paint.style = Paint.Style.FILL
        }

        private fun drawTriangle(canvas: Canvas, cx: Float, cy: Float, size: Float, color: Int, rotationDeg: Float) {
            paint.color = color
            val path = android.graphics.Path()
            val angle = Math.toRadians(rotationDeg.toDouble())
            val tipX = cx + sin(angle).toFloat() * size
            val tipY = cy - cos(angle).toFloat() * size
            val leftAngle = angle + Math.toRadians(150.0)
            val rightAngle = angle - Math.toRadians(150.0)
            val leftX = cx + sin(leftAngle).toFloat() * size
            val leftY = cy - cos(leftAngle).toFloat() * size
            val rightX = cx + sin(rightAngle).toFloat() * size
            val rightY = cy - cos(rightAngle).toFloat() * size
            path.moveTo(tipX, tipY)
            path.lineTo(leftX, leftY)
            path.lineTo(rightX, rightY)
            path.close()
            canvas.drawPath(path, paint)
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    val dx = event.x - centerX
                    val dy = event.y - centerY
                    val dist = sqrt(dx * dx + dy * dy)
                    if (dist <= baseRadiusPx + dp(20)) {
                        isJoystickActive = true
                        // 拖动即自动开启模拟（Fake Location 行为）
                        if (!simulating) {
                            simulating = true
                            swSimulateRef?.isChecked = true
                            startMockService()
                        }
                        updateKnob(event.x, event.y)
                        return true
                    }
                }
                MotionEvent.ACTION_MOVE -> {
                    if (isJoystickActive) {
                        updateKnob(event.x, event.y)
                        return true
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (isJoystickActive) {
                        isJoystickActive = false
                        if (joystickLocked) {
                            // 锁定：保持当前位置
                            val dx = knobX - centerX
                            val dy = knobY - centerY
                            lockedAngle = kotlin.math.atan2(dy, dx).toDouble()
                            lockedStrength = min(1.0, sqrt((dx * dx + dy * dy).toDouble()) / baseRadiusPx)
                        } else {
                            resetKnob()
                        }
                        return true
                    }
                }
            }
            return false
        }

        private fun updateKnob(touchX: Float, touchY: Float) {
            val dx = touchX - centerX
            val dy = touchY - centerY
            val dist = sqrt(dx * dx + dy * dy)
            val maxDist = baseRadiusPx.toFloat()
            if (dist <= maxDist) {
                knobX = touchX
                knobY = touchY
            } else {
                // 限制在底座圆内
                val ratio = maxDist / dist
                knobX = centerX + dx * ratio
                knobY = centerY + dy * ratio
            }
            invalidate()
        }
    }

    private fun resetKnob() {
        knobX = centerX
        knobY = centerY
        lockedAngle = 0.0
        lockedStrength = 0.0
        floatingView.invalidate()
    }

    private fun createSettingsPanel(): View {
        val panel = LayoutInflater.from(this).inflate(R.layout.panel_joystick_settings, null)
        panel.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        )

        tvCoords = panel.findViewById(R.id.tv_coords)
        tvCoords?.text = formatCoord(currentLat, currentLng)

        val btnDirection = panel.findViewById<TextView>(R.id.btn_direction)
        val tvSpeed = panel.findViewById<TextView>(R.id.tv_speed_value)
        val seekSpeed = panel.findViewById<SeekBar>(R.id.seek_speed)
        val swLock = panel.findViewById<Switch>(R.id.sw_lock)
        val swStep = panel.findViewById<Switch>(R.id.sw_step)
        val swSimulate = panel.findViewById<Switch>(R.id.sw_simulate)
        val btnClose = panel.findViewById<TextView>(R.id.btn_close_joystick)

        // 方向基准切换
        btnDirection.text = if (directionBase == "north") "相对于正北" else "相对于设备"
        btnDirection.setOnClickListener {
            directionBase = if (directionBase == "north") "device" else "north"
            btnDirection.text = if (directionBase == "north") "相对于正北" else "相对于设备"
            saveSettings()
        }

        // 速度滑动条（0..4 对应 5 档预设）
        seekSpeed.max = 4
        seekSpeed.progress = when (speedPreset) {
            1.0f -> 0
            1.5f -> 1
            3.0f -> 2
            10.0f -> 3
            30.0f -> 4
            else -> 0
        }
        updateSpeedText(tvSpeed, seekSpeed.progress)
        seekSpeed.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                speedPreset = when (progress) {
                    0 -> 1.0f
                    1 -> 1.5f
                    2 -> 3.0f
                    3 -> 10.0f
                    4 -> 30.0f
                    else -> 1.0f
                }
                updateSpeedText(tvSpeed, progress)
                saveSettings()
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        // 摇杆锁定
        swLock.isChecked = joystickLocked
        swLock.setOnCheckedChangeListener { _, isChecked ->
            joystickLocked = isChecked
            if (!isChecked) resetKnob()
            saveSettings()
        }

        // 步频模拟
        swStep.isChecked = stepFrequency
        swStep.setOnCheckedChangeListener { _, isChecked ->
            stepFrequency = isChecked
            saveSettings()
        }

        // 模拟开关
        swSimulate.isChecked = simulating
        swSimulateRef = swSimulate
        swSimulate.setOnCheckedChangeListener { _, isChecked ->
            simulating = isChecked
            if (simulating) startMockService() else stopMockService()
        }

        // 关闭摇杆
        btnClose.setOnClickListener { stopSelf() }

        return panel
    }

    private fun updateSpeedText(tv: TextView, progress: Int) {
        tv.text = when (progress) {
            0 -> "1.0 m/s 步行"
            1 -> "1.5 m/s 快走"
            2 -> "3.0 m/s 跑步"
            3 -> "10.0 m/s 开车"
            4 -> "30.0 m/s 飞机"
            else -> "1.0 m/s"
        }
    }

    private fun handleContainerTouch(event: MotionEvent, params: WindowManager.LayoutParams) {
        // 整个容器拖动（仅在摇杆圆外触发）
        when (event.action) {
            MotionEvent.ACTION_DOWN -> {
                touchStartX = event.rawX
                touchStartY = event.rawY
                paramsStartX = params.x
                paramsStartY = params.y
            }
            MotionEvent.ACTION_MOVE -> {
                // BOTTOM|END 重力：x/y 是距右下边距，拖动方向与坐标增量相反
                params.x = max(0, paramsStartX - (event.rawX - touchStartX).toInt())
                params.y = max(0, paramsStartY - (event.rawY - touchStartY).toInt())
                windowManager.updateViewLayout(floatingView, params)
            }
        }
    }

    private var touchStartX = 0f
    private var touchStartY = 0f
    private var paramsStartX = 0
    private var paramsStartY = 0

    /**
     * 推位置
     * - 摇杆锁定模式：使用 lockedAngle/lockedStrength
     * - 否则使用 knobX/knobY 实时计算
     */
    private fun updateLocation() {
        val angle: Double
        val strength: Double
        if (joystickLocked && lockedStrength > 0) {
            angle = lockedAngle
            strength = lockedStrength
        } else {
            val dx = (knobX - centerX).toDouble()
            val dy = (knobY - centerY).toDouble()
            val dist = sqrt(dx * dx + dy * dy)
            if (dist < dp(8)) return  // 中心死区
            angle = kotlin.math.atan2(dy, dx)
            strength = min(1.0, dist / baseRadiusPx)
        }

        val speed = (speedPreset * strength).toDouble() // m/s
        // 100ms 推一次 → 0.1s 位移
        val deltaMeters = if (stepFrequency) speed * 1.0 else speed * 0.1
        val dLat = (cos(angle) * deltaMeters / 111320.0).toFloat()
        val dLng = (sin(angle) * deltaMeters / (111320.0 * cos(Math.toRadians(currentLat)))).toFloat()

        currentLat += dLat
        currentLng += dLng

        // 写回 prefs（MockLocationService 会推送）
        val prefs = getSharedPreferences("location_config", Context.MODE_PRIVATE)
        prefs.edit()
            .putFloat("lat", currentLat.toFloat())
            .putFloat("lng", currentLng.toFloat())
            .putBoolean("enabled", true)
            .putString("address", "摇杆移动中")
            .apply()

        // 更新坐标显示
        tvCoords?.text = formatCoord(currentLat, currentLng)
    }

    private fun formatCoord(lat: Double, lng: Double): String {
        return if (lat == 0.0 && lng == 0.0) "--"
        else String.format("%.6f, %.6f", lat, lng)
    }

    private fun startMockService() {
        try {
            val intent = Intent(this, MockLocationService::class.java)
            startService(intent)
        } catch (e: Exception) {}
    }

    private fun stopMockService() {
        try {
            stopService(Intent(this, MockLocationService::class.java))
        } catch (e: Exception) {}
    }

    private fun saveSettings() {
        val prefs = getSharedPreferences("joystick_settings", Context.MODE_PRIVATE)
        prefs.edit()
            .putString("direction_base", directionBase)
            .putFloat("speed_preset", speedPreset)
            .putBoolean("locked", joystickLocked)
            .putBoolean("step_freq", stepFrequency)
            .apply()
    }

    private fun loadSettings() {
        val prefs = getSharedPreferences("joystick_settings", Context.MODE_PRIVATE)
        directionBase = prefs.getString("direction_base", "north") ?: "north"
        speedPreset = prefs.getFloat("speed_preset", 1.0f)
        joystickLocked = prefs.getBoolean("locked", false)
        stepFrequency = prefs.getBoolean("step_freq", false)
    }
}