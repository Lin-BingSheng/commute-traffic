package com.example.commutetraffic.net

import android.content.Context
import android.util.Log
import com.example.commutetraffic.BuildConfig
import com.example.commutetraffic.model.CongestedRoad
import com.example.commutetraffic.model.PoiItem
import com.example.commutetraffic.model.PolylineSegment
import com.example.commutetraffic.model.Route
import com.example.commutetraffic.model.RouteTraffic
import com.example.commutetraffic.model.TrafficSegment
import com.example.commutetraffic.util.Prefs
import com.example.commutetraffic.util.TrafficUtils
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

object AmapClient {
    private const val TAG = "AmapClient"
    private const val GEO_URL = "https://restapi.amap.com/v3/geocode/geo"
    private const val DRIVE_URL = "https://restapi.amap.com/v5/direction/driving"

    /** 地点搜索：地址录入的唯一入口（geocode/geo 是地址标准化，不负责「找地方」）。 */
    private const val POI_URL = "https://restapi.amap.com/v3/place/text"
    private const val POI_PAGE_SIZE = 10

    /**
     * 圆形区域搜索：地图选点页拖动结束后，用中心点反查「附近有什么」。
     * 返回结构与 `place/text` 一致，故复用 [parsePoiSearch]。
     */
    private const val AROUND_URL = "https://restapi.amap.com/v3/place/around"
    /** 周边搜索半径（米）。500 米 ≈ 步行 6 分钟，正是「挪准一栋楼」需要的范围。 */
    private const val AROUND_RADIUS = 500
    /** 周边搜索一次最多取几个：底部面板只放得下几行，多了要滚动且更费 QPS。 */
    private const val AROUND_PAGE_SIZE = 8
    /** 逆地理编码：选中 POI 后反查完整地址，仅用于确认显示。 */
    private const val REGEO_URL = "https://restapi.amap.com/v3/geocode/regeo"
    /** 静态地图：返回图片字节（非 JSON）。 */
    private const val STATIC_MAP_URL = "https://restapi.amap.com/v3/staticmap"
    private const val STATIC_MAP_ZOOM = 16
    private const val STATIC_MAP_W = 400
    private const val STATIC_MAP_H = 300

    /**
     * 解析本次调用实际使用的 Key，优先级（硬性约定）：
     *   1. 用户在 App 内填写并持久化在 SharedPreferences 里的 Key（`Prefs.getAmapKey`）；
     *   2. 为空时用 `BuildConfig.AMAP_WEB_KEY`（编译期兜底：local.properties 或 CI Secret 注入，将来仍生效）；
     *   3. 仍为空返回空串 —— 由调用方降级到 [MockClient] 并把 `degraded` 置 true。
     *
     * 必须读 SharedPreferences（而非内存单例）：闹钟唤醒时进程可能是全新的，内存态拿不到。
     */
    fun resolveKey(ctx: Context): String =
        Prefs.getAmapKey(ctx).trim().ifBlank { BuildConfig.AMAP_WEB_KEY.trim() }

    /**
     * 地址 -> "lon,lat"。失败返回 null。
     * 纯 Key 驱动（不碰 Context），JVM 单测可直接调用。
     */
    fun geocode(address: String, city: String, key: String): String? {
        if (key.isBlank() || address.isBlank()) return null
        return try {
            val sb = StringBuilder("$GEO_URL?key=$key&address=${enc(address)}")
            if (city.isNotBlank()) sb.append("&city=${enc(city)}")
            val json = get(sb.toString())
            if (json.optString("status") != "1") {
                // 只打 info / infocode，绝不打 URL（URL 里含 Key）
                Log.w(TAG, "geocode fail: info=" + json.optString("info") +
                    " infocode=" + json.optString("infocode"))
                return null
            }
            val geocodes = json.optJSONArray("geocodes") ?: return null
            if (geocodes.length() == 0) return null
            geocodes.getJSONObject(0).optString("location").takeIf { it.isNotBlank() }
        } catch (e: Exception) {
            Log.e(TAG, "geocode ex", e)
            null
        }
    }

    /** 地址 -> "lon,lat"；Key 由 [resolveKey] 从 SharedPreferences / BuildConfig 解析。 */
    fun geocode(ctx: Context, address: String, city: String = ""): String? =
        geocode(address, city, resolveKey(ctx))

    // =====================================================================
    // 地点搜索 / 逆地理 / 静态地图（地址录入链路）
    // =====================================================================

    /**
     * 关键词 -> 候选地点列表。失败 / 无结果返回空列表。
     *
     * **为什么不用 `v3/geocode/geo`**：它做的是「结构化地址标准化」，对口语化输入会返回
     * `status:"1"` 却解析到外省市，没有任何错误信号（真实 Key 实测）：
     *
     * | 输入 | geocode/geo（旧实现） | place/text（本方法） |
     * |---|---|---|
     * | 中关村 | 105.17,37.49（宁夏中卫） | 116.32,39.98（北京海淀） |
     * | 建国路88号 | 82.06,44.88（新疆博乐） | 116.47,39.90（现代城） |
     * | 望京SOHO | 116.47,39.99（住宅区「望京」） | 116.48,39.99（楼栋级） |
     *
     * 纯 Key 驱动（不碰 Context），JVM 单测可直接调用。
     */
    fun searchPoi(keywords: String, city: String, key: String): List<PoiItem> {
        if (key.isBlank() || keywords.isBlank()) return emptyList()
        return try {
            val sb = StringBuilder("$POI_URL?key=$key&keywords=${enc(keywords)}&offset=$POI_PAGE_SIZE&page=1")
            // city 非空 -> 限定该市（citylimit=true）；为空则让高德按热度排（实测也能排对）
            if (city.isNotBlank()) sb.append("&city=${enc(city)}&citylimit=true")
            val json = get(sb.toString())
            if (json.optString("status") != "1") {
                // 只打 info / infocode，绝不打 URL（URL 里含 Key）
                Log.w(TAG, "searchPoi fail: info=" + json.optString("info") +
                    " infocode=" + json.optString("infocode"))
                return emptyList()
            }
            parsePoiSearch(json)
        } catch (e: Exception) {
            Log.e(TAG, "searchPoi ex", e)
            emptyList()
        }
    }

    /** 关键词 -> 候选地点；Key 由 [resolveKey] 解析（App 内填写优先，其次编译期注入）。 */
    fun searchPoi(ctx: Context, keywords: String, city: String = ""): List<PoiItem> =
        searchPoi(keywords, city, resolveKey(ctx))

    /**
     * 圆形区域搜索 `v3/place/around`：以 [location]（`"lon,lat"`）为中心、[radius] 米为半径搜周边 POI。
     *
     * 与 [searchPoi] 的关系：**请求接口不同、返回结构相同**，所以解析直接复用 [parsePoiSearch]
     * （`pois[]` 里同样是 name / location / address / cityname / adname / type）。
     *
     * 参数统一用 `"lon,lat"` 一个字符串、而不是拆成 `(lat, lng)` 两个 Double：
     * 项目里所有坐标都是 `"lon,lat"`（[isLonLat]、[staticMapUrl]、Route.originCoord 全是这个格式），
     * 单独开一个 (纬度, 经度) 的重载，是最容易把顺序传反的地方（高德所有接口都是「经度在前」）。
     *
     * 失败（Key 空 / 坐标非法 / status != 1 / 异常）一律返回空列表 —— 选点页据此只显示中心点一行，
     * 不影响地图本身还能拖动、还能确认坐标。
     */
    fun searchAround(location: String, radius: Int, key: String): List<PoiItem> {
        if (key.isBlank() || !isLonLat(location) || radius <= 0) return emptyList()
        return try {
            val url = "$AROUND_URL?key=$key&location=${enc(location)}" +
                "&radius=$radius&offset=$AROUND_PAGE_SIZE&page=1"
            val json = get(url)
            if (json.optString("status") != "1") {
                // 只打 info / infocode，绝不打 URL（URL 里含 Key）
                Log.w(TAG, "searchAround fail: info=" + json.optString("info") +
                    " infocode=" + json.optString("infocode"))
                return emptyList()
            }
            parsePoiSearch(json)
        } catch (e: Exception) {
            Log.e(TAG, "searchAround ex", e)
            emptyList()
        }
    }

    /** 周边搜索；Key 由 [resolveKey] 解析。默认半径 500 米。 */
    fun searchAround(ctx: Context, location: String, radius: Int = AROUND_RADIUS): List<PoiItem> =
        searchAround(location, radius, resolveKey(ctx))

    /**
     * 纯函数：高德 `v3/place/text` JSON -> `List<PoiItem>`。
     * 仅依赖 org.json 与 model，不含 `android.*`，与 `node-ref/index.js: parsePoiSearch` 逐字对应。
     *
     * 过滤判据：**拿不到坐标的条目一律丢弃**（否则用户选中了却没坐标，等于回到旧 bug）。
     * - `status != "1"` -> 空列表（失败，含 QPS 超限 `infocode=10021`）；
     * - `pois` 缺失（高德无结果时给 `[]`，个别网关给 `{}`）-> 空列表；
     * - 某项 `name` 为空、或 `location` 不是合法 "lon,lat" -> 丢弃该项。
     */
    fun parsePoiSearch(json: JSONObject): List<PoiItem> {
        if (json.optString("status") != "1") return emptyList()
        val arr = json.optJSONArray("pois") ?: return emptyList()
        val out = ArrayList<PoiItem>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val name = cleanAmapText(o.optString("name"))
            val location = cleanAmapText(o.optString("location"))
            if (name.isEmpty() || !isLonLat(location)) continue
            out.add(
                PoiItem(
                    name = name,
                    location = location,
                    address = cleanAmapText(o.optString("address")),
                    cityName = cleanAmapText(o.optString("cityname")),
                    district = cleanAmapText(o.optString("adname")),
                    type = cleanAmapText(o.optString("type"))
                )
            )
        }
        return out
    }

    /**
     * 纯函数：下拉列表第二行文案 —— `城市+区 · 类型首段`（例：`北京市朝阳区 · 商务住宅`）。
     *
     * 降级规则：城市/区都为空则用 `address`；`type` 为空则只显示地区；两者都空返回空串
     * （UI 侧据此隐藏第二行）。与 `node-ref/index.js: poiSubtitle` 逐字对应。
     */
    fun poiSubtitle(poi: PoiItem): String {
        val typeFirst = poi.type.split(";").firstOrNull()?.trim().orEmpty()
        val region = poi.cityName.trim() + poi.district.trim()
        val head = if (region.isEmpty()) poi.address.trim() else region
        return when {
            head.isEmpty() && typeFirst.isEmpty() -> ""
            typeFirst.isEmpty() -> head
            head.isEmpty() -> typeFirst
            else -> head + " · " + typeFirst
        }
    }

    /**
     * 纯函数：清洗高德文本字段。
     *
     * 高德对**空值字段**返回的是 JSON 数组字面量 `[]`（既不是 null 也不是空串），
     * 如 `"address":"[]"`、`"tel":"[]"`；`org.json` 的 `optString` 会把它原样取成字符串 `"[]"`，
     * 直接拼进 UI 就会显示出一个「[]」。这里统一归一为空串，同时 trim。
     */
    fun cleanAmapText(raw: String?): String {
        val v = (raw ?: "").trim()
        return if (v == "[]" || v == "null") "" else v
    }

    /**
     * 纯函数：是否为合法的 "lon,lat"（经度 0–180、纬度 0–90）。
     * 高德字段可能为空、为 `[]`、或只有一半；这种值塞进 v5 驾车接口会直接失败，故前置校验。
     */
    fun isLonLat(value: String): Boolean {
        val parts = value.split(",")
        if (parts.size != 2) return false
        val lon = parts[0].trim().toDoubleOrNull() ?: return false
        val lat = parts[1].trim().toDoubleOrNull() ?: return false
        return lon > 0.0 && lon < 180.0 && lat > 0.0 && lat < 90.0
    }

    /**
     * "lon,lat" -> 完整地址（`regeocode.formatted_address`，
     * 例：`北京市朝阳区望京街道阜通西大街491号`）。
     *
     * 只用于「选中后的确认显示」：失败（未配 Key / status != 1 / 字段缺失 / 异常）返回 null，
     * 不影响坐标本身的可用性 —— 坐标来自 POI 搜索，不依赖本方法。
     */
    fun reverseGeocode(location: String, key: String): String? {
        if (key.isBlank() || !isLonLat(location)) return null
        return try {
            val json = get("$REGEO_URL?key=$key&location=${enc(location)}&extensions=base&radius=200")
            if (json.optString("status") != "1") {
                Log.w(TAG, "regeo fail: info=" + json.optString("info") +
                    " infocode=" + json.optString("infocode"))
                return null
            }
            val addr = cleanAmapText(json.optJSONObject("regeocode")?.optString("formatted_address"))
            addr.ifBlank { null }
        } catch (e: Exception) {
            Log.e(TAG, "regeo ex", e)
            null
        }
    }

    /** "lon,lat" -> 完整地址；Key 由 [resolveKey] 解析。 */
    fun reverseGeocode(ctx: Context, location: String): String? =
        reverseGeocode(location, resolveKey(ctx))

    /**
     * 纯函数：静态地图 URL（**只拼串、不发请求**）。Key 为空或坐标非法返回空串。
     *
     * 实测该接口返回 `image/png`（约 30KB），**不是 JSON**，故不能复用 [get]；
     * 由 [staticMap] 走字节流下载，UI 层用 `BitmapFactory.decodeByteArray` 显示
     * （项目没有图片加载依赖，也不为此引入 Glide/Coil）。
     *
     * `markers` 段（`mid,,A:lon,lat`）故意不做 URL 编码：其中的 `,` `:` 本就在查询串合法，
     * 实测原样拼装即可返回带 A 标记点的图。
     */
    fun staticMapUrl(location: String, key: String): String {
        if (key.isBlank() || !isLonLat(location)) return ""
        return "$STATIC_MAP_URL?key=$key&location=${enc(location)}" +
            "&zoom=$STATIC_MAP_ZOOM&size=${STATIC_MAP_W}*${STATIC_MAP_H}" +
            "&markers=mid,,A:$location"
    }

    /** 下载静态地图 PNG 字节；失败（HTTP 非 2xx / 异常 / Key 空）返回 null。 */
    fun staticMap(location: String, key: String): ByteArray? {
        val url = staticMapUrl(location, key)
        if (url.isEmpty()) return null
        return try {
            bytes(url)
        } catch (e: Exception) {
            Log.e(TAG, "staticMap ex", e)
            null
        }
    }

    /** 下载静态地图 PNG 字节；Key 由 [resolveKey] 解析。 */
    fun staticMap(ctx: Context, location: String): ByteArray? =
        staticMap(location, resolveKey(ctx))

    /**
     * 单条路线评估（纯 Key 驱动，JVM 可测）。
     *
     * - `key` 为空：走 mock，且 **`degraded = true`** —— 数据是假的，必须让 UI/通知能提示，
     *   不能再像旧实现那样返回 `degraded = false` 让用户把假数据当真数据。
     * - `key` 非空：真实 v5 调用；地理编码失败 / 状态非 1 / 配额用完 / 异常 -> 回退 mock 并置
     *   `degraded = true`。
     */
    fun driving(route: Route, key: String): RouteTraffic {
        if (key.isBlank()) return mockDegraded(route)

        return try {
            val origin = if (route.originCoord.isNotBlank()) route.originCoord
            else geocode(route.originText, "", key) ?: return mockDegraded(route)
            val dest = if (route.destCoord.isNotBlank()) route.destCoord
            else geocode(route.destText, "", key) ?: return mockDegraded(route)

            val wp = if (route.waypointsCoord.isNotBlank()) route.waypointsCoord
            else if (route.waypointsText.isNotBlank())
                route.waypointsText.split(";").mapNotNull { geocode(it.trim(), "", key) }.joinToString(";")
            else ""

            val sb = StringBuilder(
                "$DRIVE_URL?key=$key&origin=$origin&destination=$dest&strategy=32" +
                    "&show_fields=cost,tmcs,polyline"
            )
            if (wp.isNotBlank()) sb.append("&waypoints=$wp")
            val json = get(sb.toString())
            if (json.optString("status") != "1") {
                // 只打 info / infocode，绝不打 URL（URL 里含 Key）
                Log.w(TAG, "driving fail: info=" + json.optString("info") +
                    " infocode=" + json.optString("infocode"))
                return mockDegraded(route)
            }

            parseAmapV5(json, route)
        } catch (e: Exception) {
            Log.e(TAG, "driving ex", e)
            mockDegraded(route)
        }
    }

    /**
     * 批量评估一组路线（用于某方向的全部候选路线做对比）。
     * Key 只解析一次，整批共用（避免 N 次读 SharedPreferences）。
     */
    fun evaluate(ctx: Context, routes: List<Route>): List<RouteTraffic> {
        val key = resolveKey(ctx)
        return routes.map { driving(it, key) }
    }

    /**
     * 纯函数：高德 v5 驾车路径规划 JSON -> RouteTraffic。
     * 仅依赖 org.json 与 model，不含 android.*，与 node-ref/index.js: parseAmapV5 逐字对应。
     *
     * ### 折线按 step 染色（而不是按 tmc 分层）
     * v5 的 `tmcs[]` 只有 `tmc_distance`，**没有**「该 tmc 对应 polyline 的哪几个点」。
     * 要按 tmc 精确切分，得先算整条折线的累计长度、再按距离插值，误差和复杂度都不低；
     * 而一个 step 通常只有几百米到一公里，同一个 step 内的路况差异很小 ——
     * 按 step 粒度染色在地图上视觉已经够用，且 polyline 点串直接就是 step 的 `polyline`，
     * 不需要任何插值。
     *
     * 每个 step：
     * - `polyline` 拆成点列表（`;` 分隔），非法/空点丢弃；
     * - 状态取该 step 下 `tmcs[]` 里**最堵**的那个（`tmc_status`，与 worstStatus 同一套等级）；
     *   没有 tmcs 时取 `"未知"`；
     * - 点数 < 2 的段丢弃（画不出线）。
     */
    fun parseAmapV5(json: JSONObject, route: Route): RouteTraffic {
        val path = json.optJSONObject("route")
            ?.optJSONArray("paths")?.optJSONObject(0)
            ?: return RouteTraffic(route, error = "无可用路线")

        val distance = path.optString("distance", "0").toIntOrNull() ?: 0
        val duration = path.optJSONObject("cost")?.optString("duration", "0")?.toIntOrNull() ?: 0

        val segments = mutableListOf<TrafficSegment>()
        val polylineSegments = mutableListOf<PolylineSegment>()
        // 拥堵路段：同一路名的多个 tmc 分段要**累加米数**（LinkedHashMap 保持首次出现顺序）
        val congested = LinkedHashMap<String, Int>()
        val steps = path.optJSONArray("steps") ?: JSONArray()
        for (i in 0 until steps.length()) {
            val step = steps.optJSONObject(i) ?: continue
            // 道路名：v5 实际字段为 road_name（旧 v3 为 road）。防御式兼容两者，避免 v5 下永远取不到路名。
            val road = step.optString("road_name").ifBlank { step.optString("road") }
            val tmcs = tmcsOf(step)
            var tmcPolyCount = 0
            for (j in 0 until tmcs.length()) {
                val t = tmcs.optJSONObject(j) ?: continue
                val status = TrafficUtils.normalizeStatus(
                    t.optString("tmc_status").ifBlank { t.optString("status") }
                )
                // 分段距离：v5 实际字段为 tmc_distance（旧 v3 为 distance）。防御式兼容两者。
                val dist = t.optString("tmc_distance").ifBlank { t.optString("distance", "0") }.toIntOrNull() ?: 0
                segments.add(TrafficSegment(status, dist))
                if ((status == "拥堵" || status == "严重拥堵") && road.isNotBlank()) {
                    congested[road] = (congested[road] ?: 0) + dist
                }

                // 染色优先用 tmc 自带折线：实测真实 v5 响应里 tmc_polyline 与 tmc_status 是成对
                // 返回的，天然能把「哪一段堵」精确落到坐标上，不需要自己按距离插值。
                // 这比按 step 取最堵状态染色精确得多（一个 step 通常含多个路况段）。
                val tmcPoints = pointsOf(t, "tmc_polyline")
                if (tmcPoints.size >= 2) {
                    polylineSegments.add(PolylineSegment(status, tmcPoints))
                    tmcPolyCount++
                }
            }

            // 兜底：整个 step 一条 tmc 折线都没有时，用 step 自己的 polyline + 该 step 最堵状态。
            // 没有这层兜底，某些响应会一条线都画不出来（地图上只剩标记，看起来像坏了）。
            if (tmcPolyCount == 0) {
                val stepPoints = pointsOf(step, "polyline")
                if (stepPoints.size >= 2) {
                    polylineSegments.add(PolylineSegment(stepWorstStatus(tmcs), stepPoints))
                }
            }
        }
        return RouteTraffic(
            route = route,
            durationSec = duration,
            distanceMeters = distance,
            segments = segments,
            congestedRoads = congested.map { CongestedRoad(it.key, it.value) },
            polylineSegments = polylineSegments,
            error = null,
            degraded = false
        )
    }

    /**
     * 从 [obj] 里取某个折线字段（`"lng,lat;lng,lat;..."`）并转成合法点列表。
     *
     * [field] 传 `"tmc_polyline"`（tmc 自带折线，首选）或 `"polyline"`（step 级折线，兜底）。
     * 高德对空值字段可能回 `[]`（JSON 数组字面量）或空串，统一走 [cleanAmapText] 归一；
     * 每个点再校验一次，非法点直接丢弃（地图侧不必再做防御）。
     */
    private fun pointsOf(obj: JSONObject, field: String): List<String> {
        val raw = cleanAmapText(obj.optString(field))
        if (raw.isEmpty()) return emptyList()
        return raw.split(";").map { it.trim() }.filter { isLonLat(it) }
    }

    /**
     * step 内 tmc 的最堵状态；没有 tmc 时为 `"未知"`。
     *
     * 等级与 [RouteTraffic.worstStatus] 完全一致（严重拥堵 4 > 拥堵 3 > 缓行 2 > 畅通 1 > 未知 0），
     * 并列时保留**首次出现**的那个（严格大于才替换）。
     */
    private fun stepWorstStatus(tmcs: JSONArray): String {
        if (tmcs.length() == 0) return "未知"
        var best = "未知"
        var bestRank = -1
        for (j in 0 until tmcs.length()) {
            val t = tmcs.optJSONObject(j) ?: continue
            val status = TrafficUtils.normalizeStatus(
                t.optString("tmc_status").ifBlank { t.optString("status") }
            )
            val rank = statusRank(status)
            if (rank > bestRank) {
                best = status
                bestRank = rank
            }
        }
        return best
    }

    /** 与 worstStatus 同一套等级：数值越大越堵。 */
    private fun statusRank(status: String): Int = when (status) {
        "严重拥堵" -> 4
        "拥堵" -> 3
        "缓行" -> 2
        "畅通" -> 1
        else -> 0
    }

    /**
     * 取某个 step 的 tmc 数组：**只读 `step.tmcs` 单一层级**。
     *
     * 已用真实响应确证（`node-ref/sample/amap_v5_real.json`，望京→天安门，19595 米 / 4833 秒 /
     * 18 个 step / 196 个 tmc 分段 / 5 种路况状态）：v5 的 `tmcs` 挂在 step 下、与 `cost` 同级，
     * 而 `step.cost` 内部只有 `duration / tolls / toll_distance / toll_road / traffic_lights`，
     * **没有 `tmcs`**。
     *
     * 历史上的「回退 `step.cost.tmcs`」分支源自第三方 Apifox 画的 v5 schema，真实响应里不存在，
     * 已按原注释的约定（「该兜底随真实响应到位后可收敛为单一层级」）删除。
     */
    private fun tmcsOf(step: JSONObject): JSONArray = step.optJSONArray("tmcs") ?: JSONArray()

    /** mock 兜底结果，统一打上 `degraded = true`（语义：数据可能不准 / 非真实路况）。 */
    private fun mockDegraded(route: Route): RouteTraffic =
        MockClient.driving(route, todayStr(), currentHour()).copy(degraded = true)

    /**
     * 通用 GET：10s 连接/读取超时、非 2xx 走 errorStream、返回解析好的 JSONObject。
     * 这里用 `internal` 而不是 `private`：放假表拉取（[com.example.commutetraffic.net.HolidayClient]）
     * 要复用同一套超时与断连策略，不另引依赖、不另写一遍 HttpURLConnection。
     */
    internal fun get(urlStr: String): JSONObject {
        val conn = URL(urlStr).openConnection() as HttpURLConnection
        conn.requestMethod = "GET"
        conn.connectTimeout = 10000
        conn.readTimeout = 10000
        try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream.bufferedReader().use { it.readText() }
            return JSONObject(text)
        } finally {
            conn.disconnect()
        }
    }

    /** 取二进制响应（静态地图用）。与 [get] 同一套超时 / 断连策略。 */
    private fun bytes(urlStr: String): ByteArray? {
        val conn = URL(urlStr).openConnection() as HttpURLConnection
        conn.requestMethod = "GET"
        conn.connectTimeout = 10000
        conn.readTimeout = 10000
        try {
            val code = conn.responseCode
            if (code !in 200..299) {
                // 只打状态码，绝不打 URL（URL 里含 Key）
                Log.w(TAG, "bytes http code=" + code)
                return null
            }
            return conn.inputStream.use { it.readBytes() }
        } finally {
            conn.disconnect()
        }
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    // 本地日期（YYYY-MM-DD）与小时（0-23），作为 mock 种子的一部分
    private fun todayStr(): String = SimpleDateFormat("yyyy-MM-dd", Locale.CHINA).format(Date())
    private fun currentHour(): Int = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
}
