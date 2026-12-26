# 高德 / 百度 / 腾讯 地图 API 与地址接口整理（GhostLocation 项目可用）

> 用途：把项目里已在用的三家地图凭证 + 地址类接口（地理编码/逆地理编码/POI/行政区）整理成可直接拿去别处调用的清单。
> 所有 key 为项目源码中真实提取值（硬编码在 app 内），勿提交到公开仓库。

---

## 0. 项目里已存在的凭证（真实值，从源码提取）

| 服务 | 凭证 | 用途 | 来源 |
|---|---|---|---|
| 高德 Web 服务 Key | `ab7ca02c8bff05b28c38a9a0e308d7f0` | 逆地理 / 地理编码（后端 HTTP 调用，**已在用**） | `MapPickerActivity.kt:59` `AMAP_KEY` |
| 高德 JS API Key | `ab7ca02c8bff05b28c38a9a0e308d7f0` | 地图显示 / 选点（与 Web 服务同 key） | `map.html:48` `GD_KEY` |
| 百度 JS API AK | `jlCt8vwHZsxQff1TyQnSfRhUvtPGbrr2` | 地图显示 / 选点（仅 JS） | `map.html:47` `BD_KEY` |
| 腾讯 JS API Key | `C3QBZ-RP4CW-FWIRN-YAEWH-GZB7O-ROFIF` | 地图显示 / 选点（仅 JS） | `map.html:46` `QQ_KEY` |

⚠️ **重要坑**：百度 / 腾讯目前在项目里**只有 JS 类 key**，没接它们的 Web 服务（逆地理/地理编码）。
JS key 与 Web 服务 key 在两家控制台里是**不同服务类型**，同一个 key 能否调 Web 接口取决于申请时勾选的服务范围。
→ 若你要拿百度/腾讯做地址解析（Web 服务），先到控制台确认该 key 已开启对应服务，或另申请一个 WebService 专用 key。

---

## 1. JS API（地图显示 / 选点）endpoints

| 厂商 | 加载地址 | 项目里的变量 |
|---|---|---|
| 高德 | `https://webapi.amap.com/maps?v=2.0&key=GD_KEY` | `map.html:185` |
| 百度 | `https://api.map.baidu.com/api?v=3.0&ak=BD_KEY` | `map.html:267` |
| 腾讯 | `https://map.qq.com/api/gljs?v=1.exp&key=QQ_KEY` | `map.html:226` |

---

## 2. Web 服务 · 地址接口（地理编码 / 逆地理编码 / 搜索 / 行政区）

### 高德 `restapi.amap.com/v3`（✅ 已用，key 可用）

- **逆地理编码**（坐标→地址）：
  `GET https://restapi.amap.com/v3/geocode/regeo?location={lng},{lat}&key={AMAP_KEY}&output=JSON&extensions=all`
  项目实测调用：`MapPickerActivity.kt:344`
  `extensions=all` 返回周边 POI；只拿地址用 `base`。
- **地理编码**（地址→坐标）：
  `GET https://restapi.amap.com/v3/geocode/geo?address={地址}&key={AMAP_KEY}&output=JSON`
  项目实测调用：`MapPickerActivity.kt:454`
- 关键字搜索：`GET https://restapi.amap.com/v3/place/text?keywords={词}&city={城市}&key={AMAP_KEY}`
- 周边搜索：`GET https://restapi.amap.com/v3/place/around?location={lng},{lat}&key={AMAP_KEY}`
- 行政区划：`GET https://restapi.amap.com/v3/config/district?keywords={省/市}&subdistrict=1&key={AMAP_KEY}`

### 百度 `api.map.baidu.com`（⚠️ 项目无 Web key，需先确认/另申请）

- **地理编码**（地址→坐标）：
  `GET https://api.map.baidu.com/geocoding/v3/?address={地址}&city={城市}&ak={BD_AK}&output=json`
- **逆地理编码**（坐标→地址）：
  `GET https://api.map.baidu.com/reverse_geocoding/v3/?location={lat},{lng}&ak={BD_AK}&coordtype=gcj02ll&extensions_poi=1`
  `coordtype` 取值：`bd09ll`（默认）/ `gcj02ll` / `wgs84ll`。
- 地点检索：`GET https://api.map.baidu.com/place/v2/search?query={词}&region={城市}&ak={BD_AK}`
- 行政区划：`GET https://api.map.baidu.com/api_region_search/v1/?keyword={省/市}&ak={BD_AK}`
- **服务端注意**：百度 Web 服务在「服务端」类型需加 **SN 签名**（MD5(请求串 + sk)），纯 JS/浏览器调用可不签。

### 腾讯 `apis.map.qq.com/ws`（⚠️ 项目无 Web key，需先确认/另申请）

- **地址解析**（地址→坐标）：
  `GET https://apis.map.qq.com/ws/geocoder/v1/?address={地址}&key={QQ_KEY}`
- **逆地址解析**（坐标→地址）：
  `GET https://apis.map.qq.com/ws/geocoder/v1/?location={lat},{lng}&key={QQ_KEY}&get_poi=1`
- 地点搜索：`GET https://apis.map.qq.com/ws/place/v1/search?keyword={词}&boundary=region({城市},0)&key={QQ_KEY}`
- 周边搜索：`GET https://apis.map.qq.com/ws/place/v1/explore?boundary=nearby({lat},{lng},{半径})&key={QQ_KEY}`
- 行政区划：`GET https://apis.map.qq.com/ws/district/v1/?key={QQ_KEY}`
- **企业版注意**：腾讯 Web 服务企业版需加 `sig` 签名（MD5(请求串 + sk)）。

---

## 3. 坐标系（调用前必看，错一个数量级都偏几公里）

| 厂商 | 坐标系 | 经纬度字段顺序 |
|---|---|---|
| 高德 | GCJ-02（火星坐标） | `lng,lat` |
| 百度 | BD-09（百度坐标） | `lat,lng` |
| 腾讯 | GCJ-02 | `lat,lng` |

- 三家互转：BD-09 = GCJ-02 二次加密；WGS-84（GPS 真值）↔ GCJ-02 有公开纠偏算法。
- 与本项目关联：高德/腾讯 App 走 GCJ-02，百度走 BD-09；三家地图 SDK 主动丢弃 mock 坐标 → 免 root 地图显真是硬极限（详见用户记忆）。

---

## 4. 高德逆地理 · 项目实测调用示例（Kotlin）

```kotlin
// MapPickerActivity.kt:344 —— GCJ-02 坐标逆地理
val url = "https://restapi.amap.com/v3/geocode/regeo" +
        "?location=${gcj.second},${gcj.first}" +   // 注意：second=lng, first=lat
        "&output=JSON&key=$AMAP_KEY"

// MapPickerActivity.kt:454 —— 地址→坐标（地理编码）
val url = "https://restapi.amap.com/v3/geocode/geo" +
        "?address=$encoded&output=JSON&key=ab7ca02c8bff05b28c38a9a0e308d7f0"
```

---

## 5. 安全提醒

- 上述 key 已硬编码进 app（release 包混淆后仍保留 `AMAP_KEY`，见 `seeds.txt`），本质是公开暴露，**不要**再贴到公开仓库 / 前端 commit 历史。
- 高德 Web key 日配额约 5000 次/日（个人），QPS 个位数；做批量调用注意限流。
- 百度/腾讯若要启用 Web 服务，优先申请**独立**的 WebService key 并配 IP 白名单，与 JS key 分开，降低泄露面。
