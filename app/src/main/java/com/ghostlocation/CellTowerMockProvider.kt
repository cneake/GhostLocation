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
 * 基站模拟数据 ContentProvider
 * 允许目标 App 通过查询获取伪造的基站数据
 * 
 * URI: content://com.ghostlocation.celltower/mock
 * 
 * NoRoot 模式下，通过此 Provider 向目标 App 提供虚拟基站数据
 */
class CellTowerMockProvider : ContentProvider() {

    companion object {
        const val AUTHORITY = "com.ghostlocation.celltower"
        const val PATH_MOCK = "mock"
        val CONTENT_URI: Uri = Uri.parse("content://$AUTHORITY/$PATH_MOCK")
        
        private const val PREFS_NAME = "ghost_cell_tower_mock"
        private const val KEY_MOCK_ENABLED = "mock_enabled"
        private const val KEY_MOCK_DATA = "mock_data"
        
        private const val TAG = "CellTowerMock"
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
        
        // 检查是否启用了基站模拟
        if (!prefs.getBoolean(KEY_MOCK_ENABLED, false)) {
            Log.d(TAG, "mock not enabled, return empty")
            return createEmptyCursor()
        }
        
        // 获取模拟的基站数据
        val mockDataJson = prefs.getString(KEY_MOCK_DATA, "[]") ?: "[]"
        return createCursorFromJson(mockDataJson)
    }

    override fun getType(uri: Uri): String? = "vnd.android.cursor.dir/vnd.ghostlocation.celltower"

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<String>?): Int = 0

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<String>?): Int = 0

    private fun createEmptyCursor(): Cursor {
        return MatrixCursor(arrayOf(
            "type", "mcc", "mnc", "lac", "cid", "dbm", "pci", "bsic"
        ))
    }

    private fun createCursorFromJson(jsonStr: String): Cursor {
        val cursor = MatrixCursor(arrayOf(
            "type", "mcc", "mnc", "lac", "cid", "dbm", "pci", "bsic"
        ))
        
        try {
            val array = JSONArray(jsonStr)
            for (i in 0 until array.length()) {
                val obj = array.getJSONObject(i)
                cursor.addRow(arrayOf(
                    obj.optString("type", ""),
                    obj.optInt("mcc", 0),
                    obj.optInt("mnc", 0),
                    obj.optInt("lac", 0),
                    obj.optLong("cid", 0L),
                    obj.optInt("dbm", -85),
                    obj.optInt("pci", 0),
                    obj.optInt("bsic", 0)
                ))
            }
        } catch (e: Exception) {
            Log.e(TAG, "parse json error: ${e.message}")
        }
        
        return cursor
    }

    /**
     * 静态方法：设置模拟基站数据
     */
    object MockManager {
        
        fun enableMock(context: Context, towers: List<CellTowerInfo>) {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val jsonArray = JSONArray()
            
            towers.forEach { tower ->
                val obj = JSONObject().apply {
                    put("type", tower.type)
                    put("mcc", tower.mcc)
                    put("mnc", tower.mnc)
                    put("lac", tower.lac)
                    put("cid", tower.cid)
                    put("dbm", tower.dbm ?: -85)
                    put("pci", tower.pci ?: 0)
                    put("bsic", tower.bsic ?: 0)
                }
                jsonArray.put(obj)
            }
            
            prefs.edit()
                .putBoolean(KEY_MOCK_ENABLED, true)
                .putString(KEY_MOCK_DATA, jsonArray.toString())
                .apply()
            
            Log.d(TAG, "enableMock with ${towers.size} towers")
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

        /** 读取当前已应用的模拟基站列表（用于设置页开关复用） */
        fun getMockTowers(context: Context): List<CellTowerInfo> {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val json = prefs.getString(KEY_MOCK_DATA, "[]") ?: "[]"
            val towers = mutableListOf<CellTowerInfo>()
            try {
                val array = JSONArray(json)
                for (i in 0 until array.length()) {
                    val obj = array.getJSONObject(i)
                    towers.add(
                        CellTowerInfo(
                            type = obj.optString("type", "LTE"),
                            mcc = obj.optInt("mcc", 460),
                            mnc = obj.optInt("mnc", 0),
                            lac = obj.optInt("lac", 0),
                            cid = obj.optLong("cid", 0L),
                            dbm = obj.optInt("dbm", -85),
                            pci = if (obj.has("pci")) obj.optInt("pci") else null,
                            bsic = if (obj.has("bsic")) obj.optInt("bsic") else null
                        )
                    )
                }
            } catch (e: Exception) {
                Log.e(TAG, "getMockTowers parse error: ${e.message}")
            }
            return towers
        }

        fun getMockCount(context: Context): Int = getMockTowers(context).size
    }
}
