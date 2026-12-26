package com.ghostlocation

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject

/**
 * WiFi 模拟数据 ContentProvider
 * 允许目标 App 通过查询获取伪造的 WiFi 指纹
 *
 * URI: content://com.ghostlocation.wifi/mock
 *
 * NoRoot 模式下，通过此 Provider 向目标 App 提供虚拟 WiFi 数据
 */
data class WifiInfo(
    val ssid: String,
    val bssid: String,
    val level: Int,        // dBm
    val frequency: Int,    // MHz
    val capabilities: String
) {
    val key: String get() = bssid.lowercase()
    fun displayName(): String = if (ssid.isBlank()) "(隐藏网络)" else ssid
}

class WifiMockProvider : ContentProvider() {

    companion object {
        const val AUTHORITY = "com.ghostlocation.wifi"
        const val PATH_MOCK = "mock"
        val CONTENT_URI: Uri = Uri.parse("content://$AUTHORITY/$PATH_MOCK")

        private const val PREFS_NAME = "ghost_wifi_mock"
        private const val KEY_MOCK_ENABLED = "mock_enabled"
        private const val KEY_MOCK_DATA = "mock_data"

        private const val TAG = "WifiMock"
    }

    override fun onCreate(): Boolean = true

    override fun query(
        uri: Uri,
        projection: Array<String>?,
        selection: String?,
        selectionArgs: Array<String>?,
        sortOrder: String?
    ): Cursor? {
        Log.d(TAG, "query: $uri")

        val context = context ?: return null
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

        if (!prefs.getBoolean(KEY_MOCK_ENABLED, false)) {
            Log.d(TAG, "mock not enabled, return empty")
            return createEmptyCursor()
        }

        val mockDataJson = prefs.getString(KEY_MOCK_DATA, "[]") ?: "[]"
        return createCursorFromJson(mockDataJson)
    }

    override fun getType(uri: Uri): String? = "vnd.android.cursor.dir/vnd.ghostlocation.wifi"

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<String>?): Int = 0

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<String>?): Int = 0

    private fun createEmptyCursor(): Cursor {
        return MatrixCursor(arrayOf(
            "ssid", "bssid", "level", "frequency", "capabilities"
        ))
    }

    private fun createCursorFromJson(jsonStr: String): Cursor {
        val cursor = MatrixCursor(arrayOf(
            "ssid", "bssid", "level", "frequency", "capabilities"
        ))

        try {
            val array = JSONArray(jsonStr)
            for (i in 0 until array.length()) {
                val obj = array.getJSONObject(i)
                cursor.addRow(arrayOf(
                    obj.optString("ssid", ""),
                    obj.optString("bssid", ""),
                    obj.optInt("level", -50),
                    obj.optInt("frequency", 2400),
                    obj.optString("capabilities", "")
                ))
            }
        } catch (e: Exception) {
            Log.e(TAG, "parse json error: ${e.message}")
        }

        return cursor
    }

    /**
     * 静态方法：设置模拟 WiFi 数据
     */
    object MockManager {

        fun enableMock(context: Context, wifis: List<WifiInfo>) {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val jsonArray = JSONArray()

            wifis.forEach { w ->
                val obj = JSONObject().apply {
                    put("ssid", w.ssid)
                    put("bssid", w.bssid)
                    put("level", w.level)
                    put("frequency", w.frequency)
                    put("capabilities", w.capabilities)
                }
                jsonArray.put(obj)
            }

            prefs.edit()
                .putBoolean(KEY_MOCK_ENABLED, true)
                .putString(KEY_MOCK_DATA, jsonArray.toString())
                .apply()

            Log.d(TAG, "enableMock with ${wifis.size} wifis")
        }

        fun disableMock(context: Context) {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_MOCK_ENABLED, false)
                .apply()
            Log.d(TAG, "disableMock")
        }

        fun isMockEnabled(context: Context): Boolean {
            return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_MOCK_ENABLED, false)
        }

        /** 读取当前已应用的模拟 WiFi 列表（用于设置页开关复用） */
        fun getMockWifis(context: Context): List<WifiInfo> {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val json = prefs.getString(KEY_MOCK_DATA, "[]") ?: "[]"
            val list = mutableListOf<WifiInfo>()
            try {
                val array = JSONArray(json)
                for (i in 0 until array.length()) {
                    val obj = array.getJSONObject(i)
                    list.add(
                        WifiInfo(
                            ssid = obj.optString("ssid", ""),
                            bssid = obj.optString("bssid", ""),
                            level = obj.optInt("level", -50),
                            frequency = obj.optInt("frequency", 2400),
                            capabilities = obj.optString("capabilities", "")
                        )
                    )
                }
            } catch (e: Exception) {
                Log.e(TAG, "getMockWifis parse error: ${e.message}")
            }
            return list
        }

        fun getMockCount(context: Context): Int = getMockWifis(context).size
    }
}
