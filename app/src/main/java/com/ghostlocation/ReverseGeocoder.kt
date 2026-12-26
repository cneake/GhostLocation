package com.ghostlocation

import android.util.Log
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * 逆地理编码（lat/lng → 详细地址）
 *
 * 主路径：OSM Nominatim（免费，无 Key，限速 1 req/s）
 * 备用：Geocoder 系统 API（仅在中国大陆外有效，国内 Android 系统通常无离线数据）
 *
 * 返回 Pair(简短地址, 详细地址)
 * - 简短地址："云南省昆明市"（省+市+区）
 * - 详细地址："盘龙区白龙路 152 号靠近 XX"（POI/道路/门牌）
 */
object ReverseGeocoder {

    private const val TAG = "ReverseGeocoder"
    private const val NOMINATIM_URL = "https://nominatim.openstreetmap.org/reverse"

    // 惰性构建：首次真正发起请求时应用全局 SSL 证书校验策略（SslManager）
    private val client: OkHttpClient by lazy {
        SslManager.applyTo(
            OkHttpClient.Builder()
                .connectTimeout(8, TimeUnit.SECONDS)
                .readTimeout(8, TimeUnit.SECONDS)
        ).build()
    }

    /**
     * 异步逆地理
     * @param onResult Pair(简短地址, 详细地址)；失败时 ("", "")
     */
    fun reverse(
        lat: Double,
        lng: Double,
        onResult: (shortAddress: String, detailAddress: String) -> Unit
    ) {
        Thread {
            try {
                val url = "$NOMINATIM_URL?format=json&lat=$lat&lon=$lng&accept-language=zh-CN&zoom=18&addressdetails=1"
                val req = Request.Builder()
                    .url(url)
                    .header("User-Agent", "GhostLocation/1.0 (Android Virtual Location App)")
                    .build()
                val resp = client.newCall(req).execute()
                val body = resp.body?.string() ?: ""

                if (!resp.isSuccessful || body.isEmpty()) {
                    Log.w(TAG, "Nominatim HTTP ${resp.code}")
                    onResult("", "")
                    return@Thread
                }

                val obj = JSONObject(body)
                val displayName = obj.optString("display_name", "")
                val addr = obj.optJSONObject("address")

                val (shortAddr, detail) = parseNominatimAddress(addr, displayName)
                onResult(shortAddr, detail)
            } catch (e: Exception) {
                Log.e(TAG, "reverse failed: ${e.message}")
                onResult("", "")
            }
        }.start()
    }

    /**
     * 解析 Nominatim address JSON
     * Nominatim 返回结构（示例）：
     * {
     *   "address": {
     *     "country": "中国",
     *     "country_code": "cn",
     *     "province": "云南省",
     *     "city": "昆明市",
     *     "suburb": "盘龙区",
     *     "road": "白龙路",
     *     "house_number": "152",
     *     "amenity": "翠湖公园",
     *     "shop": null,
     *     "tourism": null,
     *     "leisure": null,
     *     "suburb": "盘龙区"
     *   }
     * }
     */
    private fun parseNominatimAddress(addr: JSONObject?, displayName: String): Pair<String, String> {
        if (addr == null) return Pair("", displayName)

        // 简短地址 = 省 + 市 + 区
        val province = addr.optString("province", addr.optString("state", ""))
        val city = addr.optString("city", addr.optString("town", addr.optString("county", "")))
        val district = addr.optString("district", addr.optString("suburb", addr.optString("city_district", "")))

        val shortAddr = listOf(province, city, district)
            .filter { it.isNotEmpty() }
            .joinToString("")

        // 详细地址 = POI + 道路 + 门牌 + 区
        val poi = addr.optString("amenity", "")  // 公共设施
            .ifEmpty { addr.optString("shop", "") }  // 商店
            .ifEmpty { addr.optString("tourism", "") }  // 旅游点
            .ifEmpty { addr.optString("leisure", "") }  // 休闲
            .ifEmpty { addr.optString("building", "") }  // 建筑
            .ifEmpty { addr.optString("office", "") }  // 办公

        val road = addr.optString("road", addr.optString("pedestrian", addr.optString("path", "")))
        val houseNumber = addr.optString("house_number", "")

        val detailBuilder = StringBuilder()
        if (poi.isNotEmpty()) detailBuilder.append(poi)
        if (road.isNotEmpty()) {
            if (detailBuilder.isNotEmpty()) detailBuilder.append(" · ")
            detailBuilder.append(road)
        }
        if (houseNumber.isNotEmpty()) {
            if (detailBuilder.isNotEmpty()) detailBuilder.append(" ")
            detailBuilder.append(houseNumber).append("号")
        }
        if (detailBuilder.isEmpty()) {
            // 兜底：用完整 display_name 的最后一段
            detailBuilder.append(displayName.substringAfterLast(",", "").trim())
        }

        return Pair(shortAddr, detailBuilder.toString().trim())
    }

    /**
     * 同步逆地理（用于主页刷新已选位置的地址）
     */
    fun reverseSync(lat: Double, lng: Double): Pair<String, String> {
        return try {
            val url = "$NOMINATIM_URL?format=json&lat=$lat&lon=$lng&accept-language=zh-CN&zoom=18&addressdetails=1"
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "GhostLocation/1.0 (Android Virtual Location App)")
                .build()
            val resp = client.newCall(req).execute()
            val body = resp.body?.string() ?: ""
            if (!resp.isSuccessful || body.isEmpty()) Pair("", "")
            val obj = JSONObject(body)
            val displayName = obj.optString("display_name", "")
            val addr = obj.optJSONObject("address")
            parseNominatimAddress(addr, displayName)
        } catch (e: Exception) {
            Pair("", "")
        }
    }
}