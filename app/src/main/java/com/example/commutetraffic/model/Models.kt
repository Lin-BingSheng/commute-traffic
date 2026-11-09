package com.example.commutetraffic.model

import java.io.Serializable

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

/**
 * 行程单上的一个点（起点 / 途经点 / 终点统一表示）。
 *
 * 为什么需要它：`Route` 是**扁平**的（origin / waypoints / dest 三组字段），而高德的
 * 路线模型是**一个有序点序列**。地图编辑与拖动排序都按「位置」判断角色（第 0 个是起点、
 * 最后一个是终点、中间是途经点），只有保存时（[com.example.commutetraffic.util.RoutePointCodec.encode]）
 * 才压回 `Route` 的扁平字段。
 *
 * `Serializable` 而不是 `@Parcelize`：项目没有 `kotlin-parcelize` 插件，为了一个
 * 页面间传值引入 Gradle 插件（还要在无构建能力的环境里赌插件版本）不划算。
 * 只在同一 App 进程内传递，不跨版本持久化，序列化兼容性风险可接受。
 */
data class RoutePoint(
    val name: String,
    val location: String,       // "lon,lat"，可为空（未配 Key 或旧数据）
    val address: String = ""
) : Serializable {

    companion object {
        private const val serialVersionUID = 1L
    }
}


data class TrafficSegment(
    val status: String,  // 畅通 / 缓行 / 拥堵 / 严重拥堵 / 未知
    val distance: Int    // 米
)

/** 一段拥堵路段：路名 + 该路上的拥堵里程（米）。同一路名的多个 tmc 分段需累加。 */
data class CongestedRoad(val name: String, val meters: Int)

/**
 * 地图上要画的一段折线：状态 + 该段的坐标点串。
 *
 * 粒度是**一个高德 step**（不是 tmc）。原因见 `AmapClient.parseAmapV5`：
 * v5 的 `tmcs[]` 只有 `tmc_distance`，没有「对应 polyline 的哪几个点」，
 * 精确切分需要按折线累计长度插值，误差与复杂度都不值得；step 通常几百米到一公里，
 * 同一个 step 内路况差异很小，按 step 染色视觉上已经够用。
 */
data class PolylineSegment(
    val status: String,        // 畅通/缓行/拥堵/严重拥堵/未知
    val points: List<String>   // "lng,lat" 逐点，至少 2 个点才算有效段（<2 由解析层丢弃）
)

data class RouteTraffic(
    val route: Route,
    val durationSec: Int = 0,
    val distanceMeters: Int = 0,
    val segments: List<TrafficSegment> = emptyList(),
    val congestedRoads: List<CongestedRoad> = emptyList(), // 拥堵 / 严重拥堵 的路段名 + 米数
    /**
     * 地图绘制用的折线分段（按 step 粒度染色）。
     * 只增不改：通知与详情页不读它；未请求 `show_fields=polyline` 或响应无 polyline 时为空列表。
     */
    val polylineSegments: List<PolylineSegment> = emptyList(),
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
