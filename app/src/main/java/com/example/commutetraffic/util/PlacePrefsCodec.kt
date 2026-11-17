package com.example.commutetraffic.util

import com.example.commutetraffic.model.RoutePoint
import com.example.commutetraffic.net.AmapClient
import org.json.JSONArray
import org.json.JSONObject

/**
 * 常用地点的 JSON 编解码（纯函数，不依赖 Android Context，可 JVM 单测）。
 *
 * Prefs 本身依赖 Context 不好在 JVM 上测，所以把「编解码 + 去重 / 上限」这些纯逻辑
 * 全部抽到这里，Prefs 只负责存取字符串。所有解码都宽容：空串 / 坏 JSON / 半截字段一律
 * 降级为「无数据」，绝不因为一条坏记录让行程单页打不开。
 *
 * 数据形状：`[{"name":…,"location":"lon,lat","address":…}, …]`，
 * 按 location 去重、最新在前、上限 [MAX_FAV]。
 *
 * 注意：常用地点只是「快捷选择」，不是路线的数据源；`Route` / `RouteStore`
 * 的 JSON 格式不受本文件影响。
 */
object PlacePrefsCodec {
    /** 常用地点上限：最新的排最前，超过就挤掉最旧的，不弹提示。 */
    const val MAX_FAV = 8

    private const val KEY_NAME = "name"
    private const val KEY_LOCATION = "location"
    private const val KEY_ADDRESS = "address"

    // =====================================================================
    // 常用地点（fav_places）
    // =====================================================================

    fun encodeFav(places: List<RoutePoint>): String {
        val arr = JSONArray()
        for (p in places) {
            arr.put(pointJson(p))
        }
        return arr.toString()
    }

    fun decodeFav(raw: String): List<RoutePoint> {
        if (raw.isBlank()) return emptyList()
        return try {
            val arr = JSONArray(raw)
            val out = ArrayList<RoutePoint>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val point = pointFromJson(o) ?: continue
                out.add(point)
            }
            out
        } catch (_: Exception) {
            emptyList()
        }
    }

    /**
     * 新增一个常用地点：按 `location` 字符串精确去重，新点排最前，最多保留 [MAX_FAV] 个。
     * 只收有合法坐标的点 —— 未配 Key 保存的纯文字点不进入常用地点。
     */
    fun pushFav(places: List<RoutePoint>, point: RoutePoint): List<RoutePoint> {
        if (!AmapClient.isLonLat(point.location)) return places
        val out = ArrayList<RoutePoint>()
        out.add(point)
        for (p in places) {
            if (out.size >= MAX_FAV) break
            if (p.location == point.location) continue
            out.add(p)
        }
        return out
    }

    // =====================================================================
    // JSON 私有helper
    // =====================================================================

    private fun pointJson(p: RoutePoint) = JSONObject().apply {
        put(KEY_NAME, p.name)
        put(KEY_LOCATION, p.location)
        put(KEY_ADDRESS, p.address)
    }

    private fun pointFromJson(o: JSONObject?): RoutePoint? {
        if (o == null) return null
        val name = o.optString(KEY_NAME, "")
        val location = o.optString(KEY_LOCATION, "")
        if (name.isBlank() && location.isBlank()) return null
        return RoutePoint(name, location, o.optString(KEY_ADDRESS, ""))
    }
}
