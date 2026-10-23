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

data class TrafficSegment(
    val status: String,  // 畅通 / 缓行 / 拥堵 / 严重拥堵 / 未知
    val distance: Int    // 米
)

data class RouteTraffic(
    val route: Route,
    val durationSec: Int = 0,
    val distanceMeters: Int = 0,
    val segments: List<TrafficSegment> = emptyList(),
    val congestedRoads: List<String> = emptyList(), // 拥堵 / 严重拥堵 的路段名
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
