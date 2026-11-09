package com.example.commutetraffic.net

import com.example.commutetraffic.model.CongestedRoad
import com.example.commutetraffic.model.PolylineSegment
import com.example.commutetraffic.model.Route
import com.example.commutetraffic.model.RouteTraffic
import com.example.commutetraffic.model.TrafficSegment
import java.util.Locale

/**
 * 确定性 mock 路况生成器（纯 Kotlin，无 android.* 依赖）。
 * 与 node-ref/index.js 的 mockDriving 逐字对应：算法、常量、输出契约一致。
 * 种子由 (route.id | date | hour) 经 FNV-1a32 派生，保证同输入稳定可复现。
 */
object MockClient {

    private val ROAD_POOL = listOf("城市快速路", "环线高架", "主干道", "某大桥", "隧道")
    private val PEAK_HOURS = setOf(7, 8, 17, 18)

    /**
     * mock 内部用来「编造」耗时的速度常数（米/秒）。
     * 它只是让 mock 输出一个稳定的、量级合理（20–60 分）的数字，
     * 并非真实世界的自由流速度，也不对应任何高德 API 字段 —— 切勿当成真实参数使用。
     * 之所以改名并保留在本文件内（而非共享常量）：避免它被误读成"真实参数"又被用于对外文案。
     */
    private const val MOCK_BASE_SPEED_MPS = 12.0

    /** mock 折线每段点数：3 个点足够画出一段可辨认的线（要求是「2~3 个虚构点」）。 */
    private const val POLYLINE_POINTS_PER_SEGMENT = 3

    /**
     * 主入口：生成一条路线的模拟路况。
     * @param date 本地日期，形如 "2026-05-12"
     * @param hour 本地小时 0-23
     */
    fun driving(route: Route, date: String, hour: Int): RouteTraffic {
        val seed = fnv1a32("${route.id}|${date}|${hour}")
        val r1 = (seed % 10000u).toDouble() / 10000.0
        val r2 = ((seed shr 13) % 10000u).toDouble() / 10000.0

        val distanceMeters = mockDistance(r1)
        val baseSec = kotlin.math.floor(distanceMeters / MOCK_BASE_SPEED_MPS).toInt()
        val congestion = mockCongestion(r2, hour)
        val overall = overallStatus(congestion)

        val durationMin = clampInt(kotlin.math.round(baseSec * congestion / 60.0).toInt(), 20, 60)
        val durationSec = durationMin * 60

        val (segments, congestedRoads) = buildSegments(seed, distanceMeters, overall)

        return RouteTraffic(
            route = route,
            durationSec = durationSec,
            distanceMeters = distanceMeters,
            segments = segments,
            congestedRoads = congestedRoads,
            // 未配 Key 时地图页也要有东西可画：给每个分段编 3 个确定性的虚构点。
            // 坐标只是让折线「看起来像一条路」，不对应任何真实位置（degraded=true 会提示用户）。
            polylineSegments = buildPolylineSegments(segments, seed, route.originCoord),
            error = null,
            degraded = false
        )
    }

    /** 模拟距离：14000–28000 米 */
    private fun mockDistance(r1: Double): Int = 14000 + kotlin.math.floor(r1 * 14000).toInt()

    /** 拥堵系数：基线 1.0 + r2*0.6；高峰 +0.4；clamp <= 2.0 */
    private fun mockCongestion(r2: Double, hour: Int): Double {
        var c = 1.0 + r2 * 0.6
        if (hour in PEAK_HOURS) c += 0.4
        return minOf(c, 2.0)
    }

    /** 整体状态阈值：<1.15 畅通；<1.45 缓行；>=1.45 拥堵 */
    private fun overallStatus(congestion: Double): String = when {
        congestion < 1.15 -> "畅通"
        congestion < 1.45 -> "缓行"
        else -> "拥堵"
    }

    /** 降级一级：缓行->畅通，拥堵->缓行，其余保留 */
    private fun downgrade(status: String): String = when (status) {
        "缓行" -> "畅通"
        "拥堵" -> "缓行"
        else -> status
    }

    private fun clampInt(v: Int, lo: Int, hi: Int): Int = v.coerceIn(lo, hi)

    /**
     * 生成分段：第 0 段取整体状态（保证 worstStatus 一致），downIndex 段降一级显真实；
     * 拥堵/严重拥堵段计入 congestedRoads（路名取自固定池，同名累加米数）。
     */
    private fun buildSegments(
        seed: UInt,
        distanceMeters: Int,
        overall: String
    ): Pair<List<TrafficSegment>, List<CongestedRoad>> {
        val nSeg = 2 + (seed % 3u).toInt() // 2–4 段
        val downIndex = if (nSeg > 1) 1 + ((seed shr 5) % (nSeg - 1).toUInt()).toInt() else 1

        val segments = mutableListOf<TrafficSegment>()
        // 同路名累加米数；LinkedHashMap 保持首次出现顺序（与 node-ref 的数组 + 线性查找等价）
        val congested = LinkedHashMap<String, Int>()
        val base = distanceMeters / nSeg
        var remainder = distanceMeters - base * nSeg

        for (index in 0 until nSeg) {
            val status = when (index) {
                0 -> overall // 至少一段取整体状态，保证 worstStatus 与整体一致
                downIndex -> downgrade(overall) // 随机选一段降一级显真实
                else -> overall
            }
            val dist = if (remainder > 0) {
                remainder--
                base + 1
            } else {
                base
            }
            segments.add(TrafficSegment(status, dist))
            if (status == "拥堵" || status == "严重拥堵") {
                val road = ROAD_POOL[((seed.toLong() + index) % ROAD_POOL.size).toInt()]
                congested[road] = (congested[road] ?: 0) + dist
            }
        }
        return segments to congested.map { CongestedRoad(it.key, it.value) }
    }

    /**
     * 为每个 mock 分段编一条 3 点的折线（确定性：只由 seed 决定）。
     *
     * 只用于地图页在「未配 Key」时也有线可画 —— 否则地图上只有标记、没有路线，
     * 看起来像功能坏了。坐标是虚构的，但**以起点坐标为基准**（起点没有坐标时才用北京附近），
     * 避免出现「标记在厦门、折线在北京」这种一眼假的画面。`degraded=true` 已在 UI 上提示。
     * 与 node-ref/index.js: mockPolylineSegments 逐字对应。
     */
    private fun buildPolylineSegments(
        segments: List<TrafficSegment>,
        seed: UInt,
        originCoord: String
    ): List<PolylineSegment> {
        if (segments.isEmpty()) return emptyList()
        var baseLng = 116.40 + (seed % 1000u).toDouble() / 10000.0
        var baseLat = 39.90 + ((seed shr 10) % 1000u).toDouble() / 10000.0
        if (AmapClient.isLonLat(originCoord)) {
            val parts = originCoord.split(",")
            val lng = parts.getOrNull(0)?.trim()?.toDoubleOrNull()
            val lat = parts.getOrNull(1)?.trim()?.toDoubleOrNull()
            if (lng != null && lat != null) {
                baseLng = lng
                baseLat = lat
            }
        }
        var cursor = 0
        return segments.map { seg ->
            val points = (0 until POLYLINE_POINTS_PER_SEGMENT).map { k ->
                val n = cursor + k
                String.format(
                    Locale.US,
                    "%.6f,%.6f",
                    baseLng + n * 0.003,
                    baseLat + n * 0.002
                )
            }
            cursor += POLYLINE_POINTS_PER_SEGMENT
            PolylineSegment(seg.status, points)
        }
    }

    /** FNV-1a32（32 位无符号）。返回 UInt 以保证 >>>13 等无符号运算两侧一致。 */
    fun fnv1a32(text: String): UInt {
        var hash: UInt = 2166136261u
        for (b in text.toByteArray(Charsets.UTF_8)) {
            hash = hash xor b.toUByte().toUInt()
            hash = hash * 16777619u
        }
        return hash
    }
}
