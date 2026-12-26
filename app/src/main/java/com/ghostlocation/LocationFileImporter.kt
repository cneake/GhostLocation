package com.ghostlocation

import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.InputStream
import java.io.BufferedReader
import java.io.InputStreamReader

/**
 * 位置文件解析器
 * 支持格式：
 *  1. GPX (.gpx) - GPS Exchange Format
 *  2. KML (.kml) - Keyhole Markup Language（Google Earth / 高德 / 百度）
 *  3. GeoJSON (.json / .geojson)
 *  4. CSV (.csv) - 逗号分隔的经纬度
 *  5. TXT (.txt) - 每行 "lat,lng" 或 "lat,lng,name"
 *
 * 解析结果：List<LocationEntry>
 */
object LocationFileImporter {

    data class LocationEntry(
        val name: String,
        val lat: Double,
        val lng: Double,
        val address: String = ""
    )

    data class ParseResult(
        val locations: List<LocationEntry>,
        val format: String,
        val error: String? = null
    )

    /**
     * 根据文件名后缀选择解析器
     */
    fun parse(input: InputStream, fileName: String): ParseResult {
        val ext = fileName.substringAfterLast('.', "").lowercase()
        return try {
            val content = BufferedReader(InputStreamReader(input, "UTF-8")).use { it.readText() }
            when (ext) {
                "gpx" -> ParseResult(parseGpx(content), "GPX")
                "kml" -> ParseResult(parseKml(content), "KML")
                "json", "geojson" -> ParseResult(parseGeoJson(content), "GeoJSON")
                "csv" -> ParseResult(parseCsv(content), "CSV")
                "txt" -> ParseResult(parseTxt(content), "TXT")
                else -> {
                    // 尝试自动检测
                    val trimmed = content.trim()
                    when {
                        trimmed.startsWith("<?xml") || trimmed.startsWith("<gpx") -> ParseResult(parseGpx(content), "GPX")
                        trimmed.startsWith("{") -> ParseResult(parseGeoJson(content), "GeoJSON")
                        else -> ParseResult(parseCsv(content), "CSV") // 默认按 CSV 解析
                    }
                }
            }
        } catch (e: Exception) {
            ParseResult(emptyList(), ext.uppercase(), "解析失败：${e.message}")
        }
    }

    // ===== GPX 解析 =====
    // <wpt lat="..." lon="..."><name>...</name></wpt>
    // <trkpt lat="..." lon="..."><name>...</name></trkpt>
    // <rtept lat="..." lon="..."><name>...</name></rtept>
    private fun parseGpx(content: String): List<LocationEntry> {
        val result = mutableListOf<LocationEntry>()
        val factory = XmlPullParserFactory.newInstance()
        factory.isNamespaceAware = false
        val parser = factory.newPullParser()
        parser.setInput(content.reader())

        var eventType = parser.eventType
        var currentLat = 0.0
        var currentLng = 0.0
        var currentName = ""
        var currentType = ""

        while (eventType != XmlPullParser.END_DOCUMENT) {
            when (eventType) {
                XmlPullParser.START_TAG -> {
                    val tag = parser.name.lowercase()
                    when (tag) {
                        "wpt", "trkpt", "rtept" -> {
                            currentLat = parser.getAttributeValue(null, "lat")?.toDoubleOrNull() ?: 0.0
                            currentLng = parser.getAttributeValue(null, "lon")?.toDoubleOrNull() ?: 0.0
                            currentName = ""
                            currentType = tag
                        }
                        "name" -> {
                            if (currentType.isNotEmpty()) {
                                currentName = safeNextText(parser)
                            }
                        }
                    }
                }
                XmlPullParser.END_TAG -> {
                    val tag = parser.name.lowercase()
                    if (tag == "wpt" || tag == "trkpt" || tag == "rtept") {
                        if (currentLat != 0.0 || currentLng != 0.0) {
                            result.add(
                                LocationEntry(
                                    name = currentName.ifEmpty { "GPX点 $currentType" },
                                    lat = currentLat,
                                    lng = currentLng,
                                    address = "GPX 导入"
                                )
                            )
                            currentType = ""
                        }
                    }
                }
            }
            eventType = parser.next()
        }
        return result
    }

    private fun safeNextText(parser: XmlPullParser): String {
        return try {
            var text = ""
            if (parser.next() == XmlPullParser.TEXT) {
                text = parser.text ?: ""
                parser.nextTag()
            }
            text.trim()
        } catch (e: Exception) {
            ""
        }
    }

    // ===== KML 解析 =====
    // <Placemark><name>...</name><Point><coordinates>lng,lat[,alt]</coordinates></Point></Placemark>
    // <coordinates> 支持逗号或空格分隔的多点
    private fun parseKml(content: String): List<LocationEntry> {
        val result = mutableListOf<LocationEntry>()
        val factory = XmlPullParserFactory.newInstance()
        factory.isNamespaceAware = false
        val parser = factory.newPullParser()
        parser.setInput(content.reader())

        var eventType = parser.eventType
        var currentName = ""
        var currentCoords = ""
        var inPlacemark = false
        var inPoint = false
        var inLineString = false

        while (eventType != XmlPullParser.END_DOCUMENT) {
            when (eventType) {
                XmlPullParser.START_TAG -> {
                    val tag = parser.name.lowercase()
                    when (tag) {
                        "placemark" -> inPlacemark = true
                        "point" -> inPoint = true
                        "linestring" -> inLineString = true
                        "name" -> if (inPlacemark) currentName = safeNextText(parser)
                        "coordinates" -> if (inPlacemark && (inPoint || inLineString)) currentCoords = safeNextText(parser)
                    }
                }
                XmlPullParser.END_TAG -> {
                    val tag = parser.name.lowercase()
                    when (tag) {
                        "placemark" -> {
                            // 解析坐标
                            parseKmlCoordinates(currentCoords, currentName, "KML")?.forEach { result.add(it) }
                            currentName = ""
                            currentCoords = ""
                            inPlacemark = false
                        }
                        "point" -> inPoint = false
                        "linestring" -> inLineString = false
                    }
                }
            }
            eventType = parser.next()
        }
        return result
    }

    /**
     * 解析 KML 坐标串
     * 单点：lng,lat[,alt]
     * 线/多点：lng1,lat1 lng2,lat2 ...
     */
    private fun parseKmlCoordinates(coordStr: String, name: String, address: String): List<LocationEntry>? {
        if (coordStr.isBlank()) return null
        val coords = coordStr.trim().split(Regex("[\\s,]+"))
        val result = mutableListOf<LocationEntry>()
        var i = 0
        var index = 0
        while (i + 1 < coords.size) {
            val lng = coords[i].toDoubleOrNull()
            val lat = coords[i + 1].toDoubleOrNull()
            if (lng != null && lat != null && lat in -90.0..90.0 && lng in -180.0..180.0) {
                result.add(
                    LocationEntry(
                        name = if (index == 0) name.ifEmpty { "KML 点" } else "$name #$index",
                        lat = lat,
                        lng = lng,
                        address = address
                    )
                )
                index++
            }
            i += 3 // lng, lat, alt
        }
        return result.ifEmpty { null }
    }

    // ===== GeoJSON 解析 =====
    // {"type":"FeatureCollection","features":[
    //   {"type":"Feature","geometry":{"type":"Point","coordinates":[lng,lat]},"properties":{"name":"..."}},
    //   {"type":"Feature","geometry":{"type":"LineString","coordinates":[[lng,lat],[lng,lat]]}, ...}
    // ]}
    private fun parseGeoJson(content: String): List<LocationEntry> {
        val result = mutableListOf<LocationEntry>()
        val root = JSONObject(content)
        val features = when (root.optString("type")) {
            "FeatureCollection" -> root.optJSONArray("features")
            "Feature" -> JSONArray().put(root)
            else -> null
        } ?: return emptyList()

        for (i in 0 until features.length()) {
            val feature = features.optJSONObject(i) ?: continue
            val geometry = feature.optJSONObject("geometry") ?: continue
            val properties = feature.optJSONObject("properties")
            val name = properties?.optString("name", "")?.takeIf { it.isNotEmpty() }
                ?: properties?.optString("title", "")
                ?: ""

            when (geometry.optString("type")) {
                "Point" -> {
                    val coords = geometry.optJSONArray("coordinates") ?: continue
                    val lng = coords.optDouble(0, Double.NaN)
                    val lat = coords.optDouble(1, Double.NaN)
                    if (!lat.isNaN() && !lng.isNaN()) {
                        result.add(LocationEntry(
                            name = name.ifEmpty { "GeoJSON 点" },
                            lat = lat,
                            lng = lng,
                            address = "GeoJSON 导入"
                        ))
                    }
                }
                "LineString", "MultiPoint" -> {
                    val coords = geometry.optJSONArray("coordinates") ?: continue
                    for (j in 0 until coords.length()) {
                        val pt = coords.optJSONArray(j) ?: continue
                        val lng = pt.optDouble(0, Double.NaN)
                        val lat = pt.optDouble(1, Double.NaN)
                        if (!lat.isNaN() && !lng.isNaN()) {
                            result.add(LocationEntry(
                                name = if (j == 0) name.ifEmpty { "GeoJSON 点" } else "$name #$j",
                                lat = lat,
                                lng = lng,
                                address = "GeoJSON 导入"
                            ))
                        }
                    }
                }
            }
        }
        return result
    }

    // ===== CSV 解析 =====
    // 表头（可选）：name,lat,lng,address
    // 行：name,lat,lng,address 或 lat,lng,name
    private fun parseCsv(content: String): List<LocationEntry> {
        val result = mutableListOf<LocationEntry>()
        val lines = content.lines().filter { it.isNotBlank() }
        if (lines.isEmpty()) return emptyList()

        var hasHeader = false
        var latCol = 0
        var lngCol = 1
        var nameCol = -1
        var addrCol = -1

        // 检测表头
        val firstLine = lines[0].trim()
        if (firstLine.lowercase().contains("lat") || firstLine.lowercase().contains("lng") ||
            firstLine.lowercase().contains("longitude") || firstLine.lowercase().contains("latitude")) {
            hasHeader = true
            val cols = splitCsvLine(firstLine)
            cols.forEachIndexed { idx, col ->
                when (col.lowercase().trim()) {
                    "lat", "latitude" -> latCol = idx
                    "lng", "lon", "longitude" -> lngCol = idx
                    "name", "title" -> nameCol = idx
                    "address", "addr" -> addrCol = idx
                }
            }
        }

        val startIdx = if (hasHeader) 1 else 0
        for (i in startIdx until lines.size) {
            val cols = splitCsvLine(lines[i])
            if (cols.size < 2) continue
            try {
                val lat = cols[latCol].trim().toDoubleOrNull()
                val lng = cols[lngCol].trim().toDoubleOrNull()
                if (lat == null || lng == null) continue
                if (lat !in -90.0..90.0 || lng !in -180.0..180.0) continue
                val name = if (nameCol >= 0 && cols.size > nameCol) cols[nameCol].trim() else "CSV 点 ${i + 1}"
                val addr = if (addrCol >= 0 && cols.size > addrCol) cols[addrCol].trim() else "CSV 导入"
                result.add(LocationEntry(
                    name = name.ifEmpty { "CSV 点 ${i + 1}" },
                    lat = lat,
                    lng = lng,
                    address = addr
                ))
            } catch (_: Exception) {}
        }
        return result
    }

    /**
     * 简单 CSV 解析（支持双引号）
     */
    private fun splitCsvLine(line: String): List<String> {
        val result = mutableListOf<String>()
        var cur = StringBuilder()
        var inQuotes = false
        for (c in line) {
            when {
                c == '"' -> inQuotes = !inQuotes
                c == ',' && !inQuotes -> {
                    result.add(cur.toString())
                    cur = StringBuilder()
                }
                else -> cur.append(c)
            }
        }
        result.add(cur.toString())
        return result
    }

    // ===== TXT 解析 =====
    // 每行："lat,lng" 或 "lat,lng,name" 或 "name,lat,lng"
    // 支持 # 开头的注释
    private fun parseTxt(content: String): List<LocationEntry> {
        val result = mutableListOf<LocationEntry>()
        content.lines().forEachIndexed { idx, line ->
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith("//")) return@forEachIndexed
            val parts = trimmed.split(",").map { it.trim() }
            if (parts.size < 2) return@forEachIndexed
            // 尝试两种顺序
            val lat1 = parts[0].toDoubleOrNull()
            val lng1 = parts[1].toDoubleOrNull()
            if (lat1 != null && lng1 != null && lat1 in -90.0..90.0 && lng1 in -180.0..180.0) {
                result.add(LocationEntry(
                    name = if (parts.size >= 3) parts[2] else "TXT 点 ${idx + 1}",
                    lat = lat1,
                    lng = lng1,
                    address = "TXT 导入"
                ))
            }
        }
        return result
    }
}