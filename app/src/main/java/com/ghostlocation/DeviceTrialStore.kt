package com.ghostlocation

import android.content.Context
import android.content.SharedPreferences
import android.provider.Settings
import android.util.Log
import org.json.JSONObject
import java.io.BufferedReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.concurrent.thread

/**
 * 设备级试用计数存储（服务端按 ANDROID_ID 计数，抗卸载重装）。
 *
 * 设计（2026-08-21 改为服务端权威）：
 * - 唯一真相源 = 后端（按 ANDROID_ID 记录 free_used/bonus_used/bonus_given）。
 *   ANDROID_ID 在 Android 8+ 上跨卸载稳定（同一签名密钥），重装后后端仍记着该设备已用次数 → 抗重置。
 * - 本地仅做【离线缓存】（SharedPreferences），用于无网时快速门禁；不是真相源。
 * - 所有写操作（consume/grant）先更新本地缓存（即时响应、可离线），再【后台异步】上报服务端；
 *   服务端返回后以其为准回写本地缓存（服务端权威）；离线期间的消耗通过 reconcile 以 max 合并补回。
 * - 首次启动后台拉取服务端状态；游客在「尚未与服务端同步过」时不允许开模拟（避免离线新装白嫖），
 *   联网同步一次后即可离线使用缓存的剩余次数。
 * - 防伪造：每个请求带 HMAC-SHA256(SECRET, "android_id|op|ts") 签名，服务端校验并防重放（±300s）。
 *   这只能提高门槛（密钥在客户端，决心绕过者仍可反编译拿到），对免费试用已是合理权衡。
 * - 若 REMOTE_TRIAL_BASE_URL 未配置（仍是占位符）或网络不可用 → 自动降级为纯本地模式
 *   （SharedPreferences 缓存，重装会重置），保证开发/离线可用、且绝不崩溃。
 */
object DeviceTrialStore {

    /** 后端接口根地址（WordPress 接口根，代码会自动拼上 /trial，结尾不要带 /trial）。
     *  密钥 TRIAL_HMAC_SECRET 已与 WP 后台 gl_trial_hmac_secret 选项保持一致（生成值见项目记忆 MEMORY.md）。 */
    private const val REMOTE_TRIAL_BASE_URL = "https://agent.eake.cn/wp-json/ghostlocation/v1"

    /** 与服务端 gl_trial_hmac_secret 完全一致（固定密钥，已写入项目记忆，勿随意改动，改任一边都要同步并重建）。 */
    private const val TRIAL_HMAC_SECRET = "7BTFQw3KQ4IXFQoPFZi_nxvlKSVTszo6KxEXFW6-D74iXZYvf34GchIIz3fgptqW"

    private const val TAG = "GL_Trial"
    private const val CACHE_PREFS = "trial_cache_v2"
    private const val KEY_FREE = "free_used"
    private const val KEY_BONUS = "bonus_used"
    private const val KEY_BONUS_GIVEN = "bonus_given"
    private const val KEY_ANDROID_ID = "android_id"
    private const val KEY_SYNCED = "server_synced"
    private const val KEY_DIRTY = "dirty" // 离线消耗未上报，待同步时 reconcile
    private const val KEY_BLOCKED = "blocked"
    private const val KEY_BLOCKED_MSG = "blocked_message"

    private const val GET_TIMEOUT = 8000
    private const val POST_TIMEOUT = 8000

    data class TrialState(
        var freeUsed: Int = 0,
        var bonusUsed: Int = 0,
        var bonusGiven: Boolean = false,
        var androidId: String = "",
        var blocked: Boolean = false,
        var blockedMessage: String = ""
    )

    @Volatile
    private var cached: TrialState? = null

    private fun remoteConfigured(): Boolean =
        REMOTE_TRIAL_BASE_URL.startsWith("http") && !REMOTE_TRIAL_BASE_URL.contains("replace-me")

    private fun prefs(context: Context): SharedPreferences =
        context.getSharedPreferences(CACHE_PREFS, Context.MODE_PRIVATE)

    private fun androidId(context: Context): String = try {
        Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID) ?: ""
    } catch (_: Exception) { "" }

    @Synchronized
    fun get(context: Context): TrialState {
        if (cached == null) {
            val p = prefs(context)
            cached = TrialState(
                freeUsed = p.getInt(KEY_FREE, 0),
                bonusUsed = p.getInt(KEY_BONUS, 0),
                bonusGiven = p.getBoolean(KEY_BONUS_GIVEN, false),
                androidId = p.getString(KEY_ANDROID_ID, "") ?: "",
                blocked = p.getBoolean(KEY_BLOCKED, false),
                blockedMessage = p.getString(KEY_BLOCKED_MSG, "") ?: ""
            )
        }
        return cached ?: TrialState().also { cached = it }
    }

    @Synchronized
    fun save(context: Context, state: TrialState) {
        cached = state
        val aid = if (state.androidId.isNotEmpty()) state.androidId else androidId(context)
        prefs(context).edit().apply {
            putInt(KEY_FREE, state.freeUsed)
            putInt(KEY_BONUS, state.bonusUsed)
            putBoolean(KEY_BONUS_GIVEN, state.bonusGiven)
            putString(KEY_ANDROID_ID, aid)
            putBoolean(KEY_BLOCKED, state.blocked)
            putString(KEY_BLOCKED_MSG, state.blockedMessage)
            apply()
        }
    }

    /** 后端是否已成功同步过（游客门禁用）。未配置后端时视为已同步（开发/离线模式放行）。 */
    @Synchronized
    fun isServerSynced(context: Context): Boolean =
        !remoteConfigured() || prefs(context).getBoolean(KEY_SYNCED, false)

    /** 设备是否被服务端拉黑（拉黑后无法使用任何模拟） */
    @Synchronized
    fun isBlocked(context: Context): Boolean = get(context).blocked

    /** 拉黑时服务端返回的后台自定义提示语 */
    @Synchronized
    fun getBlockedMessage(context: Context): String = get(context).blockedMessage

    private fun markSynced(context: Context) {
        prefs(context).edit().putBoolean(KEY_SYNCED, true).apply()
    }

    // ───────────────── 签名 ─────────────────
    private fun hmac(androidId: String, op: String, ts: Long): String {
        return try {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(TRIAL_HMAC_SECRET.toByteArray(StandardCharsets.UTF_8), "HmacSHA256"))
            val msg = "$androidId|$op|$ts".toByteArray(StandardCharsets.UTF_8)
            mac.doFinal(msg).joinToString("") { "%02x".format(it) }
        } catch (e: Exception) {
            Log.e(TAG, "hmac failed: ${e.message}")
            ""
        }
    }

    // ───────────────── 网络 ─────────────────
    private fun httpGet(url: String): JSONObject? = try {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = GET_TIMEOUT
        c.readTimeout = GET_TIMEOUT
        c.requestMethod = "GET"
        if (c.responseCode == 200) {
            c.inputStream.bufferedReader().use { BufferedReader(it).readText() }.let { JSONObject(it) }
        } else {
            Log.w(TAG, "httpGet non-200: ${c.responseCode}")
            null
        }
    } catch (e: Exception) {
        Log.w(TAG, "httpGet failed: ${e.message}")
        null
    }

    private fun httpPost(url: String, body: JSONObject): JSONObject? = try {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = POST_TIMEOUT
        c.readTimeout = POST_TIMEOUT
        c.requestMethod = "POST"
        c.doOutput = true
        c.setRequestProperty("Content-Type", "application/json; charset=utf-8")
        c.outputStream.use { os ->
            OutputStreamWriter(os, StandardCharsets.UTF_8).use { w -> w.write(body.toString()) }
        }
        if (c.responseCode in 200..299) {
            c.inputStream.bufferedReader().use { BufferedReader(it).readText() }.let { JSONObject(it) }
        } else {
            Log.w(TAG, "httpPost non-2xx: ${c.responseCode}")
            null
        }
    } catch (e: Exception) {
        Log.w(TAG, "httpPost failed: ${e.message}")
        null
    }

    /** 把服务端返回的 JSON 以「max 合并」写回本地缓存（服务端权威，离线多消耗的也并入） */
    private fun applyServerState(context: Context, json: JSONObject?) {
        if (json == null) return
        val s = get(context)
        s.freeUsed = maxOf(s.freeUsed, json.optInt("free_used", s.freeUsed))
        s.bonusUsed = maxOf(s.bonusUsed, json.optInt("bonus_used", s.bonusUsed))
        s.bonusGiven = s.bonusGiven || json.optBoolean("bonus_given", s.bonusGiven)
        if (json.has("android_id")) s.androidId = json.getString("android_id")
        s.blocked = json.optBoolean("blocked", s.blocked)
        if (json.has("blocked_message")) s.blockedMessage = json.optString("blocked_message", "")
        save(context, s)
        markSynced(context)
    }

    private fun opUrl(): String = "$REMOTE_TRIAL_BASE_URL/trial"
    private fun statusUrl(aid: String, ts: Long, sig: String): String =
        "$REMOTE_TRIAL_BASE_URL/trial?android_id=$aid&ts=$ts&sig=$sig"

    // ───────────────── 对外：同步 / 消耗 / 发奖 ─────────────────

    /** 后台拉取服务端状态（应用启动调用一次）；带回离线期间的 dirty 消耗。
     *  @param onComplete 同步完成后回调（后台线程），返回是否被拉黑及后台自定义提示语。 */
    fun syncFromServer(context: Context, onComplete: ((blocked: Boolean, message: String) -> Unit)? = null) {
        if (!remoteConfigured()) { onComplete?.invoke(false, ""); return }
        val aid = androidId(context)
        if (aid.isEmpty()) { onComplete?.invoke(false, ""); return }
        thread(name = "trial-sync") {
            val ts = System.currentTimeMillis() / 1000
            val sig = hmac(aid, "status", ts)
            val json = httpGet(statusUrl(aid, ts, sig))
            applyServerState(context, json)
            val blocked = json?.optBoolean("blocked", false) ?: false
            val message = json?.optString("blocked_message", "") ?: ""
            onComplete?.invoke(blocked, message)
            // 若离线期间有未上报消耗，用 reconcile 把本地最大值合并回服务端
            if (json != null && prefs(context).getBoolean(KEY_DIRTY, false)) {
                val s = get(context)
                val rts = System.currentTimeMillis() / 1000
                val rsig = hmac(aid, "reconcile", rts)
                val body = JSONObject().apply {
                    put("android_id", aid)
                    put("op", "reconcile")
                    put("ts", rts)
                    put("sig", rsig)
                    put("free_used", s.freeUsed)
                    put("bonus_used", s.bonusUsed)
                    put("bonus_given", s.bonusGiven)
                }
                applyServerState(context, httpPost(opUrl(), body))
                prefs(context).edit().putBoolean(KEY_DIRTY, false).apply()
            }
        }
    }

    /** 后台异步上报消耗（fire-and-forget）；服务端返回后回写缓存。失败时标记 dirty 待补。 */
    fun reportConsume(context: Context, kind: String /* "free" | "bonus" */) {
        if (!remoteConfigured()) return
        val aid = androidId(context)
        if (aid.isEmpty()) return
        thread(name = "trial-consume") {
            val ts = System.currentTimeMillis() / 1000
            val op = if (kind == "bonus") "consume_bonus" else "consume_free"
            val sig = hmac(aid, op, ts)
            val body = JSONObject().apply {
                put("android_id", aid)
                put("op", op)
                put("ts", ts)
                put("sig", sig)
            }
            val json = httpPost(opUrl(), body)
            if (json == null) prefs(context).edit().putBoolean(KEY_DIRTY, true).apply()
            applyServerState(context, json)
        }
    }

    /** 后台异步上报发放注册奖励 */
    fun reportGrantBonus(context: Context) {
        if (!remoteConfigured()) return
        val aid = androidId(context)
        if (aid.isEmpty()) return
        thread(name = "trial-grant") {
            val ts = System.currentTimeMillis() / 1000
            val sig = hmac(aid, "grant_bonus", ts)
            val body = JSONObject().apply {
                put("android_id", aid)
                put("op", "grant_bonus")
                put("ts", ts)
                put("sig", sig)
            }
            applyServerState(context, httpPost(opUrl(), body))
        }
    }

    /** 仅调试 / 测试：清空本地缓存（不影响服务端） */
    fun hardReset(context: Context? = null) {
        cached = null
        if (context != null) prefs(context).edit().clear().apply()
    }
}
