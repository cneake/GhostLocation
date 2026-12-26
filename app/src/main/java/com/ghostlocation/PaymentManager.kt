package com.ghostlocation

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * 付费状态管理 —— 登录用户付费查询（免费/付费两态，按月 30 天）
 *
 * 依赖 UserManager 登录态：用 WordPress 登录后的 user_id 关联后端
 * wechat_pay.php 的 check_paid / paid_users.json，从而驱动「付费用户橘红色调」。
 */
object PaymentManager {
    private const val API_BASE = "https://agent.eake.cn/wp-content/wechat_pay.php"
    private const val PREFS = "payment_prefs"

    /**
     * 当前登录用户的「付费账户标识」（字符串）。
     * 统一用 WordPress 用户名（如 "bbbbb"）作为付费记录 key，
     * 与 wechat_pay.php 的 check_paid/confirm_paid/notify 写入 paid_users.json 的 key 保持一致。
     * 注意：不能用数字 userId（WordPress 自增 id），否则与用户名 key 错配查不到记录。
     */
    fun getUserId(context: Context): String? {
        if (!UserManager.isLoggedIn()) return null
        val info = UserManager.getUserInfo() ?: return null
        val u = info.username
        return if (u.isBlank()) null else u
    }

    /** 当前账户 key（本地缓存按用户隔离，避免同设备切换账号串台误判付费态） */
    private fun userKey(context: Context): String = getUserId(context) ?: "guest"

    /** 本地缓存：当前用户是否已付费（未过期） */
    fun isPaidLocal(context: Context): Boolean {
        val key = userKey(context)
        val p = prefs(context)
        val expire = p.getString("expire_$key", null) ?: return false
        if (System.currentTimeMillis() > parseTime(expire)) return false
        return p.getBoolean("paid_$key", false)
    }

    /** 本地缓存：当前用户剩余天数 */
    fun getDaysLeftLocal(context: Context): Int {
        val key = userKey(context)
        val expire = prefs(context).getString("expire_$key", null) ?: return 0
        val left = (parseTime(expire) - System.currentTimeMillis()) / 86400000L
        return if (left > 0) left.toInt() else 0
    }

    /**
     * 联网查询当前登录用户付费状态，更新本地缓存。
     * 未登录直接返回本地缓存。
     * 注意：服务端 paid_users.json 由微信异步回调写入；若回调未触达（如测试环境），
     * 此处不再把「本地已确认的付费态」降级为免费，避免误判。
     */
    suspend fun checkPaid(context: Context): Boolean {
        val uid = getUserId(context) ?: return isPaidLocal(context)
        return withContext(Dispatchers.IO) {
            try {
                val url = URL("$API_BASE?action=check_paid&user_id=${URLEncoder.encode(uid, "UTF-8")}")
                val conn = url.openConnection() as HttpURLConnection
                conn.connectTimeout = 10000
                conn.readTimeout = 10000
                val text = conn.inputStream.bufferedReader().readText()
                val json = JSONObject(text)
                if (json.optBoolean("success")) {
                    val paid = json.optBoolean("paid")
                    val expire = json.optString("expire_time").takeIf { it != "null" && it.isNotBlank() }
                    val days = json.optInt("days_left", 0)
                    if (paid) {
                        // 服务端确认已付费：以服务端 expire 为准（按用户隔离写缓存）
                        prefs(context).edit().apply {
                            putBoolean("paid_$uid", true)
                            if (expire != null) putString("expire_$uid", expire)
                            putInt("days_$uid", days)
                            putLong("last_check_$uid", System.currentTimeMillis())
                        }.apply()
                        expire == null || System.currentTimeMillis() <= parseTime(expire)
                    } else {
                        // 服务端未标记（如微信异步回调未触达 paid_users.json）：保留本地已确认的付费态
                        isPaidLocal(context)
                    }
                } else isPaidLocal(context)
            } catch (e: Exception) {
                // 网络失败：兜底用本地缓存
                isPaidLocal(context)
            }
        }
    }

    /**
     * 微信轮询确认支付 SUCCESS 后，本地乐观落库付费态。
     * 不依赖服务端异步回调是否触达，保证支付成功后会员态立即生效且可持久。
     * @param days 开通天数（产品配置：月付30 / 年付365 / 测试30）
     */
    fun markPaidLocal(context: Context, days: Int) {
        val key = userKey(context)
        val expire = System.currentTimeMillis() + days * 86400000L
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())
        prefs(context).edit().apply {
            putBoolean("paid_$key", true)
            putString("expire_$key", fmt.format(java.util.Date(expire)))
            putLong("last_check_$key", System.currentTimeMillis())
        }.commit()
    }

    /** 支付成功后主动刷新（PayActivity 轮询到 SUCCESS 时调用） */
    suspend fun refreshAfterPayment(context: Context): Boolean = checkPaid(context)

    /** 记住最近一笔订单号（用于支付成功/手动激活时回写服务端） */
    fun saveLastOrderNo(context: Context, outTradeNo: String) {
        prefs(context).edit().putString("last_out_trade_no", outTradeNo).apply()
    }

    fun getLastOrderNo(context: Context): String? {
        val s = prefs(context).getString("last_out_trade_no", null)
        return if (s.isNullOrBlank()) null else s
    }

    /**
     * 支付成功后主动把付费态回写服务端（不依赖微信异步回调是否触达）。
     * 服务端 confirm_paid 会先向微信核实该订单确为 SUCCESS，再写入 paid_users.json。
     * 成功则返回 true 并刷新本地缓存；失败（如服务端未部署该接口）返回 false，
     * 由调用方保留本地 markPaidLocal 的结果兜底。
     */
    suspend fun confirmPaid(context: Context, outTradeNo: String, productId: String = "monthly"): Boolean {
        val uid = getUserId(context) ?: return false
        return withContext(Dispatchers.IO) {
            try {
                val url = URL(
                    "$API_BASE?action=confirm_paid&user_id=${URLEncoder.encode(uid, "UTF-8")}" +
                            "&out_trade_no=${URLEncoder.encode(outTradeNo, "UTF-8")}" +
                            "&product_id=${URLEncoder.encode(productId, "UTF-8")}"
                )
                val conn = url.openConnection() as HttpURLConnection
                conn.connectTimeout = 10000
                conn.readTimeout = 10000
                val text = conn.inputStream.bufferedReader().readText()
                val json = JSONObject(text)
                if (json.optBoolean("success") && json.optBoolean("paid")) {
                    val expire = json.optString("expire_time").takeIf { it != "null" && it.isNotBlank() }
                    val days = json.optInt("days_left", 0)
                    prefs(context).edit().apply {
                        putBoolean("paid_$uid", true)
                        if (expire != null) putString("expire_$uid", expire)
                        putInt("days_$uid", days)
                        putLong("last_check_$uid", System.currentTimeMillis())
                    }.apply()
                    true
                } else false
            } catch (e: Exception) {
                false
            }
        }
    }

    /** 退出登录时清缓存，避免残留付费态 */
    fun clearCache(context: Context) {
        prefs(context).edit().clear().apply()
    }

    private fun prefs(context: Context): SharedPreferences =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun parseTime(s: String): Long {
        return try {
            SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).parse(s)?.time ?: 0
        } catch (e: Exception) { 0 }
    }
}
