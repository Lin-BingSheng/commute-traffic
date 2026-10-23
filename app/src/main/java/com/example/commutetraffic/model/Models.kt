package com.example.commutetraffic.model

const val DIR_WORK = 0
const val DIR_HOME = 1

data class Route(
    val id: String,
    var name: String,
    var direction: Int,            // DIR_WORK / DIR_HOME
    var originText: String,
    var destText: String,
    var originCoord: String = "",  // "lon,lat"
    var destCoord: String = "",
    var waypointsText: String = "",
    var waypointsCoord: String = "" // "lon,lat;lon,lat"
)

/**
 * 一个候选地点（来自高德 `v3/place/text`，见 `AmapClient.searchPoi`）。
 *
 * 字段与高德 POI 一一对应，`location` 是**唯一可信的坐标来源** —— 地址录入必须走
 * 「搜索 -> 下拉选择 -> 锁定 location」，不允许再拿用户手打的文字去 geocode
 * （`v3/geocode/geo` 对口语化地址会返回 status="1" 却解析到外省市，无错误信号）。
 */
data class PoiItem(
    val name: String,       // 如「望京SOHO T2B座」
    val location: String,   // "lon,lat"，如 "116.481075,39.996743"
    val address: String,    // 门牌地址，可能为空（高德对空值回 `[]`，已归一为空串）
    val cityName: String,   // 如「北京市」
    val district: String,   // 如「朝阳区」（高德字段名 adname）
    val type: String        // 如「商务住宅;写字楼」，展示时取首段
)

data class TrafficSegment(
    val status: String,  // 畅通 / 缓行 / 拥堵 / 严重拥堵 / 未知
    val distance: Int    // 米
)

/** 一段拥堵路段：路名 + 该路上的拥堵里程（米）。同一路名的多个 tmc 分段需累加。 */
data class CongestedRoad(val name: String, val meters: Int)

data class RouteTraffic(
    val route: Route,
    val durationSec: Int = 0,
    val distanceMeters: Int = 0,
    val segments: List<TrafficSegment> = emptyList(),
    val congestedRoads: List<CongestedRoad> = emptyList(), // 拥堵 / 严重拥堵 的路段名 + 米数
    val error: String? = null,
    val degraded: Boolean = false   // 非真实路况：未配 Key 走 mock、或真实调用失败回退 mock（两者皆为 true）
) {
    val worstStatus: String
        get() {
            if (error != null) return "未知"
            val order = mapOf("严重拥堵" to 4, "拥堵" to 3, "缓行" to 2, "畅通" to 1, "未知" to 0)
            return segments.maxByOrNull { order.getOrDefault(it.status, 0) }?.status ?: "未知"
        }

    /**
     * 拥堵总里程（米）：segments 里 status 为「拥堵」或「严重拥堵」的 distance 之和。
     * 100% 来自高德 tmc 分段（tmc_distance），替代已删除的自造指标 extraMin
     * （extraMin 曾用写死的 43km/h 反推"理论畅通耗时"，不符合"数据须由高德提供"的硬约束）。
     */
    val congestedMeters: Int
        get() = segments.filter { it.status == "拥堵" || it.status == "严重拥堵" }.sumOf { it.distance }

    val durationMin: Int get() = durationSec / 60
}
