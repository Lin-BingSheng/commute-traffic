package com.example.commutetraffic.net

import android.content.Context
import android.util.Log
import com.example.commutetraffic.BuildConfig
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
                "$DRIVE_URL?key=$key&origin=$origin&destination=$dest&strategy=32&show_fields=cost,tmcs"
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
     */
    fun parseAmapV5(json: JSONObject, route: Route): RouteTraffic {
        val path = json.optJSONObject("route")
            ?.optJSONArray("paths")?.optJSONObject(0)
            ?: return RouteTraffic(route, error = "无可用路线")

        val distance = path.optString("distance", "0").toIntOrNull() ?: 0
        val duration = path.optJSONObject("cost")?.optString("duration", "0")?.toIntOrNull() ?: 0

        val segments = mutableListOf<TrafficSegment>()
        val congested = mutableListOf<String>()
        val steps = path.optJSONArray("steps") ?: JSONArray()
        for (i in 0 until steps.length()) {
            val step = steps.optJSONObject(i) ?: continue
            // 道路名：v5 实际字段为 road_name（旧 v3 为 road）。防御式兼容两者，避免 v5 下永远取不到路名。
            val road = step.optString("road_name").ifBlank { step.optString("road") }
            val tmcs = tmcsOf(step)
            for (j in 0 until tmcs.length()) {
                val t = tmcs.optJSONObject(j) ?: continue
                val status = TrafficUtils.normalizeStatus(
                    t.optString("tmc_status").ifBlank { t.optString("status") }
                )
                // 分段距离：v5 实际字段为 tmc_distance（旧 v3 为 distance）。防御式兼容两者。
                val dist = t.optString("tmc_distance").ifBlank { t.optString("distance", "0") }.toIntOrNull() ?: 0
                segments.add(TrafficSegment(status, dist))
                if ((status == "拥堵" || status == "严重拥堵") && road.isNotBlank() && !congested.contains(road)) {
                    congested.add(road)
                }
            }
        }
        return RouteTraffic(
            route = route,
            durationSec = duration,
            distanceMeters = distance,
            segments = segments,
            congestedRoads = congested,
            error = null,
            degraded = false
        )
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

    private fun get(urlStr: String): JSONObject {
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

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    // 本地日期（YYYY-MM-DD）与小时（0-23），作为 mock 种子的一部分
    private fun todayStr(): String = SimpleDateFormat("yyyy-MM-dd", Locale.CHINA).format(Date())
    private fun currentHour(): Int = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
}
