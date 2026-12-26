package com.ghostlocation

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.telephony.CellInfoGsm
import android.telephony.CellInfoLte
import android.telephony.CellInfoNr
import android.telephony.CellInfoWcdma
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * 基站工具类
 * - scan()：用系统 API 扫描当前可见基站（MCC/MNC/LAC/CID）
 * - queryLocation()：调勾贝 API 查询基站经纬度（免费，无 Key）
 */
data class CellTowerInfo(
    val type: String,   // GSM / LTE / NR / WCDMA / CDMA
    val mcc: Int,
    val mnc: Int,
    val lac: Int,
    val cid: Long,
    val dbm: Int? = null,
    val pci: Int? = null,   // LTE/NR: PCI (Physical Cell ID)
    val bsic: Int? = null,  // GSM: BSIC
    val subscriptionId: Int = -1
) {
    val key: String get() = "$mcc-$mnc-$lac-$cid"

    fun displayName(): String = "${type}基站 · LAC $lac / CID $cid"
}

object CellTowerHelper {

    private val mainHandler = Handler(Looper.getMainLooper())

    /**
     * 扫描当前可见基站列表（异步版）
     * 1. 先快速直接读取 allCellInfo
     * 2. 若为空，请求一次真实位置回调（GPS/NETWORK）后重读，最长等 8 秒
     * 3. 仍为空则遍历每张 SIM 卡分别读取
     * 4. 返回详细诊断信息，方便定位问题
     */
    @SuppressLint("MissingPermission")
    fun scanAsync(context: Context, callback: (List<CellTowerInfo>, String?) -> Unit) {
        android.util.Log.d("CellTower", "=== scanAsync start ===")

        val missing = mutableListOf<String>()
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION)
            != PackageManager.PERMISSION_GRANTED
        ) {
            missing.add("ACCESS_FINE_LOCATION")
        }
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE)
            != PackageManager.PERMISSION_GRANTED
        ) {
            missing.add("READ_PHONE_STATE")
        }
        if (missing.isNotEmpty()) {
            android.util.Log.w("CellTower", "missing permissions: $missing")
            mainHandler.post { callback(emptyList(), "缺少权限：${missing.joinToString(", ")}") }
            return
        }

        // 1) 先快速扫描
        val fast = scanFast(context)
        if (fast.isNotEmpty()) {
            android.util.Log.d("CellTower", "scanAsync fast path hit, size=${fast.size}")
            mainHandler.post { callback(fast, null) }
            return
        }

        val lm = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager

        // 位置信息总开关未开启时，allCellInfo 很可能为空
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && !lm.isLocationEnabled) {
            android.util.Log.w("CellTower", "location disabled")
            mainHandler.post { callback(emptyList(), "请先在系统设置中开启「位置信息」开关") }
            return
        }

        // 2) 快速为空：请求一次真实位置更新，等待 GPS/NETWORK 回调后重扫。
        //    很多国产 ROM（ColorOS/OriginOS/MIUI）的 allCellInfo 需要「活跃位置会话」+真实回调才给数据。
        android.util.Log.d("CellTower", "scanAsync fast empty, requesting single location update")

        var finished = false
        val accumulated = LinkedHashSet<String>()
        val resultList = mutableListOf<CellTowerInfo>()

        lateinit var listener: LocationListener

        fun finish() {
            if (finished) return
            finished = true
            try { lm.removeUpdates(listener) } catch (_: Exception) {}
            val final = resultList.toList()
            android.util.Log.d("CellTower", "scanAsync finish, size=${final.size}")
            mainHandler.post {
                callback(
                    final,
                    if (final.isEmpty()) "未读到基站。${diagnose(context)}" else null
                )
            }
        }

        listener = object : LocationListener {
            override fun onLocationChanged(loc: Location) {
                android.util.Log.d("CellTower", "location callback: ${loc.provider} ${loc.latitude},${loc.longitude}")
                val towers = scanFast(context)
                for (t in towers) {
                    if (accumulated.add(t.key)) resultList.add(t)
                }
                if (resultList.isNotEmpty()) finish()
            }
            override fun onProviderEnabled(p: String) {}
            override fun onProviderDisabled(p: String) {}
            @Deprecated("Deprecated in Java")
            override fun onStatusChanged(p: String?, s: Int, ex: android.os.Bundle?) {}
        }

        // 先注册长期 updates（某些 ROM requestSingleUpdate 不触发 allCellInfo 刷新）
        try {
            lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 0L, 0f, listener, Looper.getMainLooper())
        } catch (e: Exception) {
            android.util.Log.w("CellTower", "request GPS update failed: ${e.message}")
        }
        try {
            lm.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 0L, 0f, listener, Looper.getMainLooper())
        } catch (e: Exception) {
            android.util.Log.w("CellTower", "request NETWORK update failed: ${e.message}")
        }

        // 兜底轮询：600ms / 1800ms / 3500ms / 5500ms / 8000ms
        val delays = longArrayOf(600L, 1800L, 3500L, 5500L, 8000L)
        for (i in delays.indices) {
            mainHandler.postDelayed({
                if (finished) return@postDelayed
                val towers = scanFast(context)
                android.util.Log.d("CellTower", "poll @${delays[i]}ms -> ${towers.size}")
                for (t in towers) {
                    if (accumulated.add(t.key)) resultList.add(t)
                }
                if (resultList.isNotEmpty()) {
                    finish()
                } else if (i == delays.size - 1) {
                    // 最后仍为空：遍历双卡再扫一次
                    val multi = scanAllSubscriptions(context)
                    for (t in multi) {
                        if (accumulated.add(t.key)) resultList.add(t)
                    }
                    finish()
                }
            }, delays[i])
        }
    }

    /**
     * 阻塞式扫描（保留旧接口）
     */
    fun scan(context: Context): List<CellTowerInfo> {
        android.util.Log.d("CellTower", "=== scan (sync) start ===")
        return scanFast(context)
    }

    /**
     * 快速扫描核心：直接读默认 TelephonyManager 的 allCellInfo + getCellLocation fallback。
     */
    @SuppressLint("MissingPermission")
    private fun scanFast(context: Context): List<CellTowerInfo> {
        val result = mutableListOf<CellTowerInfo>()
        try {
            val tm = context.getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager
            result.addAll(scanWithTelephonyManager(context, tm, -1))
        } catch (e: Exception) {
            android.util.Log.e("CellTower", "scanFast error: ${e.message}")
        }
        val seen = mutableSetOf<String>()
        val final = result.filter { seen.add(it.key) }
        if (final.isNotEmpty()) cacheTowers(context, final)
        return final
    }

    /**
     * 遍历所有 SIM 卡分别读取基站信息（双卡手机某些信息只在副卡对象上能拿到）
     */
    @SuppressLint("MissingPermission")
    private fun scanAllSubscriptions(context: Context): List<CellTowerInfo> {
        val result = mutableListOf<CellTowerInfo>()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return result
        try {
            val sm = context.getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE) as? SubscriptionManager ?: return result
            val subList = sm.activeSubscriptionInfoList
            android.util.Log.d("CellTower", "active subscriptions: ${subList?.size ?: 0}")
            if (subList.isNullOrEmpty()) return result

            val tm = context.getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager
            for (sub in subList) {
                try {
                    val subTm = tm.createForSubscriptionId(sub.subscriptionId)
                    result.addAll(scanWithTelephonyManager(context, subTm, sub.subscriptionId))
                } catch (e: Exception) {
                    android.util.Log.w("CellTower", "scan sub ${sub.subscriptionId} error: ${e.message}")
                }
            }
        } catch (e: Exception) {
            android.util.Log.e("CellTower", "scanAllSubscriptions error: ${e.message}")
        }
        return result
    }

    /**
     * 用指定的 TelephonyManager 实例读取 allCellInfo + getCellLocation。
     */
    @SuppressLint("MissingPermission")
    private fun scanWithTelephonyManager(context: Context, tm: TelephonyManager, subId: Int): List<CellTowerInfo> {
        val result = mutableListOf<CellTowerInfo>()

        val op = tm.networkOperator ?: ""
        val fbMcc = if (op.length >= 3) op.substring(0, 3).toIntOrNull() ?: 460 else 460
        val fbMnc = if (op.length > 3) op.substring(3).toIntOrNull() ?: 0 else 0

        fun mccOf(v: Int) = if (v <= 0 || v == Int.MAX_VALUE) fbMcc else v
        fun mncOf(v: Int) = if (v < 0 || v == Int.MAX_VALUE) fbMnc else v
        fun validLac(v: Int) = v > 0 && v != Int.MAX_VALUE
        fun validCid(v: Int) = v >= 0 && v != Int.MAX_VALUE

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR1) {
            val infos = tm.allCellInfo
            android.util.Log.d("CellTower", "allCellInfo(sub=$subId): ${infos?.size ?: "null"}")

            if (!infos.isNullOrEmpty()) {
                for (info in infos) {
                    android.util.Log.d(
                        "CellTower",
                        "cell info(sub=$subId): ${info.javaClass.simpleName}, registered=${info.isRegistered}"
                    )
                    when (info) {
                        is CellInfoGsm -> {
                            val id = info.cellIdentity
                            if (validLac(id.lac) && validCid(id.cid)) {
                                result.add(
                                    CellTowerInfo(
                                        type = "GSM",
                                        mcc = mccOf(id.mcc),
                                        mnc = mncOf(id.mnc),
                                        lac = id.lac,
                                        cid = id.cid.toLong(),
                                        dbm = info.cellSignalStrength?.dbm,
                                        bsic = if (id.bsic != Int.MAX_VALUE) id.bsic else null,
                                        subscriptionId = subId
                                    )
                                )
                            }
                        }
                        is CellInfoLte -> {
                            val id = info.cellIdentity
                            if (validLac(id.tac) && validCid(id.ci)) {
                                result.add(
                                    CellTowerInfo(
                                        type = "LTE",
                                        mcc = mccOf(id.mcc),
                                        mnc = mncOf(id.mnc),
                                        lac = id.tac,
                                        cid = id.ci.toLong(),
                                        dbm = info.cellSignalStrength?.dbm,
                                        pci = if (id.pci != Int.MAX_VALUE) id.pci else null,
                                        subscriptionId = subId
                                    )
                                )
                            }
                        }
                        is CellInfoWcdma -> {
                            val id = info.cellIdentity
                            if (validLac(id.lac) && validCid(id.cid)) {
                                result.add(
                                    CellTowerInfo(
                                        type = "WCDMA",
                                        mcc = mccOf(id.mcc),
                                        mnc = mncOf(id.mnc),
                                        lac = id.lac,
                                        cid = id.cid.toLong(),
                                        dbm = info.cellSignalStrength?.dbm,
                                        subscriptionId = subId
                                    )
                                )
                            }
                        }
                        is CellInfoNr -> {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                                val id = info.cellIdentity as? android.telephony.CellIdentityNr ?: continue
                                // compileSdk=34 下 CellIdentityNr 的 tac/pci 是 Int?，nci 是 Long?，mcc/mnc 是 String?
                                val tac: Int? = id.getTac()
                                val nci: Long? = id.getNci()
                                val mccStr: String? = id.getMccString()
                                val mncStr: String? = id.getMncString()
                                val pci: Int? = id.getPci()
                                android.util.Log.d(
                                    "CellTower",
                                    "NR(sub=$subId) tac=$tac nci=$nci mcc=$mccStr mnc=$mncStr pci=$pci"
                                )
                                // 5G 的 NCI 是 36 位（最大约 680 亿），不能用 Int.MAX_VALUE 过滤，否则全被丢弃
                                if (tac != null && validLac(tac)
                                    && nci != null && nci >= 0
                                ) {
                                    result.add(
                                        CellTowerInfo(
                                            type = "NR",
                                            mcc = mccStr?.toIntOrNull()?.takeIf { it > 0 && it != Int.MAX_VALUE } ?: fbMcc,
                                            mnc = mncStr?.toIntOrNull()?.takeIf { it >= 0 && it != Int.MAX_VALUE } ?: fbMnc,
                                            lac = tac,
                                            cid = nci,
                                            dbm = info.cellSignalStrength?.dbm,
                                            pci = pci?.takeIf { it != Int.MAX_VALUE },
                                            subscriptionId = subId
                                        )
                                    )
                                }
                            }
                        }
                        else -> {
                            android.util.Log.d("CellTower", "unknown CellInfo type: ${info.javaClass.name}")
                        }
                    }
                }
            }
        }

        if (result.isEmpty()) {
            android.util.Log.d("CellTower", "allCellInfo empty(sub=$subId), trying getCellLocation fallback")
            try {
                val cl = tm.cellLocation
                android.util.Log.d("CellTower", "cellLocation(sub=$subId): $cl")
                if (cl != null) {
                    when (cl) {
                        is android.telephony.gsm.GsmCellLocation -> {
                            if (cl.lac >= 0 && cl.cid >= 0) {
                                result.add(
                                    CellTowerInfo("GSM", fbMcc, fbMnc, cl.lac, cl.cid.toLong(), null, null, null, subId)
                                )
                            }
                        }
                        is android.telephony.cdma.CdmaCellLocation -> {
                            if (cl.baseStationId >= 0) {
                                result.add(
                                    CellTowerInfo("CDMA", fbMcc, fbMnc, cl.networkId, cl.baseStationId.toLong(), null, subscriptionId = subId)
                                )
                            }
                        }
                        else -> {
                            android.util.Log.d("CellTower", "cellLocation type: ${cl.javaClass.name}")
                        }
                    }
                }
            } catch (e: Exception) {
                android.util.Log.e("CellTower", "getCellLocation fallback error: ${e.message}")
            }
        }
        return result
    }

    /**
     * 生成一段当前环境与权限的诊断文本，供失败时展示。
     */
    @SuppressLint("MissingPermission")
    private fun diagnose(context: Context): String {
        val sb = StringBuilder()
        try {
            val fineLoc = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
            val phoneState = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED
            sb.append("定位权限=$fineLoc, 电话权限=$phoneState。 ")

            val lm = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
            val locEnabled = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) lm.isLocationEnabled else true
            sb.append("位置开关=$locEnabled。 ")

            val tm = context.getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager
            val op = tm.networkOperator
            sb.append("运营商=$op, 数据状态=${tm.dataState}, 通话状态=${tm.callState}。 ")

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR1) {
                val infos = tm.allCellInfo
                sb.append("allCellInfo=${infos?.size ?: "null"}。 ")
                if (!infos.isNullOrEmpty()) {
                    val typeCount = mutableMapOf<String, Int>()
                    for (info in infos) {
                        val name = info.javaClass.simpleName
                        typeCount[name] = (typeCount[name] ?: 0) + 1
                    }
                    sb.append("类型分布=${typeCount.entries.joinToString(",") { "${it.key}=${it.value}" }}。 ")
                }
            }
            val cl = tm.cellLocation
            sb.append("cellLocation=${cl?.javaClass?.simpleName ?: "null"}。 ")

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                val sm = context.getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE) as? SubscriptionManager
                val subs = sm?.activeSubscriptionInfoList
                sb.append("SIM卡数=${subs?.size ?: "?"}。 ")
            }
        } catch (e: Exception) {
            sb.append("诊断异常：${e.message}")
        }
        return sb.toString()
    }

    /**
     * 缓存扫描到的基站数据
     */
    private fun cacheTowers(context: Context, towers: List<CellTowerInfo>) {
        try {
            val prefs = context.getSharedPreferences("ghost_cell_tower_cache", Context.MODE_PRIVATE)
            val jsonArray = org.json.JSONArray()
            towers.forEach { tower ->
                val obj = org.json.JSONObject().apply {
                    put("type", tower.type)
                    put("mcc", tower.mcc)
                    put("mnc", tower.mnc)
                    put("lac", tower.lac)
                    put("cid", tower.cid)
                    put("dbm", tower.dbm ?: -85)
                    tower.pci?.let { put("pci", it) }
                    tower.bsic?.let { put("bsic", it) }
                }
                jsonArray.put(obj)
            }
            prefs.edit().putString("cached_towers", jsonArray.toString()).apply()
            android.util.Log.d("CellTower", "cached ${towers.size} towers")
        } catch (e: Exception) {
            android.util.Log.e("CellTower", "cacheTowers error: ${e.message}")
        }
    }

    /**
     * 查询基站坐标（通过服务器转发勾贝 API）
     * 回调在主线程执行：(lat, lng) 查询失败时为 (null, null)
     */
    fun queryLocation(context: Context, tower: CellTowerInfo, callback: (Double?, Double?) -> Unit) {
        Thread {
            var lat: Double? = null
            var lng: Double? = null
            try {
                // 通过服务器转发，避免移动端直接访问勾贝
                val apiBase = "https://agent.eake.cn/wp-content/ghostlocation-cell-proxy.php"
                val url = "$apiBase?mcc=${tower.mcc}&mnc=${tower.mnc}" +
                        "&lac=${tower.lac}&ci=${tower.cid}"
                val conn = URL(url).openConnection() as HttpURLConnection
                conn.connectTimeout = 10000
                conn.readTimeout = 10000
                val text = conn.inputStream.bufferedReader().use { it.readText() }
                val json = JSONObject(text)
                // 服务器返回格式: {"errcode":0,"lat":31.123,"lon":121.456,"address":"..."}
                val errcode = json.optInt("errcode", -1)
                if (errcode == 0) {
                    val l = json.optDouble("lat", Double.NaN)
                    val n = json.optDouble("lon", Double.NaN)
                    if (!l.isNaN() && !n.isNaN()) {
                        lat = l
                        lng = n
                    }
                }
            } catch (_: Exception) {
            }
            mainHandler.post { callback(lat, lng) }
        }.start()
    }
}
