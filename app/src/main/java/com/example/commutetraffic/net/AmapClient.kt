package com.example.commutetraffic.net

import android.util.Log
import com.example.commutetraffic.BuildConfig
import com.example.commutetraffic.model.Route
import com.example.commutetraffic.model.RouteTraffic
import com.example.commutetraffic.model.TrafficSegment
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

    // 地址 -> "lon,lat"。失败返回 null。
    fun geocode(address: String, city: String = ""): String? {
        val key = BuildConfig.AMAP_WEB_KEY
        if (key.isBlank() || address.isBlank()) return null
        return try {
            val sb = StringBuilder("$GEO_URL?key=$key&address=${enc(address)}")
            if (city.isNotBlank()) sb.append("&city=${enc(city)}")
            val json = get(sb.toString())
            if (json.optString("status") != "1") {
                Log.w(TAG, "geocode fail: ${json.optString("info")}")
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

    // 单条路线：未配置 Key 走 mock；有 Key 走真实 v5，失败/配额用完/异常回退 mock 并置 degraded=true。
    fun driving(route: Route): RouteTraffic {
        val key = BuildConfig.AMAP_WEB_KEY
        if (key.isBlank()) {
            return MockClient.driving(route, todayStr(), currentHour())
        }

        // 有 Key：先地理编码（无缓存坐标时），再真实调用；任何失败回退 mock 并降级
        return try {
            val origin = if (route.originCoord.isNotBlank()) route.originCoord
            else geocode(route.originText)
                ?: return MockClient.driving(route, todayStr(), currentHour()).copy(degraded = true)
            val dest = if (route.destCoord.isNotBlank()) route.destCoord
            else geocode(route.destText)
                ?: return MockClient.driving(route, todayStr(), currentHour()).copy(degraded = true)

            val wp = if (route.waypointsCoord.isNotBlank()) route.waypointsCoord
            else if (route.waypointsText.isNotBlank())
                route.waypointsText.split(";").mapNotNull { geocode(it.trim()) }.joinToString(";")
            else ""

            val sb = StringBuilder(
                "$DRIVE_URL?key=$key&origin=$origin&destination=$dest&strategy=32&show_fields=cost,tmcs"
            )
            if (wp.isNotBlank()) sb.append("&waypoints=$wp")
            val json = get(sb.toString())
            if (json.optString("status") != "1")
                return MockClient.driving(route, todayStr(), currentHour()).copy(degraded = true)

            parseAmapV5(json, route)
        } catch (e: Exception) {
            Log.e(TAG, "driving ex", e)
            MockClient.driving(route, todayStr(), currentHour()).copy(degraded = true)
        }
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
            val road = step.optString("road") ?: ""
            val tmcs = step.optJSONArray("tmcs") ?: JSONArray()
            for (j in 0 until tmcs.length()) {
                val t = tmcs.optJSONObject(j) ?: continue
                val status = TrafficUtils.normalizeStatus(
                    t.optString("tmc_status").ifBlank { t.optString("status") }
                )
                val dist = t.optString("distance", "0").toIntOrNull() ?: 0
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

    // 批量评估一组路线（用于某方向的全部候选路线做对比）
    fun evaluate(routes: List<Route>): List<RouteTraffic> = routes.map { driving(it) }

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
