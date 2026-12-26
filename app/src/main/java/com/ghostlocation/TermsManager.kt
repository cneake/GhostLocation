package com.ghostlocation

import android.content.Context
import android.content.res.Resources
import java.net.HttpURLConnection
import java.net.URL

/**
 * 条款与公告远程加载模块
 * - 条款正文走 WordPress REST（https://agent.eake.cn/wp-json/wp/v2/posts?slug=<key>），按 slug 读取文章 content.rendered；
 *   terms 父分类(id=55)下建子分类组织各条款，文章 slug 保持 user_agreement/privacy/... 不变即可命中；
 * - announcement 仍走公告接口 / 原静态文件兜底；
 * - 远程失败时回退到内置 res/raw/terms_<key>.html，保证离线/弱网也能查看（尤其是首启同意所需的用户协议与隐私政策）；
 * - 首启（或条款版本升级）强制同意，记录 agreed_terms_version。
 */
object TermsManager {

    const val BASE_URL = "https://agent.eake.cn/wp-content/terms/"
    const val CURRENT_VERSION = 1

    val KEYS = listOf(
        "user_agreement", "privacy", "membership", "disclaimer",
        "acceptable_use", "announcement", "changelog", "about"
    )

    /** 走 WP REST 文章（按 slug 读 content.rendered）的条款 key；announcement 仍走静态/公告接口 */
    private val REST_KEYS = setOf(
        "user_agreement", "privacy", "membership", "disclaimer",
        "acceptable_use", "changelog", "about"
    )
    private const val WP_POSTS = "https://agent.eake.cn/wp-json/wp/v2/posts"

    private const val PREFS = "ghost_terms"

    /** 是否需要弹出首启同意（未同意 或 条款版本已升级） */
    fun needsConsent(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val agreed = prefs.getBoolean("agreed", false)
        val ver = prefs.getInt("version", 0)
        return !agreed || ver < CURRENT_VERSION
    }

    fun markAgreed(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean("agreed", true)
            .putInt("version", CURRENT_VERSION)
            .apply()
    }

    /** 同步读取本地兜底 HTML（主线程可用，立即返回，用于先展示避免空白） */
    fun getLocalHtml(context: Context, key: String): String? = loadLocal(context, key)

    /** 获取某条款的 HTML 文本：优先远程，失败回退本地 */
    fun getDocHtml(context: Context, key: String, callback: (String?) -> Unit) {
        Thread {
            var html: String? = fetchRemote(key)
            if (html.isNullOrBlank()) {
                html = loadLocal(context, key)
            }
            callback(html)
        }.start()
    }

    private fun fetchRemote(key: String): String? {
        return try {
            val urlStr = if (REST_KEYS.contains(key)) {
                // WP REST：按文章 slug 读取，terms 父分类下的子分类文章均可用（slug 不变即可命中）
                "$WP_POSTS?slug=$key&per_page=1"
            } else {
                // announcement 等仍走原静态文件兜底
                BASE_URL + key + ".html"
            }
            val url = URL(urlStr)
            val conn = url.openConnection() as HttpURLConnection
            conn.connectTimeout = 8000
            conn.readTimeout = 8000
            if (REST_KEYS.contains(key)) {
                conn.setRequestProperty("Accept", "application/json")
            } else {
                conn.setRequestProperty("Accept", "text/html")
            }
            conn.instanceFollowRedirects = true
            val code = conn.responseCode
            if (code in 200..299) {
                val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                if (REST_KEYS.contains(key)) parsePostContent(body) else body
            } else {
                null
            }
        } catch (e: Exception) {
            android.util.Log.w("TermsManager", "fetchRemote $key failed: ${e.message}")
            null
        }
    }

    /** 从 WP REST posts 响应里取出第一篇的 content.rendered（条款正文） */
    private fun parsePostContent(json: String): String? {
        return try {
            val arr = org.json.JSONArray(json)
            if (arr.length() == 0) return null
            val obj = arr.getJSONObject(0)
            val content = obj.optJSONObject("content") ?: return null
            content.optString("rendered", "").takeIf { it.isNotBlank() }
        } catch (e: Exception) {
            android.util.Log.w("TermsManager", "parsePostContent failed: ${e.message}")
            null
        }
    }

    private fun loadLocal(context: Context, key: String): String? {
        return try {
            val resId = context.resources.getIdentifier("terms_$key", "raw", context.packageName)
            if (resId == 0) return null
            context.resources.openRawResource(resId).bufferedReader(Charsets.UTF_8).use { it.readText() }
        } catch (e: Exception) {
            android.util.Log.w("TermsManager", "loadLocal $key failed: ${e.message}")
            null
        }
    }
}
