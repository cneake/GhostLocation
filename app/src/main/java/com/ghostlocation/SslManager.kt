package com.ghostlocation

import android.content.Context
import android.util.Log
import okhttp3.OkHttpClient
import java.security.SecureRandom
import java.security.cert.X509Certificate
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/**
 * SSL 证书校验策略
 *
 * 用于替换原版设置页里 4 个无功能的占位条目（SSL.java / SSL/java安全框架 / Xoenee / Xoenee开源框架），
 * 提供一个真实生效的「SSL 证书校验」开关：
 *
 * - 开启（默认，推荐）：严格校验 HTTPS 证书 —— 等价于系统默认行为，保证 agent.eake.cn、高德、
 *   Nominatim 等所有网络请求无法被中间人劫持。
 * - 关闭：安装「信任所有证书」的全局默认 SSL 配置，适用于抓包调试（Charles/Fiddler/mitmproxy）
 *   等场景；存在中间人攻击风险，界面文案会明确提示。
 *
 * 生效范围：
 * 1. 所有 HttpsURLConnection（通过 HttpsURLConnection 的默认 SSLSocketFactory / HostnameVerifier 全局生效，
 *    无需改动各调用点）。
 * 2. OkHttpClient（ReverseGeocoder 等）通过 [applyTo] 单独适配。
 */
object SslManager {

    private const val TAG = "SslManager"
    private const val PREFS_NAME = "ghost_settings"
    private const val KEY_SSL_VERIFY = "ssl_verify"

    @Volatile
    private var appContext: Context? = null

    /** 应用启动时初始化（MainActivity.onCreate 调用），并把当前策略立即应用到全局 */
    fun init(context: Context) {
        appContext = context.applicationContext
        applyPolicy()
    }

    /** 是否严格校验证书（默认 true） */
    fun isStrictVerification(context: Context): Boolean {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_SSL_VERIFY, true)
    }

    /** 切换校验策略：写入偏好并立即应用到全局（设置页开关调用） */
    fun setStrictVerification(context: Context, strict: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_SSL_VERIFY, strict).apply()
        appContext = context.applicationContext
        applyPolicy()
    }

    /**
     * 应用当前策略到全局：
     * - 严格校验：系统默认即可，无需处理；
     * - 关闭校验：安装信任所有证书的默认 SSLSocketFactory + HostnameVerifier，
     *   对之后新建的所有 HttpsURLConnection 生效。
     */
    fun applyPolicy() {
        val ctx = appContext ?: return
        if (isStrictVerification(ctx)) return
        installTrustAll()
    }

    /** OkHttpClient.Builder 适配（ReverseGeocoder 等 OkHttp 调用点使用） */
    fun applyTo(builder: OkHttpClient.Builder): OkHttpClient.Builder {
        val ctx = appContext ?: return builder
        if (isStrictVerification(ctx)) return builder
        try {
            val (factory, trustManager) = trustAllSocketFactory()
            builder.sslSocketFactory(factory, trustManager)
            builder.hostnameVerifier(HostnameVerifier { _, _ -> true })
        } catch (e: Exception) {
            Log.w(TAG, "applyTo failed: ${e.message}")
        }
        return builder
    }

    private fun installTrustAll() {
        try {
            val (factory, _) = trustAllSocketFactory()
            HttpsURLConnection.setDefaultSSLSocketFactory(factory)
            HttpsURLConnection.setDefaultHostnameVerifier(HostnameVerifier { _, _ -> true })
            Log.i(TAG, "已关闭 SSL 证书校验（信任所有证书，仅用于抓包调试）")
        } catch (e: Exception) {
            Log.w(TAG, "installTrustAll failed: ${e.message}")
        }
    }

    private fun trustAllSocketFactory(): Pair<SSLSocketFactory, X509TrustManager> {
        val trustManager = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {}
            override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {}
            override fun getAcceptedIssuers(): Array<X509Certificate> = arrayOf()
        }
        val sslContext = SSLContext.getInstance("TLS")
        sslContext.init(null, arrayOf<TrustManager>(trustManager), SecureRandom())
        return sslContext.socketFactory to trustManager
    }
}
