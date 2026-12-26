package com.ghostlocation

import android.content.Context
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.*

/**
 * GhostLocation 公告管理器
 * 调用独立公告系统 ghost/v1/announcements，后端按受众过滤
 */
object AnnouncementManager {

    private const val PREFS_NAME = "ghost_announcement"
    private const val KEY_SHOWN_IDS = "shown_announcement_ids"
    // 独立公告 REST API（ghost-announcement.php 插件）
    private const val API_CURRENT = "https://agent.eake.cn/wp-json/ghost/v1/announcements/current"
    // 公告列表接口（同一插件提供，「系统公告」菜单使用）
    // 优先尝试新插件路由 /announcements（直接返回公告数组 [ {...} ]）；
    // 若线上仍是旧插件，则回退到 /announcements/history（返回 {"list":[...]}）
    private const val API_LIST = "https://agent.eake.cn/wp-json/ghost/v1/announcements"
    private const val API_LIST_HISTORY = "https://agent.eake.cn/wp-json/ghost/v1/announcements/history"

    /**
     * 公告数据类
     * @param id          公告 ID
     * @param title       标题
     * @param content     内容（HTML 格式）
     * @param level       级别 info/success/warning/error
     * @param audience    目标受众 all/apk_user/free_user/paid_user/detected_user
     * @param categories  分类列表
     * @param startDate   有效期开始（格式 yyyy-MM-dd，空=无限制）
     * @param endDate     有效期结束（格式 yyyy-MM-dd，空=永久有效）
     * @param updatedAt   更新时间
     */
    data class Announcement(
        val id: Int,
        val title: String,
        val content: String,
        val level: String = "info",
        val audience: String = "all",
        val categories: List<String> = emptyList(),
        val startDate: String = "",
        val endDate: String = "",
        val updatedAt: String = ""
    ) {
        /** 解析日期为 Date（失败返回 null） */
        fun parseEndDate(): Date? = try {
            if (endDate.isNotEmpty()) SimpleDateFormat("yyyy-MM-dd", Locale.CHINA).parse(endDate) else null
        } catch (_: Exception) { null }

        /** 有效期剩余天数（已过期或无截止日期返回 -1） */
        fun daysLeft(): Long {
            val d = parseEndDate() ?: return -1
            val diff = d.time - System.currentTimeMillis()
            return if (diff > 0) (diff / 86400000) else -1
        }

        /** 有效期剩余比例（0~100，用于进度条；无截止日期返回 -1） */
        fun expireProgress(): Int {
            val d = parseEndDate() ?: return -1
            val diff = d.time - System.currentTimeMillis()
            if (diff <= 0) return 0
            // 假设总有效期 30 天，超过 30 天按 100% 计
            val total = 30L * 86400000
            return ((diff.toFloat() / total) * 100).toInt().coerceIn(0, 100)
        }

        /** 人类可读的截止日期文字 */
        fun expireText(): String = when {
            endDate.isEmpty() -> "永久有效"
            daysLeft() < 0 -> "已过期"
            daysLeft() == 0L -> "今日到期"
            daysLeft() <= 7 -> "剩余 ${daysLeft()} 天"
            else -> "有效期至 ${endDate}"
        }
    }

    /** 从单个 JSON 对象解析公告（当前公告 / 列表共用） */
    private fun parseAnnouncement(json: JSONObject) = Announcement(
        id = json.optInt("id"),
        title = json.optString("title"),
        content = json.optString("content"),
        level = json.optString("level", "info"),
        audience = json.optString("audience", "all"),
        categories = json.optJSONArray("categories")?.let { arr ->
            (0 until arr.length()).map { arr.optString(it) }
        } ?: emptyList(),
        startDate = json.optString("start_date", ""),
        endDate = json.optString("end_date", ""),
        updatedAt = json.optString("updated_at", "")
    )

    /**
     * 检查并获取需要显示的公告
     * @param context  上下文
     * @param detected 是否已使用过模拟功能（对应 detected_user 受众）
     * @param callback 回调（公告或 null）
     */
    fun checkAnnouncements(context: Context, detected: Boolean, callback: (Announcement?) -> Unit) {
        Thread {
            try {
                val isPaid = PaymentManager.isPaidLocal(context)

                // 根据用户类型确定 audience 参数（后端按受众过滤）
                val audience = when {
                    isPaid -> "paid_user"
                    detected -> "detected_user"
                    else -> "all"
                }

                val url = "$API_CURRENT?audience=$audience"
                val conn = URL(url).openConnection() as HttpURLConnection
                conn.requestMethod = "GET"
                conn.setRequestProperty("Accept", "application/json")
                conn.connectTimeout = 10000
                conn.readTimeout = 10000

                if (conn.responseCode == 200) {
                    val json = JSONObject(conn.inputStream.bufferedReader().readText())
                    if (json.optBoolean("enabled", false)) {
                        callback(parseAnnouncement(json))
                    } else {
                        callback(null)
                    }
                } else {
                    callback(null)
                }
            } catch (e: Exception) {
                e.printStackTrace()
                callback(null)
            }
        }.start()
    }

    /**
     * 拉取公告列表（「系统公告」菜单用，WordPress 后台发布、按受众过滤）
     * 兼容两种线上插件路由：
     *   1) 新插件 /announcements  → 直接返回数组 [ {...} ]
     *   2) 旧插件 /announcements/history → 返回 {"list":[...]}
     * 优先尝试新路由，失败（404/解析异常）再回退旧路由。
     * @param callback 回调（列表；null 表示接口均不可用/失败）
     */
    fun fetchAnnouncementList(context: Context, callback: (List<Announcement>?) -> Unit) {
        Thread {
            try {
                val isPaid = PaymentManager.isPaidLocal(context)
                val audience = if (isPaid) "paid_user" else "all"
                val candidates = listOf(API_LIST, API_LIST_HISTORY)
                var result: List<Announcement>? = null

                for (base in candidates) {
                    try {
                        val url = "$base?audience=$audience"
                        val conn = URL(url).openConnection() as HttpURLConnection
                        conn.requestMethod = "GET"
                        conn.setRequestProperty("Accept", "application/json")
                        conn.connectTimeout = 10000
                        conn.readTimeout = 10000
                        val code = conn.responseCode
                        if (code == 200) {
                            val body = conn.inputStream.bufferedReader().readText()
                            // 新插件直接返回数组；旧插件包在 {"list":[...]} 中
                            val arr = try {
                                org.json.JSONArray(body)
                            } catch (_: Exception) {
                                org.json.JSONObject(body).optJSONArray("list") ?: org.json.JSONArray()
                            }
                            val list = mutableListOf<Announcement>()
                            for (i in 0 until arr.length()) {
                                val json = arr.optJSONObject(i) ?: continue
                                list.add(parseAnnouncement(json))
                            }
                            if (list.isNotEmpty()) {
                                result = list
                                break
                            }
                        }
                        conn.disconnect()
                    } catch (_: Exception) {
                        // 该候选路由不可用，尝试下一个
                    }
                }
                callback(result)
            } catch (e: Exception) {
                e.printStackTrace()
                callback(null)
            }
        }.start()
    }

    /**
     * 拉取单条「当前公告」（含正文，/announcements/current）。
     * 用于列表接口（旧插件）不含正文时，菜单页回退渲染单条。
     * @param callback 回调（公告或 null）
     */
    fun fetchCurrentAnnouncement(context: Context, callback: (Announcement?) -> Unit) {
        Thread {
            try {
                val isPaid = PaymentManager.isPaidLocal(context)
                val audience = if (isPaid) "paid_user" else "all"
                val url = "$API_CURRENT?audience=$audience"
                val conn = URL(url).openConnection() as HttpURLConnection
                conn.requestMethod = "GET"
                conn.setRequestProperty("Accept", "application/json")
                conn.connectTimeout = 10000
                conn.readTimeout = 10000
                if (conn.responseCode == 200) {
                    val json = JSONObject(conn.inputStream.bufferedReader().readText())
                    callback(if (json.optBoolean("enabled", false)) parseAnnouncement(json) else null)
                } else {
                    callback(null)
                }
            } catch (e: Exception) {
                e.printStackTrace()
                callback(null)
            }
        }.start()
    }

    /**
     * 标记公告为已显示（本地记录，避免重复弹窗）
     */
    fun markAsShown(context: Context, announcementId: Int) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val shownIds = prefs.getStringSet(KEY_SHOWN_IDS, mutableSetOf())?.toMutableSet() ?: mutableSetOf()
        shownIds.add(announcementId.toString())
        prefs.edit().putStringSet(KEY_SHOWN_IDS, shownIds).apply()
    }

    /**
     * 检查公告是否已显示过
     */
    fun isAlreadyShown(context: Context, announcementId: Int): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getStringSet(KEY_SHOWN_IDS, mutableSetOf())?.contains(announcementId.toString()) == true
    }
}
