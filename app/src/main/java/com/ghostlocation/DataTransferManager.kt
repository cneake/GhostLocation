package com.ghostlocation

import android.content.ContentValues
import android.content.Context
import android.content.ContentUris
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 数据导出 / 导入（文件级，人性化操作）
 *
 * - 导出：把全部已存位置写成 JSON 文件，放到公共「下载 / GhostLocation」目录，
 *         用户用文件管理器就能看到、能拷走、能发给别人。
 * - 导入：自动扫描该目录，列出所有备份文件供选择；重装 App 后点「数据导入」
 *         即可自动发现之前的备份并恢复。
 * - 兼容：Android 10(API 29)+ 走 MediaStore（免权限、卸载不删）；
 *         更低版本回退到 App 私有外部目录（免权限，但卸载会删）。
 *
 * 导出/导入格式保持一致，均为 JSON 数组，每项 4 字段：
 *   { "name": "...", "address": "...", "latitude": 0.0, "longitude": 0.0 }
 * id / createdAt / detailAddress 在导入时重新生成（detailAddress 用 address 兜底）。
 */
object DataTransferManager {

    private const val DIR_NAME = "GhostLocation"
    private const val FILE_PREFIX = "ghostlocation_backup_"
    private const val MIME_TYPE = "application/json"

    /** 扫描到的一个备份文件 */
    data class BackupFile(
        val uri: Uri,
        val name: String,
        val modified: Long
    )

    /** 导出目录（供 UI 提示路径用） */
    fun exportDirDescription(): String = "下载 / $DIR_NAME"

    /** 导出结果：写好的 Uri + 文件名（UI 提示用） */
    data class ExportResult(val uri: Uri, val fileName: String)

    /**
     * 导出全部位置到备份文件。
     * @return ExportResult；无数据或写入失败返回 null
     */
    fun exportToFile(context: Context): ExportResult? {
        val locations = LocationStorage.getAllLocations(context)
        if (locations.isEmpty()) return null

        val arr = JSONArray()
        locations.forEach { loc ->
            arr.put(JSONObject().apply {
                put("name", loc.name)
                put("address", loc.address)
                put("latitude", loc.latitude)
                put("longitude", loc.longitude)
            })
        }
        val json = arr.toString(2)

        val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date())
        val fileName = "$FILE_PREFIX$ts.json"

        val uri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            writeViaMediaStore(context, fileName, json)
        } else {
            writeViaPrivateDir(context, fileName, json)
        } ?: return null

        return ExportResult(uri, fileName)
    }

    /** Android 10+：走 MediaStore 写入公共「下载 / GhostLocation」，免权限且卸载保留 */
    private fun writeViaMediaStore(context: Context, fileName: String, json: String): Uri? {
        return try {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                put(MediaStore.Downloads.MIME_TYPE, MIME_TYPE)
                put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/$DIR_NAME")
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return null
            resolver.openOutputStream(uri)?.use { it.write(json.toByteArray(Charsets.UTF_8)) }
            uri
        } catch (e: Exception) {
            android.util.Log.w("DataTransfer", "export via MediaStore failed: ${e.message}")
            null
        }
    }

    /** 低版本回退：写 App 私有外部目录，免权限（卸载会删，但低版本设备极少） */
    private fun writeViaPrivateDir(context: Context, fileName: String, json: String): Uri? {
        return try {
            val base = context.getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS) ?: return null
            val dir = File(base, DIR_NAME).apply { if (!exists()) mkdirs() }
            val file = File(dir, fileName)
            FileOutputStream(file).use { it.write(json.toByteArray(Charsets.UTF_8)) }
            Uri.fromFile(file)
        } catch (e: Exception) {
            android.util.Log.w("DataTransfer", "export via private dir failed: ${e.message}")
            null
        }
    }

    /**
     * 扫描备份目录，返回按时间倒序（最新在前）的备份文件列表。
     * 只认 FILE_PREFIX 开头、.json 结尾的文件，避免误列用户其它文件。
     */
    fun scanBackups(context: Context): List<BackupFile> {
        val result = mutableListOf<BackupFile>()
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val projection = arrayOf(
                    MediaStore.Downloads._ID,
                    MediaStore.Downloads.DISPLAY_NAME,
                    MediaStore.Downloads.DATE_MODIFIED
                )
                val selection = "${MediaStore.Downloads.RELATIVE_PATH} LIKE ?"
                val args = arrayOf("%${Environment.DIRECTORY_DOWNLOADS}/$DIR_NAME%")
                val sortOrder = "${MediaStore.Downloads.DATE_MODIFIED} DESC"
                context.contentResolver.query(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    projection, selection, args, sortOrder
                )?.use { c ->
                    val idCol = c.getColumnIndexOrThrow(MediaStore.Downloads._ID)
                    val nameCol = c.getColumnIndexOrThrow(MediaStore.Downloads.DISPLAY_NAME)
                    val dateCol = c.getColumnIndexOrThrow(MediaStore.Downloads.DATE_MODIFIED)
                    while (c.moveToNext()) {
                        val name = c.getString(nameCol) ?: continue
                        if (!name.startsWith(FILE_PREFIX) || !name.endsWith(".json")) continue
                        val id = c.getLong(idCol)
                        val uri = ContentUris.withAppendedId(
                            MediaStore.Downloads.EXTERNAL_CONTENT_URI, id
                        )
                        val modified = c.getLong(dateCol) * 1000L
                        result.add(BackupFile(uri, name, modified))
                    }
                }
            } else {
                val base = context.getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS)
                    ?: return emptyList()
                val dir = File(base, DIR_NAME)
                dir.listFiles()
                    ?.filter { it.name.startsWith(FILE_PREFIX) && it.name.endsWith(".json") }
                    ?.sortedByDescending { it.lastModified() }
                    ?.forEach { result.add(BackupFile(Uri.fromFile(it), it.name, it.lastModified())) }
            }
        } catch (e: Exception) {
            android.util.Log.w("DataTransfer", "scan failed: ${e.message}")
        }
        return result
    }

    /**
     * 从指定备份文件导入，追加到现有列表（不覆盖）。
     * @return Pair(成功导入条数, 跳过条数)
     */
    fun importFromUri(context: Context, uri: Uri): Pair<Int, Int> {
        var skipped = 0
        return try {
            val raw = context.contentResolver.openInputStream(uri)
                ?.use { it.readBytes() }
                ?.toString(Charsets.UTF_8)
                ?: return Pair(0, 0)

            val arr = JSONArray(raw)
            val list = ArrayList<Triple<String, Pair<Double, Double>, String>>()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i)
                if (obj == null) { skipped++; continue }
                val name = obj.optString("name", "").trim()
                if (name.isEmpty()) { skipped++; continue }
                val lat = obj.optDouble("latitude", Double.NaN)
                val lng = obj.optDouble("longitude", Double.NaN)
                if (lat.isNaN() || lng.isNaN()) { skipped++; continue }
                val address = obj.optString("address", "").trim()
                list.add(Triple(name, Pair(lat, lng), address))
            }
            if (list.isEmpty()) return Pair(0, skipped)
            val added = LocationStorage.addLocations(context, list)
            Pair(added, skipped + (list.size - added).coerceAtLeast(0))
        } catch (e: Exception) {
            android.util.Log.w("DataTransfer", "import failed: ${e.message}")
            Pair(0, skipped)
        }
    }
}
