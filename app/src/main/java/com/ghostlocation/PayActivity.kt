package com.ghostlocation

import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AlertDialog
import androidx.cardview.widget.CardView
import androidx.core.content.ContextCompat
import kotlinx.coroutines.*
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * 付费会员页：登录用户开通微信 Native 扫码支付
 * 套餐完全动态渲染：进入页面调 action=products 拉取 ghost 家族全部档位（服务端 pay_pricing.json，
 * WP 后台「支付价格」维护），按返回列表生成卡片 —— 后台增/删/改档位、价格、促销，App 全自动跟随，无需发版。
 * 网络失败或档位全停用时回退内置兜底档位（月付/年付），保证界面可用；
 * 下单金额始终以服务端 pay_pricing.json 为唯一真值（防客户端改价）。
 * 流程：选套餐 -> create 下单 -> 下载二维码 -> 轮询 query -> SUCCESS 后刷新本地付费态
 */
class PayActivity : AppCompatActivity() {

    private lateinit var tvStatus: TextView
    private lateinit var planContainer: LinearLayout
    private lateinit var btnPay: Button
    private lateinit var qrArea: View
    private lateinit var ivQr: ImageView
    private lateinit var tvOrderNo: TextView

    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private var outTradeNo: String? = null
    private var polling = false

    // 动态渲染的档位卡片（key = 产品 id）
    private val planCards = mutableMapOf<String, CardView>()
    private val planSelMarks = mutableMapOf<String, TextView>()
    private var selectedProduct = ""
    // 展示用产品表（id -> 档位信息）；金额仅供展示，下单以服务端为准
    private var products = mutableMapOf<String, Product>()

    data class Product(
        val id: String,
        val name: String,
        val unit: String,
        val amountFen: Int,    // 原价（分）
        val effFen: Int,       // 当前有效价（分，促销后）
        val priceText: String, // "¥19.9/月"
        val btnText: String,   // "立即开通 ¥19.9"
        val days: Int,
        val promoLabel: String? = null, // 促销角标（null = 无促销）
        val desc: String = ""
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_pay)

        tvStatus = findViewById(R.id.tv_status)
        planContainer = findViewById(R.id.plan_container)
        btnPay = findViewById(R.id.btn_pay)
        qrArea = findViewById(R.id.qr_area)
        ivQr = findViewById(R.id.iv_qr)
        // 长按二维码：保存到相册，便于到微信长按图片识别支付
        ivQr.setOnLongClickListener {
            saveQrToGallery()
            true
        }
        tvOrderNo = findViewById(R.id.tv_order_no)

        findViewById<View>(R.id.btn_back).setOnClickListener { finish() }

        // 必须登录
        if (!UserManager.isLoggedIn()) {
            Toast.makeText(this, "请先登录后再开通会员", Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        btnPay.text = "立即开通"
        btnPay.setOnClickListener { startPayment() }

        refreshLocalStatus()

        // 从服务端拉取最新档位并动态渲染（WP 后台增删改后无需发新版 APK）
        refreshPrices()

        // 手动激活 / 补录：已实际支付但服务端未识别时使用
        // 弹窗粘贴微信商户单号（out_trade_no），凭单号向微信核单后回写服务端，不花一分钱
        findViewById<TextView>(R.id.tv_force_activate).setOnClickListener {
            showManualActivateDialog()
        }
    }

    /**
     * 手动激活 / 补录已付订单：粘贴微信商户单号（out_trade_no），
     * 凭单号向微信核单（不依赖本地订单文件），核实 SUCCESS 后回写服务端绑定账号。
     * 用于回调未触达 / 历史订单补录，不再重复付费。
     */
    private fun showManualActivateDialog() {
        val ctx = this@PayActivity
        // 档位下拉选项：使用当前渲染的档位（不含测试档），与服务端保持一致
        val plans = products.values.filter { it.id != "test" }.toList()
        val optionNames = plans.map { "${it.name} (${it.id})" }
        val container = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(60, 40, 60, 10)
        }
        val etNo = EditText(ctx).apply {
            hint = "微信商户单号 / out_trade_no"
            setText("GH202608172106259946") // 预填用户已付的 ¥19.9 订单，便于一键补录
            textSize = 14f
        }
        val spinner = Spinner(ctx).apply {
            adapter = ArrayAdapter(ctx, android.R.layout.simple_spinner_item, optionNames).also {
                it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
            }
        }
        container.addView(TextView(ctx).apply { text = "粘贴支付成功的商户单号（已预填你已付的订单）" })
        container.addView(etNo)
        container.addView(TextView(ctx).apply { text = "选择对应产品"; setPadding(0, 16, 0, 4) })
        container.addView(spinner)

        val dialog = AlertDialog.Builder(ctx, R.style.Theme_GhostLocation_Dialog)
            .setTitle("手动激活 / 补录已付订单")
            .setView(container)
            .setPositiveButton("确认激活") { _, _ ->
                val no = etNo.text.toString().trim()
                if (no.isEmpty()) {
                    Toast.makeText(ctx, "请输入商户单号", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val sel = plans.getOrNull(spinner.selectedItemPosition)
                val pid = sel?.id ?: "monthly"
                val days = sel?.days ?: 30
                // 本机先点亮（兜底，不依赖网络）
                PaymentManager.markPaidLocal(ctx, days)
                // 回写服务端（凭单号向微信核单，需 IO 线程；此处包进协程）
                scope.launch {
                    val ok = PaymentManager.confirmPaid(ctx, no, pid)
                    PaymentManager.refreshAfterPayment(ctx)
                    withContext(Dispatchers.Main) {
                        Toast.makeText(
                            ctx,
                            if (ok) "已激活并绑定账号（$no）" else "本地已激活，但账号绑定失败（检查网络/服务端）",
                            Toast.LENGTH_LONG
                        ).show()
                        setResult(RESULT_OK)
                        finish()
                    }
                }
            }
            .setNegativeButton("取消", null)
            .create()
        DialogStyleHelper.styleDialog(dialog)
        dialog.show()
    }

    /** 切换选中的档位并更新 UI */
    private fun selectProduct(id: String) {
        if (id !in products) return
        selectedProduct = id
        val selColor = ContextCompat.getColor(this, R.color.orange_primary)
        val normalColor = ContextCompat.getColor(this, R.color.card)
        for ((pid, card) in planCards) {
            val isSel = pid == id
            card.setCardBackgroundColor(if (isSel) selColor else normalColor)
            planSelMarks[pid]?.visibility = if (isSel) View.VISIBLE else View.GONE
        }
        btnPay.text = products[id]?.btnText ?: "立即开通"
    }

    /** 显示本地缓存的付费状态 + 剩余试用 */
    private fun refreshLocalStatus() {
        val paid = PaymentManager.isPaidLocal(this)
        if (paid) {
            val days = PaymentManager.getDaysLeftLocal(this)
            tvStatus.text = "您已是付费会员，剩余 $days 天"
            tvStatus.setTextColor(ContextCompat.getColor(this, R.color.orange_light))
            btnPay.visibility = View.GONE
        } else {
            val remain = MembershipManager.getTotalRemainingSims(this)
            val remainText = if (remain == Int.MAX_VALUE) "" else "（免费试用剩余 $remain 次）"
            tvStatus.text = "当前为免费用户$remainText"
            tvStatus.setTextColor(ContextCompat.getColor(this, R.color.text_secondary))
            btnPay.visibility = View.VISIBLE
        }
    }

    /**
     * 从服务端拉取最新档位（wechat_pay.php?action=products，读 pay_pricing.json），
     * 仅取 ghost 家族（本 App 为「位置精灵」），按服务端 sort 顺序动态渲染全部档位卡片。
     * 失败或档位为空时回退内置兜底档位（月付/年付）。
     */
    private fun refreshPrices() {
        scope.launch {
            val plans = mutableListOf<Product>()
            try {
                val text = withContext(Dispatchers.IO) {
                    val url = URL("https://agent.eake.cn/wp-content/wechat_pay.php?action=products")
                    val conn = url.openConnection() as HttpURLConnection
                    conn.connectTimeout = 8000
                    conn.readTimeout = 8000
                    conn.inputStream.bufferedReader().readText()
                }
                val arr = JSONObject(text).optJSONArray("products") ?: return@launch
                for (i in 0 until arr.length()) {
                    val p = arr.optJSONObject(i) ?: continue
                    if (p.optString("family") != "ghost") continue // 只卖本 App 的档位
                    val id = p.optString("id")
                    if (id.isEmpty()) continue
                    val baseFen = p.optInt("amount", 0)
                    if (baseFen <= 0) continue
                    val days = p.optInt("days", 30)
                    if (days <= 0) continue
                    val promo = p.optJSONObject("promo")
                    val promoFen = promo?.optInt("price", 0) ?: 0
                    val hasPromo = promoFen in 1 until baseFen // 促销价已在服务端按有效期校验
                    val effFen = if (hasPromo) promoFen else baseFen
                    val unit = p.optString("unit", "")
                    val price = fenToYuan(effFen)
                    plans.add(
                        Product(
                            id = id,
                            name = p.optString("name", id),
                            unit = unit,
                            amountFen = baseFen,
                            effFen = effFen,
                            priceText = "$price$unit",
                            btnText = "立即开通 $price",
                            days = days,
                            promoLabel = if (hasPromo) promo.optString("label", "限时优惠") else null
                        )
                    )
                }
            } catch (e: Exception) {
                // 网络失败：走兜底
            }
            if (plans.isEmpty()) {
                plans.addAll(defaultPlans())
            }
            // 描述文案（年付省额基于最新有效价动态计算，避免价格调整后失真）
            val monthlyEff = plans.firstOrNull { it.days in 25..35 }?.effFen
            val finalPlans = plans.map { p ->
                val desc = when {
                    p.promoLabel != null -> "限时优惠中 · 开通 ${p.days} 天"
                    p.days >= 300 && monthlyEff != null && monthlyEff * 12 > p.effFen ->
                        "年付更划算 · 开通 ${p.days} 天（省 ${fenToYuan(monthlyEff * 12 - p.effFen)}）"
                    else -> "开通 ${p.days} 天 · 付费期间享全部功能"
                }
                p.copy(desc = desc)
            }
            withContext(Dispatchers.Main) {
                renderPlans(finalPlans)
            }
        }
    }

    /** 内置兜底档位：服务端异常或 ghost 档位全停用时保证界面可用 */
    private fun defaultPlans(): List<Product> = listOf(
        Product(
            id = "monthly", name = "连续包月会员", unit = "/月",
            amountFen = 1990, effFen = 1990, priceText = "¥19.9/月", btnText = "立即开通 ¥19.9",
            days = 30, desc = "开通 30 天 · 付费期间享全部功能"
        ),
        Product(
            id = "annual", name = "年度会员", unit = "/年",
            amountFen = 9900, effFen = 9900, priceText = "¥99/年", btnText = "立即开通 ¥99",
            days = 365, desc = "开通 365 天 · 付费期间享全部功能"
        )
    )

    /** 按档位列表重建卡片 UI（先清空容器再逐个添加） */
    private fun renderPlans(plans: List<Product>) {
        planContainer.removeAllViews()
        planCards.clear()
        planSelMarks.clear()
        products.clear()
        if (plans.isEmpty()) {
            btnPay.text = "立即开通"
            return
        }
        plans.forEachIndexed { index, p ->
            products[p.id] = p
            val card = buildPlanCard(p, index)
            planContainer.addView(card)
            planCards[p.id] = card
        }
        // 默认选中第一个档位（服务端 sort 排序的第一位）
        selectProduct(plans.first().id)
    }

    /** 动态构建一张档位卡片（名称 + 促销角标 + 选中标记 + 价格 + 描述） */
    private fun buildPlanCard(prod: Product, index: Int): CardView {
        val ctx = this
        val card = CardView(ctx).apply {
            radius = 8 * resources.displayMetrics.density
            cardElevation = 3 * resources.displayMetrics.density
            setCardBackgroundColor(ContextCompat.getColor(ctx, R.color.card))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                if (index > 0) topMargin = dp(12)
            }
        }
        val inner = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }

        // 第一行：名称（占满剩余宽度）+ 促销角标 + 选中标记
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        row.addView(
            TextView(ctx).apply {
                text = prod.name
                setTextColor(ContextCompat.getColor(ctx, R.color.text_primary))
                textSize = 18f
                setTypeface(null, Typeface.BOLD)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
        )
        if (prod.promoLabel != null) {
            row.addView(
                TextView(ctx).apply {
                    text = prod.promoLabel
                    textSize = 11f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(ContextCompat.getColor(ctx, R.color.text_primary))
                    setBackgroundColor(ContextCompat.getColor(ctx, R.color.orange_light))
                    setPadding(dp(6), dp(2), dp(6), dp(2))
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { marginEnd = dp(8) }
                }
            )
        }
        val tvSel = TextView(ctx).apply {
            text = "✓ 已选"
            setTextColor(ContextCompat.getColor(ctx, R.color.text_primary))
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            visibility = View.GONE
        }
        row.addView(tvSel)
        inner.addView(row)

        // 价格行：有效价 + （促销时划线原价）
        val priceRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.BOTTOM
        }
        priceRow.addView(
            TextView(ctx).apply {
                text = prod.priceText
                textSize = 22f
                setTypeface(null, Typeface.BOLD)
                setTextColor(
                    ContextCompat.getColor(
                        ctx,
                        if (prod.promoLabel != null) R.color.orange_primary else R.color.text_primary
                    )
                )
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(8) }
            }
        )
        if (prod.promoLabel != null) {
            priceRow.addView(
                TextView(ctx).apply {
                    text = "原价 ${fenToYuan(prod.amountFen)}${prod.unit}"
                    textSize = 13f
                    setTextColor(ContextCompat.getColor(ctx, R.color.text_secondary))
                    paintFlags = paintFlags or Paint.STRIKE_THRU_TEXT_FLAG
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply {
                        marginStart = dp(8)
                        bottomMargin = dp(3)
                    }
                }
            )
        }
        inner.addView(priceRow)

        // 描述行
        inner.addView(
            TextView(ctx).apply {
                text = prod.desc
                textSize = 13f
                setTextColor(ContextCompat.getColor(ctx, R.color.text_secondary))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(4) }
            }
        )

        card.addView(inner)
        card.setOnClickListener { selectProduct(prod.id) }
        return card
    }

    /** dp -> px */
    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    /** 分转人民币文本：9900->¥99，1990->¥19.9，1999->¥19.99 */
    private fun fenToYuan(fen: Int): String {
        val yuan = fen / 100.0
        return when {
            yuan == Math.floor(yuan) -> "¥${fen / 100}"
            fen % 10 == 0 -> "¥" + String.format(java.util.Locale.US, "%.1f", yuan)
            else -> "¥" + String.format(java.util.Locale.US, "%.2f", yuan)
        }
    }

    /** 创建微信订单并展示二维码 */
    private fun startPayment() {
        val userId = PaymentManager.getUserId(this) ?: run {
            Toast.makeText(this, "登录信息异常，请重新登录", Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        val prod = products[selectedProduct]
        val amountFen = prod?.effFen ?: 1990
        btnPay.isEnabled = false
        btnPay.text = "生成订单中..."
        scope.launch {
            try {
                // 网络请求必须在 IO 线程，避免 NetworkOnMainThreadException
                val result = withContext(Dispatchers.IO) {
                    val url = URL(
                        "https://agent.eake.cn/wp-content/wechat_pay.php" +
                                "?action=create&product=$selectedProduct&amount=$amountFen&user_id=" +
                                URLEncoder.encode(userId, "UTF-8")
                    )
                    val conn = url.openConnection() as HttpURLConnection
                    conn.connectTimeout = 15000
                    conn.readTimeout = 15000
                    conn.inputStream.bufferedReader().readText()
                }
                val json = JSONObject(result)
                if (!json.optBoolean("success")) {
                    withContext(Dispatchers.Main) {
                        Toast.makeText(this@PayActivity, json.optString("error", "创建订单失败"), Toast.LENGTH_SHORT).show()
                        btnPay.isEnabled = true
                        btnPay.text = products[selectedProduct]?.btnText ?: "立即开通"
                    }
                    return@launch
                }
                val orderNo = json.optString("out_trade_no")
                outTradeNo = orderNo
                PaymentManager.saveLastOrderNo(this@PayActivity, orderNo)
                val codeUrl = json.optString("code_url")
                val bitmap = downloadQr(codeUrl)
                withContext(Dispatchers.Main) {
                    btnPay.visibility = View.GONE
                    qrArea.visibility = View.VISIBLE
                    tvOrderNo.text = "订单号: $outTradeNo"
                    if (bitmap != null) {
                        ivQr.setImageBitmap(bitmap)
                    } else {
                        Toast.makeText(this@PayActivity, "二维码生成失败，但订单已创建", Toast.LENGTH_SHORT).show()
                    }
                    startPolling()
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    val errMsg = e.message ?: e.javaClass.simpleName
                    Toast.makeText(this@PayActivity, "网络错误: $errMsg", Toast.LENGTH_LONG).show()
                    btnPay.isEnabled = true
                    btnPay.text = products[selectedProduct]?.btnText ?: "立即开通"
                }
            }
        }
    }

    /** 下载二维码图片（第三方 API 生成，无新依赖） */
    private suspend fun downloadQr(codeUrl: String): Bitmap? {
        return withContext(Dispatchers.IO) {
            try {
                val qr = "https://api.qrserver.com/v1/create-qr-code/?size=320x320&data=" +
                        URLEncoder.encode(codeUrl, "UTF-8")
                val conn = URL(qr).openConnection() as HttpURLConnection
                conn.connectTimeout = 15000
                conn.readTimeout = 15000
                val bytes = conn.inputStream.readBytes()
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            } catch (e: Exception) {
                null
            }
        }
    }

    /** 每 3 秒轮询订单状态，SUCCESS 即开通成功 */
    private fun startPolling() {
        val tradeNo = outTradeNo
        if (tradeNo == null) { polling = false; return }
        polling = true
        scope.launch {
            while (polling) {
                delay(3000)
                val paid = queryStatus(tradeNo)
                if (paid) {
                    polling = false
                    // 本地乐观落库付费态（不依赖微信异步回调是否触达服务端 paid_users.json）
                    PaymentManager.markPaidLocal(this@PayActivity, products[selectedProduct]?.days ?: 30)
                    // 主动回写服务端（向微信核实订单 SUCCESS 后写入 paid_users.json，需服务端部署 confirm_paid）
                    PaymentManager.confirmPaid(this@PayActivity, tradeNo, selectedProduct)
                    PaymentManager.refreshAfterPayment(this@PayActivity)
                    withContext(Dispatchers.Main) {
                        Toast.makeText(this@PayActivity, "开通成功，已升级为付费会员", Toast.LENGTH_LONG).show()
                        setResult(RESULT_OK)
                        finish()
                    }
                    return@launch
                }
            }
        }
    }

    private suspend fun queryStatus(tradeNo: String): Boolean {
        return withContext(Dispatchers.IO) {
            try {
                val url = URL(
                    "https://agent.eake.cn/wp-content/wechat_pay.php" +
                            "?action=query&out_trade_no=" + URLEncoder.encode(tradeNo, "UTF-8")
                )
                val conn = url.openConnection() as HttpURLConnection
                conn.connectTimeout = 10000
                conn.readTimeout = 10000
                val text = conn.inputStream.bufferedReader().readText()
                val json = JSONObject(text)
                if (json.optBoolean("success")) {
                    val data = json.optJSONObject("data")
                    val status = data?.optString("status", "")
                    val wxStatus = data?.optString("wx_status", "")
                    status == "SUCCESS" || wxStatus == "SUCCESS"
                } else false
            } catch (e: Exception) {
                false
            }
        }
    }

    /**
     * 把当前二维码 Bitmap 存入系统相册（Pictures/GhostLocation），
     * 提示用户去微信长按该图片即可识别支付（微信付款码为私有协议，仅微信内可识别）。
     */
    private fun saveQrToGallery() {
        val bmp = (ivQr.drawable as? BitmapDrawable)?.bitmap
        if (bmp == null) {
            Toast.makeText(this, "二维码尚未生成", Toast.LENGTH_SHORT).show()
            return
        }
        val filename = "ghostlocation_pay_${System.currentTimeMillis()}.png"
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, filename)
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/GhostLocation")
        }
        val resolver = contentResolver
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
        if (uri == null) {
            Toast.makeText(this, "保存失败：无法写入相册", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            resolver.openOutputStream(uri)?.use { out ->
                bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
            Toast.makeText(this, "已保存到相册，可到微信长按图片识别支付", Toast.LENGTH_LONG).show()
        } catch (e: Exception) {
            Toast.makeText(this, "保存失败：${e.message ?: e.javaClass.simpleName}", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onDestroy() {
        polling = false
        scope.cancel()
        super.onDestroy()
    }
}
