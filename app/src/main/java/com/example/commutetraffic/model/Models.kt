package com.example.commutetraffic.model

const val DIR_WORK = 0
const val DIR_HOME = 1

// 自由流速度（米/秒），用于估算"比顺畅多花几分钟"。
// 城市快速路 + 地面混合，取约 43km/h ≈ 12 m/s。
const val FREE_FLOW_SPEED = 12.0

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
    val degraded: Boolean = false   // 真实调用失败回退 mock 时为 true（数据可能不准）
) {
    val worstStatus: String
        get() {
            if (error != null) return "未知"
            val order = mapOf("严重拥堵" to 4, "拥堵" to 3, "缓行" to 2, "畅通" to 1, "未知" to 0)
            return segments.maxByOrNull { order.getOrDefault(it.status, 0) }?.status ?: "未知"
        }

    val extraMin: Int
        get() {
            if (error != null || distanceMeters <= 0) return 0
            val freeSec = (distanceMeters / FREE_FLOW_SPEED).toInt()
            return maxOf(0, durationSec - freeSec) / 60
        }

    val durationMin: Int get() = durationSec / 60
}
