package com.ghostlocation

import android.Manifest
import android.annotation.SuppressLint
import androidx.appcompat.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.net.ConnectivityManager
import android.os.Bundle
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import java.io.ByteArrayInputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * 选点位地图页（WebView + Leaflet）
 * 瓦片：高德 Web 瓦片，逆地理：Nominatim
 */
class MapPickerActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private lateinit var tvCoords: TextView
    private lateinit var tvAddress: TextView
    private lateinit var tvOffline: TextView
    private lateinit var searchBar: LinearLayout
    private lateinit var etSearch: EditText

    private var selectedLat: Double = 0.0
    private var selectedLng: Double = 0.0
    private var selectedAddress: String = ""
    private var reverseGeocodeToken: Int = 0

    companion object {
        const val EXTRA_LAT = "extra_lat"
        const val EXTRA_LNG = "extra_lng"
        const val EXTRA_ADDR = "extra_addr"
        const val REQUEST_CODE = 1001
        // 高德 Web 服务 Key（与地图搜索同 Key）；用于点击拾取后的逆地理编码，国内比 Nominatim 可靠
        const val AMAP_KEY = "ab7ca02c8bff05b28c38a9a0e308d7f0"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_map_picker)

        initViews()
        initWebView()
        initListeners()
    }

    override fun onResume() {
        super.onResume()
        if (::webView.isInitialized) {
            syncMockLocationToMap()
            updateOfflineBanner()
        }
    }

    /** 网络可用性判断 */
    @SuppressLint("MissingPermission")
    private fun isNetworkAvailable(): Boolean {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val active = cm.activeNetworkInfo
        return active != null && active.isConnected
    }

    /** 离线（飞行模式/无网络）时显示提示条，避免灰屏让用户误以为崩溃 */
    private fun updateOfflineBanner() {
        if (!::tvOffline.isInitialized) return
        val offline = !isNetworkAvailable()
        tvOffline.visibility = if (offline) View.VISIBLE else View.GONE
    }

    /** 同步当前模拟位置到地图中心 */
    private fun syncMockLocationToMap() {
        val cfgPrefs = getSharedPreferences("location_config", Context.MODE_PRIVATE)
        val isSimulating = cfgPrefs.getBoolean("enabled", false)
        val mockLat = cfgPrefs.getFloat("lat", 0f).toDouble()
        val mockLng = cfgPrefs.getFloat("lng", 0f).toDouble()
        if (isSimulating && mockLat != 0.0 && mockLng != 0.0) {
            // 存储坐标为 WGS-84，地图瓦片为 GCJ-02，转换后传入
            val gcj = wgsToGcj(mockLat, mockLng)
            webView.evaluateJavascript("window.centerTo(${gcj.first},${gcj.second},14)", null)
        }
    }

    private fun initViews() {
        webView = findViewById(R.id.web_view)
        tvCoords = findViewById(R.id.tv_selected_coords)
        tvAddress = findViewById(R.id.tv_selected_address)
        tvOffline = findViewById(R.id.tv_offline)
        searchBar = findViewById(R.id.search_bar)
        etSearch = findViewById(R.id.et_search)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun initWebView() {
        webView.apply {
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                allowFileAccess = true
                loadWithOverviewMode = true
                useWideViewPort = true
                builtInZoomControls = false
                displayZoomControls = false
                // 关闭 WebView 内置页面缩放，双指捏合交给 map.html 的自定义手势处理（避免整页被缩放）
                setSupportZoom(false)
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.LOLLIPOP) {
                    mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                }
            }
            isClickable = true
            isFocusable = true
            isFocusableInTouchMode = true
            requestFocus()
            // 多指/拖拽时禁止父布局拦截，确保捏合缩放和平移手势完整交给 WebView 内的 JS 处理
            setOnTouchListener { v, event ->
                if (event.pointerCount > 1) {
                    v.parent.requestDisallowInterceptTouchEvent(true)
                }
                false
            }
            webChromeClient = WebChromeClient()
            webViewClient = object : android.webkit.WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    centerToCurrentOrLast()
                    applyDefaultMapSource()
                    updateOfflineBanner()
                    if (!isNetworkAvailable()) {
                        Toast.makeText(this@MapPickerActivity,
                            "飞行模式/离线：已浏览过的地图区域仍可显示", Toast.LENGTH_SHORT).show()
                    }
                }

                // 拦截地图瓦片请求：有网时落盘缓存，离线时回放已浏览区域（解决飞行模式灰屏）
                override fun shouldInterceptRequest(
                    view: WebView?,
                    request: WebResourceRequest
                ): WebResourceResponse? {
                    val url = request.url.toString()
                    if (TileCache.isTileUrl(url)) {
                        return TileCache.load(this@MapPickerActivity, url)
                    }
                    return null
                }

                // 兼容旧 API（部分机型仍走此重载）
                override fun shouldInterceptRequest(
                    view: WebView?,
                    url: String
                ): WebResourceResponse? {
                    if (TileCache.isTileUrl(url)) {
                        return TileCache.load(this@MapPickerActivity, url)
                    }
                    return null
                }
            }
            addJavascriptInterface(MapJSInterface(), "AndroidInterface")
            loadUrl("file:///android_asset/map.html")
        }
    }

    /** 页面加载完成后居中：模拟位置 → 上次选中位置 → GPS真实 → 北京兜底 */
    @SuppressLint("MissingPermission")
    private fun centerToCurrentOrLast() {
        val cfgPrefs = getSharedPreferences("location_config", Context.MODE_PRIVATE)
        val isSimulating = cfgPrefs.getBoolean("enabled", false)
        val mockLat = cfgPrefs.getFloat("lat", 0f).toDouble()
        val mockLng = cfgPrefs.getFloat("lng", 0f).toDouble()
        if (isSimulating && mockLat != 0.0 && mockLng != 0.0) {
            val gcj = wgsToGcj(mockLat, mockLng)
            webView.evaluateJavascript("window.centerTo(${gcj.first},${gcj.second},14)", null)
            return
        }
        val last = LocationStorage.getCurrentLocation(this)
        if (last != null && last.latitude != 0.0) {
            val gcj = wgsToGcj(last.latitude, last.longitude)
            webView.evaluateJavascript("window.centerTo(${gcj.first},${gcj.second},14)", null)
            return
        }
        val lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val gpsLoc = lm.getLastKnownLocation(LocationManager.GPS_PROVIDER)
        val netLoc = lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)
        val loc = gpsLoc ?: netLoc
        if (loc != null) {
            val gcj = wgsToGcj(loc.latitude, loc.longitude)
            webView.evaluateJavascript("window.centerTo(${gcj.first},${gcj.second},14)", null)
            return
        }
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
            lm.requestSingleUpdate(LocationManager.GPS_PROVIDER, object : LocationListener {
                override fun onLocationChanged(l: Location) {
                    val gcj = wgsToGcj(l.latitude, l.longitude)
                    webView.evaluateJavascript("window.centerTo(${gcj.first},${gcj.second},14)", null)
                    lm.removeUpdates(this)
                }
                override fun onProviderEnabled(p: String) {}
                override fun onProviderDisabled(p: String) {}
                @Deprecated("Deprecated in Java")
                override fun onStatusChanged(p: String?, s: Int, extras: Bundle?) {}
            }, Looper.getMainLooper())
        }
    }

    private fun initListeners() {
        findViewById<View>(R.id.btn_back).setOnClickListener { finish() }
        findViewById<View>(R.id.btn_search).setOnClickListener {
            searchBar.visibility = View.VISIBLE
            etSearch.requestFocus()
        }
        findViewById<View>(R.id.btn_search_close).setOnClickListener {
            searchBar.visibility = View.GONE
            etSearch.setText("")
        }
        findViewById<View>(R.id.btn_search_confirm).setOnClickListener {
            val query = etSearch.text.toString().trim()
            if (query.isNotEmpty()) {
                searchBar.visibility = View.GONE
                doSearch(query)
            }
        }
        findViewById<View>(R.id.fab_locate).setOnClickListener {
            webView.loadUrl("javascript: if(window.autoLocate){window.autoLocate();}")
        }
        findViewById<View>(R.id.btn_confirm).setOnClickListener {
            if (selectedLat == 0.0 && selectedLng == 0.0) {
                Toast.makeText(this, "请先在地图上点击选点", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val intent = Intent().apply {
                putExtra(EXTRA_LAT, selectedLat)
                putExtra(EXTRA_LNG, selectedLng)
                putExtra(EXTRA_ADDR, selectedAddress)
            }
            setResult(RESULT_OK, intent)
            finish()
        }
        val chips = listOf(
            R.id.chip_gaode_vec to 0,
            R.id.chip_gaode_sat to 1,
            R.id.chip_qq_vec to 2,
            R.id.chip_qq_sat to 3,
            R.id.chip_baidu to 4,
            R.id.chip_osm to 5
        )
        chips.forEach { (chipId, index) ->
            findViewById<View>(chipId).setOnClickListener {
                webView.evaluateJavascript("switchTileSource($index)", null)
                chips.forEach { (id, _) ->
                    findViewById<View>(id).isSelected = (id == chipId)
                }
                Toast.makeText(this, "已切换", Toast.LENGTH_SHORT).show()
            }
        }
        // 默认高亮设置页选中的底图（最终底图在 onPageFinished 中通过 switchTileSource 应用）
        val defaultIndex = getSharedPreferences("ghost_settings", Context.MODE_PRIVATE)
            .getInt("default_map", 0).coerceIn(0, 5)
        chips.firstOrNull { it.second == defaultIndex }?.let { (chipId, _) ->
            findViewById<View>(chipId).isSelected = true
        }
    }

    /** 应用设置页持久化的默认底图：切换到 ghost_settings.default_map 对应的源，并高亮对应 chip */
    private fun applyDefaultMapSource() {
        val index = getSharedPreferences("ghost_settings", Context.MODE_PRIVATE)
            .getInt("default_map", 0).coerceIn(0, 5)
        webView.evaluateJavascript("switchTileSource($index)", null)
        val chips = listOf(
            R.id.chip_gaode_vec to 0,
            R.id.chip_gaode_sat to 1,
            R.id.chip_qq_vec to 2,
            R.id.chip_qq_sat to 3,
            R.id.chip_baidu to 4,
            R.id.chip_osm to 5
        )
        if (index in chips.indices) {
            chips.forEach { (id, _) -> findViewById<View>(id).isSelected = (id == chips[index].first) }
        }
    }

    /** 网页调用的 JavaScript 接口 */
    inner class MapJSInterface {
        @JavascriptInterface
        fun onLocationSelected(lat: String, lng: String, addr: String, gcjLat: String, gcjLng: String) {
            android.util.Log.i("GL", "onLocationSelected called: lat=$lat, lng=$lng, addr=$addr, gcjLat=$gcjLat, gcjLng=$gcjLng")
            runOnUiThread {
                val wgsLat = lat.toDoubleOrNull()
                val wgsLng = lng.toDoubleOrNull()
                android.util.Log.i("GL", "Parsed: wgsLat=$wgsLat, wgsLng=$wgsLng")
                if (wgsLat == null || wgsLng == null) {
                    android.util.Log.w("GL", "Parse failed, returning")
                    return@runOnUiThread
                }
                selectedLat = wgsLat
                selectedLng = wgsLng
                tvCoords.text = "坐标: $lat, $lng"
                tvAddress.visibility = View.VISIBLE
                if (addr.isNotEmpty()) {
                    selectedAddress = addr
                    tvAddress.text = addr
                } else {
                    // 点击时 JS 未带地址 → 异步逆地理解析（高德优先，Nominatim 回退）
                    selectedAddress = ""
                    tvAddress.text = "地址解析中..."
                    reverseGeocodeAddress(wgsLat, wgsLng)
                }
            }
        }
    }

    /**
     * 异步逆地理编码：高德 regeo 优先，Nominatim 回退。
     * 用 token 防止旧请求覆盖新选点（快速连续点击时只有最后一次有效）。
     */
    private fun reverseGeocodeAddress(lat: Double, lng: Double) {
        val token = ++reverseGeocodeToken
        Thread {
            // 1. 高德逆地理（WGS-84 → GCJ-02 传入高德 regeo）
            var got = false
            try {
                val gcj = wgsToGcj(lat, lng)
                val url = "https://restapi.amap.com/v3/geocode/regeo?location=${gcj.second},${gcj.first}&output=JSON&key=$AMAP_KEY"
                val conn = java.net.URL(url).openConnection() as java.net.HttpURLConnection
                conn.requestMethod = "GET"
                conn.setRequestProperty("User-Agent", "GhostLocation/1.0")
                conn.connectTimeout = 8000
                conn.readTimeout = 8000
                val body = conn.inputStream.bufferedReader().use { it.readText() }
                conn.disconnect()
                android.util.Log.i("GL", "Amap regeo response: $body")
                val json = org.json.JSONObject(body)
                if (json.optString("status") == "1") {
                    val regeocode = json.optJSONObject("regeocode")
                    if (regeocode != null) {
                        val formatted = regeocode.optString("formatted_address", "")
                        if (formatted.isNotEmpty()) {
                            got = true
                            runOnUiThread {
                                if (token == reverseGeocodeToken) {
                                    selectedAddress = formatted
                                    tvAddress.text = formatted
                                }
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                android.util.Log.w("GL", "Amap regeo failed: ${e.message}")
            }

            // 2. 高德失败 → Nominatim 回退
            if (!got) {
                ReverseGeocoder.reverse(lat, lng) { shortAddr, detailAddr ->
                    val addr = if (detailAddr.isNotEmpty()) detailAddr else shortAddr
                    runOnUiThread {
                        if (token == reverseGeocodeToken) {
                            selectedAddress = addr
                            tvAddress.text = addr.ifEmpty { "地址获取失败" }
                        }
                    }
                }
            }
        }.start()
    }

    /** 地图点击后弹出坐标预览确认弹窗（当前未使用，保留备用） */
    private fun showConfirmPickDialog(wgsLat: String, wgsLng: String, gcjLat: String, gcjLng: String, address: String) {
        val msg = buildString {
            appendLine("WGS-84 坐标:")
            appendLine("  $wgsLat, $wgsLng")
            appendLine()
            appendLine("GCJ-02 坐标:")
            appendLine("  $gcjLat, $gcjLng")
            if (address.isNotEmpty()) {
                appendLine()
                appendLine("地址: $address")
            }
        }
        val dialog = AlertDialog.Builder(this, R.style.Theme_GhostLocation_Dialog)
            .setTitle("📍 确认拾取坐标")
            .setMessage(msg)
            .setPositiveButton("确认拾取") { _, _ ->
                showAddLocationDialog(wgsLat.toDoubleOrNull() ?: 0.0, wgsLng.toDoubleOrNull() ?: 0.0, address)
            }
            .setNegativeButton("取消", null)
            .create()
        DialogStyleHelper.styleDialog(dialog)
        dialog.show()
    }

    /** 地图点击后弹出添加位置确认弹窗 */
    private fun showAddLocationDialog(lat: Double, lng: Double, address: String) {
        val dialogView = LayoutInflater.from(this).inflate(R.layout.dialog_add_location, null)
        val etName = dialogView.findViewById<EditText>(R.id.et_name)
        val etLat = dialogView.findViewById<EditText>(R.id.et_lat)
        val etLng = dialogView.findViewById<EditText>(R.id.et_lng)

        etLat.setText(String.format("%.6f", lat))
        etLng.setText(String.format("%.6f", lng))
        etLat.setTextColor(ContextCompat.getColor(this, R.color.cyan))
        etLng.setTextColor(ContextCompat.getColor(this, R.color.cyan))
        if (address.isNotEmpty()) {
            etName.setText(address)
        }

        val dialog = AlertDialog.Builder(this, R.style.Theme_GhostLocation_Dialog)
            .setTitle("添加位置")
            .setView(dialogView)
            .setPositiveButton("保存") { _, _ ->
                val name = etName.text.toString().trim()
                    .ifEmpty { address.ifEmpty { "地图位置" } }
                val intent = Intent().apply {
                    putExtra(EXTRA_LAT, lat)
                    putExtra(EXTRA_LNG, lng)
                    putExtra(EXTRA_ADDR, address)
                }
                setResult(RESULT_OK, intent)
                finish()
            }
            .setNegativeButton("取消", null)
            .create()
        DialogStyleHelper.styleDialog(dialog)
        dialog.show()
    }

    private fun doSearch(query: String) {
        if (query.isEmpty()) return
        Thread {
            try {
                val encoded = java.net.URLEncoder.encode(query, "UTF-8")
                val url =
                    "https://restapi.amap.com/v3/geocode/geo?address=$encoded&output=JSON&key=ab7ca02c8bff05b28c38a9a0e308d7f0"
                val conn = java.net.URL(url).openConnection() as java.net.HttpURLConnection
                conn.requestMethod = "GET"
                conn.setRequestProperty("User-Agent", "GhostLocation/1.0")
                conn.connectTimeout = 10000
                conn.readTimeout = 10000
                val body = conn.inputStream.bufferedReader().use { it.readText() }
                conn.disconnect()
                val json = org.json.JSONObject(body)
                if (json.optString("status") != "1") {
                    runOnUiThread {
                        Toast.makeText(this@MapPickerActivity, "未找到位置：$query", Toast.LENGTH_SHORT).show()
                    }
                    return@Thread
                }
                val geocodes = json.optJSONArray("geocodes")
                if (geocodes == null || geocodes.length() == 0) {
                    runOnUiThread {
                        Toast.makeText(this@MapPickerActivity, "未找到位置：$query", Toast.LENGTH_SHORT).show()
                    }
                    return@Thread
                }
                val obj = geocodes.getJSONObject(0)
                val location = obj.optString("location", "") // 高德返回 "lng,lat"（GCJ-02）
                val formattedAddress = obj.optString("formatted_address", query)
                val parts = location.split(",")
                val lng = parts.getOrNull(0)?.toDoubleOrNull() ?: 0.0
                val lat = parts.getOrNull(1)?.toDoubleOrNull() ?: 0.0
                if (lat == 0.0 && lng == 0.0) {
                    runOnUiThread {
                        Toast.makeText(this@MapPickerActivity, "解析坐标失败", Toast.LENGTH_SHORT).show()
                    }
                    return@Thread
                }
                // 高德返回 GCJ-02：显示居中用 GCJ，存储转 WGS-84（与地图点击回传坐标系一致）
                val wgs = gcjToWgs(lat, lng)
                runOnUiThread { applySearchResult(wgs.first, wgs.second, lat, lng, formattedAddress) }
            } catch (e: Exception) {
                android.util.Log.e("GL", "search error", e)
                runOnUiThread {
                    Toast.makeText(this@MapPickerActivity, "搜索失败：${e.message}", Toast.LENGTH_SHORT).show()
                }
            }
        }.start()
    }

    /** 写入搜索结果：显示居中用 GCJ(latGcj,lngGcj)，存储用 WGS(latWgs,lngWgs) */
    private fun applySearchResult(
        latWgs: Double, lngWgs: Double, latGcj: Double, lngGcj: Double, address: String
    ) {
        selectedLat = latWgs
        selectedLng = lngWgs
        selectedAddress = address
        tvCoords.text = "坐标: $latWgs, $lngWgs"
        tvAddress.text = address.ifEmpty { "未找到地址" }
        tvAddress.visibility = View.VISIBLE
        webView.evaluateJavascript("window.centerTo($latGcj,$lngGcj,14)", null)
    }

    override fun onBackPressed() {
        if (searchBar.visibility == View.VISIBLE) {
            searchBar.visibility = View.GONE
            etSearch.setText("")
            return
        }
        super.onBackPressed()
    }
}

// ===== WGS-84 -> GCJ-02 坐标转换（文件级函数，不在 class 内） =====

private fun wgsToGcj(lat: Double, lng: Double): Pair<Double, Double> {
    val a = 6378245.0
    val ee = 0.00669342162296594323
    val dLat = tLat(lng - 105.0, lat - 35.0)
    val dLng = tLng(lng - 105.0, lat - 35.0)
    val rad = lat / 180.0 * Math.PI
    val magic = 1.0 - ee * Math.sin(rad) * Math.sin(rad)
    val sqrt = Math.sqrt(magic)
    val newLat = (dLat * 180.0) / ((a * (1.0 - ee)) / (magic * sqrt) * Math.PI)
    val newLng = (dLng * 180.0) / (a / sqrt * Math.cos(rad) * Math.PI)
    return Pair(lat + newLat, lng + newLng)
}

/** GCJ-02 -> WGS-84（wgsToGcj 的逆运算，用于把高德正查结果转回存储坐标系） */
private fun gcjToWgs(lat: Double, lng: Double): Pair<Double, Double> {
    val gcj = wgsToGcj(lat, lng)
    return Pair(lat - (gcj.first - lat), lng - (gcj.second - lng))
}

private fun tLat(x: Double, y: Double): Double {
    var ret = -100.0 + 2.0 * x + 3.0 * y + 0.2 * y * y + 0.1 * x * y + 0.2 * Math.sqrt(Math.abs(x))
    ret += (20.0 * Math.sin(6.0 * x * Math.PI) + 20.0 * Math.sin(2.0 * x * Math.PI)) * 2.0 / 3.0
    ret += (20.0 * Math.sin(y * Math.PI) + 40.0 * Math.sin(y / 3.0 * Math.PI)) * 2.0 / 3.0
    ret += (160.0 * Math.sin(y / 12.0 * Math.PI) + 320.0 * Math.sin(y / 30.0 * Math.PI)) * 2.0 / 3.0
    return ret
}

private fun tLng(x: Double, y: Double): Double {
    var ret = 300.0 + x + 2.0 * y + 0.1 * x * x + 0.1 * x * y + 0.1 * Math.sqrt(Math.abs(x))
    ret += (20.0 * Math.sin(6.0 * x * Math.PI) + 20.0 * Math.sin(2.0 * x * Math.PI)) * 2.0 / 3.0
    ret += (20.0 * Math.sin(x * Math.PI) + 40.0 * Math.sin(x / 3.0 * Math.PI)) * 2.0 / 3.0
    ret += (150.0 * Math.sin(x / 12.0 * Math.PI) + 300.0 * Math.sin(x / 30.0 * Math.PI)) * 2.0 / 3.0
    return ret
}

// ===== 地图瓦片离线缓存（飞行模式/离线时回放已浏览区域，避免灰屏） =====

object TileCache {
    private const val DIR = "map_tiles"
    private const val MAX_SIZE = 80L * 1024 * 1024 // 上限 80MB
    private const val MAX_AGE_MS = 30L * 24 * 60 * 60 * 1000 // 缓存有效期 30 天

    /** 仅拦截高德/OSM 瓦片，其余资源（html/js/css）交给 WebView 默认处理 */
    fun isTileUrl(url: String): Boolean {
        return (url.contains("autonavi.com") && url.contains("appmaptile")) ||
                url.contains("tile.openstreetmap.org")
    }

    /**
     * 返回瓦片响应：命中有效缓存直接回放；否则联网拉取并落盘。
     * 离线且缓存存在（即使已过期）也尽量回放，保证已浏览区域可用。
     */
    @SuppressLint("MissingPermission")
    fun load(context: Context, url: String): WebResourceResponse? {
        val bin = binFile(context, url)
        val mimeFile = mimeFile(context, url)
        val fresh = bin.exists() && (System.currentTimeMillis() - bin.lastModified()) < MAX_AGE_MS
        if (fresh) {
            val mime = readMime(mimeFile)
            return try {
                WebResourceResponse(mime, null, bin.inputStream())
            } catch (e: Exception) {
                null
            }
        }
        // 离线但有过期缓存：回放过期缓存，至少不让地图空白
        if (bin.exists()) {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val net = cm.activeNetworkInfo
            if (net == null || !net.isConnected) {
                val mime = readMime(mimeFile)
                return try {
                    WebResourceResponse(mime, null, bin.inputStream())
                } catch (e: Exception) {
                    null
                }
            }
        }
        // 联网拉取
        return try {
            val conn = URL(url).openConnection() as HttpURLConnection
            conn.connectTimeout = 10000
            conn.readTimeout = 15000
            conn.setRequestProperty("User-Agent", "GhostLocation/1.0")
            conn.connect()
            if (conn.responseCode == 200) {
                val rawMime = conn.contentType ?: "image/png"
                val mime = rawMime.split(";")[0].trim().ifEmpty { "image/png" }
                val bytes = conn.inputStream.use { it.readBytes() }
                conn.disconnect()
                // 落盘缓存
                try {
                    bin.parentFile?.mkdirs()
                    bin.outputStream().use { it.write(bytes) }
                    mimeFile.writeText(mime)
                    trim(context)
                } catch (_: Exception) { /* 缓存失败不影响显示 */ }
                WebResourceResponse(mime, null, ByteArrayInputStream(bytes))
            } else {
                conn.disconnect()
                null
            }
        } catch (e: Exception) {
            // 拉取失败（离线）：回放已有缓存（含过期）
            if (bin.exists()) {
                val mime = readMime(mimeFile)
                return try {
                    WebResourceResponse(mime, null, bin.inputStream())
                } catch (_: Exception) { null }
            }
            null
        }
    }

    private fun readMime(mimeFile: File): String {
        return try {
            if (mimeFile.exists()) mimeFile.readText().trim().ifEmpty { "image/png" } else "image/png"
        } catch (_: Exception) {
            "image/png"
        }
    }

    private fun binFile(context: Context, url: String): File {
        val d = File(context.cacheDir, DIR)
        if (!d.exists()) d.mkdirs()
        val hash = Integer.toHexString(url.hashCode())
        return File(d, "$hash.bin")
    }

    private fun mimeFile(context: Context, url: String): File {
        val d = File(context.cacheDir, DIR)
        if (!d.exists()) d.mkdirs()
        val hash = Integer.toHexString(url.hashCode())
        return File(d, "$hash.mime")
    }

    /** 超出容量时按修改时间从最旧开始清理 */
    private fun trim(context: Context) {
        val d = File(context.cacheDir, DIR)
        val files = d.listFiles() ?: return
        var total = files.sumOf { it.length() }
        if (total <= MAX_SIZE) return
        val bins = files.filter { it.name.endsWith(".bin") }.sortedBy { it.lastModified() }
        for (f in bins) {
            if (total <= MAX_SIZE) break
            total -= f.length()
            f.delete()
            File(d, f.name.removeSuffix(".bin") + ".mime").delete()
        }
    }
}
