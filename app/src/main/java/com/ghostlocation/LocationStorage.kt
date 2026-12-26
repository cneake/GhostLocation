package com.ghostlocation

import android.content.Context
import android.location.Location
import org.json.JSONArray
import org.json.JSONObject

/**
 * 位置数据存储 - SharedPreferences + JSON 列表
 * 保存用户的所有位置（当前激活位置 + 历史位置列表）
 */
object LocationStorage {

    private const val PREFS_NAME = "ghost_location"
    private const val KEY_CURRENT_ID = "current_location_id"
    private const val KEY_LOCATIONS = "saved_locations"
    private const val KEY_SERVICE_RUNNING = "service_running"
    private const val KEY_DIALOG_SHOWN = "setup_dialog_shown"

    data class SavedLocation(
        val id: String,
        val name: String,
        val address: String,         // 简短地址（省份+城市+区）
        val detailAddress: String,   // 详细地址（POI/道路/门牌）
        val latitude: Double,
        val longitude: Double,
        val createdAt: Long
    )

    /**
     * 附近 WiFi 接入点（指纹）
     */
    data class WifiAp(
        val ssid: String,       // 网络名称（可能为空）
        val bssid: String,      // MAC 地址
        val level: Int,         // 信号强度 dBm
        val frequency: Int,     // 频率 MHz
        val capabilities: String // 安全能力（WPA/WEP/ESS 等）
    )

    private const val PREFS_WIFI = "ghost_wifi_fingerprint"
    private const val KEY_WIFI_PREFIX = "wifi_"

    /**
     * 保存某位置的 WiFi 指纹（覆盖式）
     */
    fun saveWifiFingerprint(context: Context, locationId: String, aps: List<WifiAp>) {
        val arr = JSONArray()
        aps.forEach { ap ->
            arr.put(JSONObject().apply {
                put("ssid", ap.ssid)
                put("bssid", ap.bssid)
                put("level", ap.level)
                put("frequency", ap.frequency)
                put("capabilities", ap.capabilities)
            })
        }
        context.getSharedPreferences(PREFS_WIFI, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_WIFI_PREFIX + locationId, arr.toString())
            .apply()
    }

    /**
     * 读取某位置的 WiFi 指纹
     */
    fun getWifiFingerprint(context: Context, locationId: String): List<WifiAp> {
        val json = context.getSharedPreferences(PREFS_WIFI, Context.MODE_PRIVATE)
            .getString(KEY_WIFI_PREFIX + locationId, null) ?: return emptyList()
        return try {
            val arr = JSONArray(json)
            val list = mutableListOf<WifiAp>()
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                list.add(
                    WifiAp(
                        ssid = obj.optString("ssid", ""),
                        bssid = obj.optString("bssid", ""),
                        level = obj.optInt("level", 0),
                        frequency = obj.optInt("frequency", 0),
                        capabilities = obj.optString("capabilities", "")
                    )
                )
            }
            list
        } catch (e: Exception) {
            emptyList()
        }
    }

    /**
     * 位置举报记录
     */
    data class LocationReport(
        val target: String,   // 被举报的位置（名称或坐标）
        val reason: String,    // 举报原因
        val desc: String,      // 补充说明
        val createdAt: Long
    )

    private const val PREFS_REPORT = "ghost_reports"
    private const val KEY_REPORTS = "reports"

    /**
     * 新增一条举报记录（本地留存，便于追溯）
     */
    fun addReport(context: Context, report: LocationReport) {
        val list = getReports(context).toMutableList()
        list.add(0, report)
        val arr = JSONArray()
        list.forEach { r ->
            arr.put(JSONObject().apply {
                put("target", r.target)
                put("reason", r.reason)
                put("desc", r.desc)
                put("createdAt", r.createdAt)
            })
        }
        context.getSharedPreferences(PREFS_REPORT, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_REPORTS, arr.toString())
            .apply()
    }

    /**
     * 读取全部举报记录
     */
    fun getReports(context: Context): List<LocationReport> {
        val json = context.getSharedPreferences(PREFS_REPORT, Context.MODE_PRIVATE)
            .getString(KEY_REPORTS, "[]") ?: "[]"
        return try {
            val arr = JSONArray(json)
            val list = mutableListOf<LocationReport>()
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                list.add(
                    LocationReport(
                        target = obj.optString("target", ""),
                        reason = obj.optString("reason", ""),
                        desc = obj.optString("desc", ""),
                        createdAt = obj.optLong("createdAt", 0L)
                    )
                )
            }
            list
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun getAllLocations(context: Context): MutableList<SavedLocation> {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val json = prefs.getString(KEY_LOCATIONS, "[]") ?: "[]"
        return try {
            val arr = JSONArray(json)
            val list = mutableListOf<SavedLocation>()
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                list.add(
                    SavedLocation(
                        id = obj.getString("id"),
                        name = obj.getString("name"),
                        address = obj.optString("address", ""),
                        detailAddress = obj.optString("detailAddress", ""),
                        latitude = obj.getDouble("lat"),
                        longitude = obj.getDouble("lng"),
                        createdAt = obj.optLong("createdAt", System.currentTimeMillis())
                    )
                )
            }
            list
        } catch (e: Exception) {
            mutableListOf()
        }
    }

    private fun saveList(context: Context, list: List<SavedLocation>) {
        val arr = JSONArray()
        list.forEach { loc ->
            arr.put(
                JSONObject().apply {
                    put("id", loc.id)
                    put("name", loc.name)
                    put("address", loc.address)
                    put("detailAddress", loc.detailAddress)
                    put("lat", loc.latitude)
                    put("lng", loc.longitude)
                    put("createdAt", loc.createdAt)
                }
            )
        }
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_LOCATIONS, arr.toString())
            .apply()
    }

    // 免费用户历史地址上限
    const val FREE_LOCATION_LIMIT = 2

    /**
     * 保存位置。免费用户限制 2 条，付费用户不限。
     * @return null 表示免费用户已达上限
     */
    fun addLocation(
        context: Context,
        name: String,
        address: String,
        lat: Double,
        lng: Double,
        detailAddress: String = "",
        isPaid: Boolean = false
    ): SavedLocation? {
        val list = getAllLocations(context)
        // 免费用户超限，直接拒绝
        if (!isPaid && list.size >= FREE_LOCATION_LIMIT) {
            return null
        }
        val loc = SavedLocation(
            id = "loc_${System.currentTimeMillis()}",
            name = name,
            address = address,
            detailAddress = detailAddress,
            latitude = lat,
            longitude = lng,
            createdAt = System.currentTimeMillis()
        )
        list.add(0, loc)
        saveList(context, list)
        return loc
    }

    /**
     * 批量导入位置（高效、原子）
     * @param locations 要导入的位置列表
     * @return 成功导入的数量
     */
    fun addLocations(
        context: Context,
        locations: List<Triple<String, Pair<Double, Double>, String>>
    ): Int {
        if (locations.isEmpty()) return 0
        val list = getAllLocations(context)
        val now = System.currentTimeMillis()
        val newOnes = locations.mapIndexed { idx, (name, coords, address) ->
            // 保证 id 唯一
            val id = "loc_${now + idx}"
            SavedLocation(
                id = id,
                name = name,
                address = address,
                detailAddress = "",
                latitude = coords.first,
                longitude = coords.second,
                createdAt = now + idx
            )
        }
        // 批量插入头部，保持原有顺序
        list.addAll(0, newOnes)
        saveList(context, list)
        return newOnes.size
    }

    /**
     * 更新指定 id 位置的详细地址（逆地理完成后回写）
     */
    fun updateDetailAddress(context: Context, id: String, address: String, detailAddress: String) {
        val list = getAllLocations(context).toMutableList()
        val idx = list.indexOfFirst { it.id == id }
        if (idx < 0) return
        list[idx] = list[idx].copy(address = address, detailAddress = detailAddress)
        saveList(context, list)
    }

    fun removeLocation(context: Context, id: String) {
        val list = getAllLocations(context).toMutableList()
        list.removeAll { it.id == id }
        saveList(context, list)

        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (prefs.getString(KEY_CURRENT_ID, "") == id) {
            prefs.edit().remove(KEY_CURRENT_ID).apply()
        }
    }

    fun setCurrentLocation(context: Context, id: String) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_CURRENT_ID, id)
            .apply()
    }

    fun getCurrentLocation(context: Context): SavedLocation? {
        val id = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_CURRENT_ID, "") ?: ""
        if (id.isEmpty()) return null
        return getAllLocations(context).firstOrNull { it.id == id }
    }

    /**
     * 计算两点间距离（米）
     * 用于历史项列表右侧距离显示
     */
    fun distanceTo(
        context: Context,
        loc: SavedLocation,
        referenceLat: Double = -1.0,
        referenceLng: Double = -1.0
    ): Float {
        val all = getAllLocations(context)
        if (all.isEmpty()) return 0f

        val refLat = if (referenceLat < 0) {
            try {
                val lm = context.getSystemService(Context.LOCATION_SERVICE) as android.location.LocationManager
                val cur = lm.getLastKnownLocation(android.location.LocationManager.GPS_PROVIDER)
                    ?: lm.getLastKnownLocation(android.location.LocationManager.NETWORK_PROVIDER)
                cur?.latitude ?: all[0].latitude
            } catch (e: Exception) {
                all[0].latitude
            }
        } else referenceLat

        val refLng = if (referenceLng < 0) {
            try {
                val lm = context.getSystemService(Context.LOCATION_SERVICE) as android.location.LocationManager
                val cur = lm.getLastKnownLocation(android.location.LocationManager.GPS_PROVIDER)
                    ?: lm.getLastKnownLocation(android.location.LocationManager.NETWORK_PROVIDER)
                cur?.longitude ?: all[0].longitude
            } catch (e: Exception) {
                all[0].longitude
            }
        } else referenceLng

        val results = FloatArray(1)
        Location.distanceBetween(refLat, refLng, loc.latitude, loc.longitude, results)
        return results[0]
    }

    /**
     * 距离格式化显示
     */
    fun formatDistance(meters: Float): String {
        return when {
            meters < 100f -> "${meters.toInt()}m"
            meters < 1000f -> "${(meters / 100).toInt() * 100}m"
            meters < 100_000f -> String.format("%.1fkm", meters / 1000f)
            else -> "${(meters / 1000).toInt()}km"
        }
    }

    /**
     * 清除所有位置数据
     */
    fun clearAll(context: Context) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .remove(KEY_LOCATIONS)
            .remove(KEY_CURRENT_ID)
            .remove(KEY_SERVICE_RUNNING)
            .remove(KEY_DIALOG_SHOWN)
            .apply()
    }

    // ===== 服务运行状态 =====

    /**
     * 标记服务已启动（后台运行时调用）
     */
    fun setServiceRunning(context: Context, running: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_SERVICE_RUNNING, running)
            .apply()
    }

    /**
     * 查询服务是否在运行
     */
    fun isServiceRunning(context: Context): Boolean {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_SERVICE_RUNNING, false)
    }

    /**
     * 标记设置弹窗是否已展示过（只展示一次）
     */
    fun setSetupDialogShown(context: Context, shown: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_DIALOG_SHOWN, shown)
            .apply()
    }

    /**
     * 查询设置弹窗是否已展示过
     */
    fun isSetupDialogShown(context: Context): Boolean {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_DIALOG_SHOWN, false)
    }
}