package com.ghostlocation

import android.content.Context
import android.content.SharedPreferences
import android.provider.Settings
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * 用户管理器 - 登录/注册/会员状态
 */
object UserManager {
    
    private const val TAG = "UserManager"
    
    // API 地址（你的 WordPress 站点）
    private const val API_BASE = "https://agent.eake.cn/wp-json/gl-pay/v1"
    
    // 本地存储
    private lateinit var prefs: SharedPreferences
    
    // 会员等级常量
    const val LEVEL_FREE = "free"
    const val LEVEL_BASIC = "basic"
    const val LEVEL_PRO = "pro"
    
    // 产品配置
    val PRODUCTS = mapOf(
        "basic" to Product("专业版", 29, "basic"),
        "pro" to Product("高级版", 99, "pro")
    )
    
    data class Product(val name: String, val price: Int, val id: String)
    
    data class UserInfo(
        val userId: Int,
        val username: String,
        val token: String,
        val isVip: Boolean,
        val memberLevel: String,
        val expireDate: String?,
        val expireDays: Int
    )
    
    /**
     * 初始化
     */
    fun init(context: Context) {
        prefs = context.getSharedPreferences("user_info", Context.MODE_PRIVATE)
    }
    
    /**
     * 获取设备ID（用于识别设备）
     */
    fun getDeviceId(context: Context): String {
        return Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID) ?: "unknown"
    }
    
    /**
     * 检查是否已登录
     */
    fun isLoggedIn(): Boolean {
        return prefs.getInt("user_id", 0) > 0
    }
    
    /**
     * 获取当前用户信息
     */
    fun getUserInfo(): UserInfo? {
        if (!isLoggedIn()) return null
        
        return UserInfo(
            userId = prefs.getInt("user_id", 0),
            username = prefs.getString("username", "") ?: "",
            token = prefs.getString("token", "") ?: "",
            isVip = prefs.getBoolean("is_vip", false),
            memberLevel = prefs.getString("member_level", LEVEL_FREE) ?: LEVEL_FREE,
            expireDate = prefs.getString("expire_date", null),
            expireDays = prefs.getInt("expire_days", 0)
        )
    }
    
    /**
     * 获取会员等级文字
     */
    fun getMemberLevelText(): String {
        val level = prefs.getString("member_level", LEVEL_FREE) ?: LEVEL_FREE
        return when (level) {
            LEVEL_BASIC -> "专业版"
            LEVEL_PRO -> "高级版"
            else -> "免费版"
        }
    }
    
    /**
     * 检查是否为VIP
     */
    fun isVip(): Boolean {
        val isVip = prefs.getBoolean("is_vip", false)
        val expireDate = prefs.getString("expire_date", null)
        
        if (!isVip) return false
        
        // 检查是否过期
        if (expireDate != null) {
            try {
                val expireTime = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.getDefault())
                    .parse(expireDate)?.time ?: 0
                if (System.currentTimeMillis() > expireTime) {
                    return false
                }
            } catch (e: Exception) {
                return false
            }
        }
        
        return true
    }
    
    /**
     * 登录
     */
    suspend fun login(context: Context, username: String, password: String): Result<UserInfo> {
        return withContext(Dispatchers.IO) {
            try {
                val deviceId = getDeviceId(context)
                val params = mapOf(
                    "username" to username,
                    "password" to password,
                    "device_id" to deviceId
                )
                
                val response = postRequest("$API_BASE/login", params)
                val json = JSONObject(response)
                
                if (json.optInt("code", -1) == 0) {
                    val data = json.getJSONObject("data")
                    val userId = data.getInt("user_id")
                    val userToken = data.getString("token")
                    val userName = data.optString("username", username)
                    
                    // 保存登录信息
                    prefs.edit()
                        .putInt("user_id", userId)
                        .putString("username", userName)
                        .putString("token", userToken)
                        .putBoolean("is_vip", false)
                        .putString("member_level", LEVEL_FREE)
                        .apply()
                    
                    // 检查会员状态
                    checkMemberStatus(context)
                    
                    Result.success(getUserInfo()!!)
                } else {
                    Result.failure(Exception(json.optString("message", "登录失败")))
                }
            } catch (e: Exception) {
                Log.e(TAG, "Login error: ${e.message}")
                Result.failure(e)
            }
        }
    }
    
    /**
     * 注册
     */
    suspend fun register(context: Context, username: String, password: String): Result<UserInfo> {
        return withContext(Dispatchers.IO) {
            try {
                val deviceId = getDeviceId(context)
                val params = mapOf(
                    "username" to username,
                    "password" to password,
                    "device_id" to deviceId,
                    "action" to "register"
                )
                
                val response = postRequest("$API_BASE/login", params)
                val json = JSONObject(response)
                
                if (json.optInt("code", -1) == 0) {
                    val data = json.getJSONObject("data")
                    val userId = data.getInt("user_id")
                    val userToken = data.getString("token")
                    
                    // 保存登录信息
                    prefs.edit()
                        .putInt("user_id", userId)
                        .putString("username", username)
                        .putString("token", userToken)
                        .putBoolean("is_vip", false)
                        .putString("member_level", LEVEL_FREE)
                        .apply()
                    
                    Result.success(getUserInfo()!!)
                } else {
                    Result.failure(Exception(json.optString("message", "注册失败")))
                }
            } catch (e: Exception) {
                Log.e(TAG, "Register error: ${e.message}")
                Result.failure(e)
            }
        }
    }
    
    /**
     * 退出登录
     */
    fun logout() {
        prefs.edit().clear().apply()
    }
    
    /**
     * 检查会员状态
     */
    suspend fun checkMemberStatus(context: Context): Boolean {
        val userId = prefs.getInt("user_id", 0)
        if (userId == 0) return false
        
        return withContext(Dispatchers.IO) {
            try {
                val params = mapOf(
                    "user_id" to userId.toString(),
                    "device_id" to getDeviceId(context)
                )
                
                val response = postRequest("$API_BASE/check-member", params)
                val json = JSONObject(response)
                
                if (json.optInt("code", -1) == 0) {
                    val data = json.getJSONObject("data")
                    val isVip = data.getBoolean("is_vip")
                    val level = data.optString("member_level", LEVEL_FREE)
                    val expireDate = data.opt("expire_date")?.toString()
                    val expireDays = data.optInt("expire_days", 0)
                    
                    prefs.edit()
                        .putBoolean("is_vip", isVip)
                        .putString("member_level", level)
                        .putString("expire_date", expireDate)
                        .putInt("expire_days", expireDays)
                        .apply()
                    
                    return@withContext isVip
                }
                return@withContext false
            } catch (e: Exception) {
                Log.e(TAG, "Check member error: ${e.message}")
                false
            }
        }
    }
    
    /*
    ============ 以下支付代码待微信商户号审核通过后启用（原代码保留） ============
    suspend fun createOrder(context: Context, productId: String): Result<String> {
        val userId = prefs.getInt("user_id", 0)
        if (userId == 0) {
            return Result.failure(Exception("请先登录"))
        }
        
        return withContext(Dispatchers.IO) {
            try {
                val deviceId = getDeviceId(context)
                val params = mapOf(
                    "user_id" to userId.toString(),
                    "device_id" to deviceId,
                    "product_id" to productId
                )
                
                val response = postRequest("$API_BASE/create-order", params)
                val json = JSONObject(response)
                
                if (json.optInt("code", -1) == 0) {
                    val data = json.getJSONObject("data")
                    val orderId = data.getString("order_id")
                    val payUrl = data.getString("pay_url")
                    
                    prefs.edit().putString("pending_order", orderId).apply()
                    
                    Result.success(payUrl)
                } else {
                    Result.failure(Exception(json.optString("message", "创建订单失败")))
                }
            } catch (e: Exception) {
                Log.e(TAG, "Create order error: ${e.message}")
                Result.failure(e)
            }
        }
    }
    
    suspend fun queryOrder(orderId: String): String {
        return withContext(Dispatchers.IO) {
            try {
                val params = mapOf("order_id" to orderId)
                val response = postRequest("$API_BASE/query-order", params)
                val json = JSONObject(response)
                
                if (json.optInt("code", -1) == 0) {
                    json.getJSONObject("data").getString("status")
                } else {
                    "unknown"
                }
            } catch (e: Exception) {
                "error"
            }
        }
    }
    ============ 支付代码结束 ============
    */
    
    /**
     * POST 请求
     */
    private fun postRequest(urlStr: String, params: Map<String, String>): String {
        val url = URL(urlStr)
        val conn = url.openConnection() as HttpURLConnection
        
        conn.requestMethod = "POST"
        conn.doOutput = true
        conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
        conn.connectTimeout = 15000
        conn.readTimeout = 15000
        
        // 构建参数
        val paramStr = params.entries.joinToString("&") { (k, v) ->
            "${URLEncoder.encode(k, "UTF-8")}=${URLEncoder.encode(v, "UTF-8")}"
        }
        
        conn.outputStream.use { os ->
            os.write(paramStr.toByteArray())
        }
        
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val reader = BufferedReader(InputStreamReader(stream, "UTF-8"))
        val response = reader.readText()
        reader.close()
        
        return response
    }
}
