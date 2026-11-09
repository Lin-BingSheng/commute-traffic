package com.example.commutetraffic.util

import com.example.commutetraffic.model.Route
import com.example.commutetraffic.model.RoutePoint
import com.example.commutetraffic.net.AmapClient

/**
 * `Route`（扁平：起点 / 途经点串 / 终点）与「有序点列表」（编辑态）之间的双向转换。
 *
 * 为什么单独抽出来：地图页与行程单编辑页都按「位置」工作（第 0 个是起点、最后一个是终点、
 * 中间是途经点），而存储格式是扁平的、`;` 分隔的三组字段。这层转换如果散在两三个
 * Activity 里，很容易出现「文字和坐标不是同一个顺序」这类错位 bug，所以做成**纯函数**并单测。
 *
 * ### 兼容约定（不能破坏老数据）
 * - `waypointsText` / `waypointsCoord` 都用 `;` 分隔，顺序一一对应；
 * - `waypointsCoord` 要么与 `waypointsText` **等长**，要么是**空串**（不能半截）；
 * - 未配 Key 时保存的路线没有坐标，这种数据也要能正确 round-trip（点在、坐标空）。
 *
 * 因此 [encode] 只在**全部点都有合法坐标**时才输出 `waypointsCoord`；任意一个点缺坐标，
 * 整串留空（而不是补空串凑长度 —— 那会破坏「坐标可有可无」的语义，还会让
 * `AmapClient.driving` 拿到非法 waypoints）。
 */
object RoutePointCodec {

    private const val SEP = ";"

    /**
     * Route -> 有序点列表。首个是起点、末个是终点、中间是途经点。
     *
     * 坐标按**下标**与文字对齐（老数据里可能出现 `waypointsCoord` 比文字短/长的半截情况，
     * 缺的按「无坐标」处理）；非法坐标同样视为无坐标，绝不把 `"[]"` 之类塞进地图。
     */
    fun decode(route: Route): MutableList<RoutePoint> {
        val out = ArrayList<RoutePoint>()

        out.add(
            RoutePoint(
                name = route.originText.trim(),
                location = validCoord(route.originCoord)
            )
        )

        // 先按原始下标把「文字 / 坐标」配对，再过滤空文字 —— 不能先过滤文字再按下标取坐标，
        // 否则老数据里出现 "A;;C" 这种空段时会整体错位一格。
        val nameParts = route.waypointsText.split(SEP).map { it.trim() }
        val coordParts = route.waypointsCoord.split(SEP).map { it.trim() }
        for (i in nameParts.indices) {
            if (nameParts[i].isEmpty()) continue
            out.add(
                RoutePoint(
                    name = nameParts[i],
                    location = validCoord(coordParts.getOrNull(i).orEmpty())
                )
            )
        }

        out.add(
            RoutePoint(
                name = route.destText.trim(),
                location = validCoord(route.destCoord)
            )
        )
        return out
    }

    /**
     * 有序点列表 -> Route 的扁平字段。
     *
     * - 少于 2 个点（过滤掉「名称与坐标都为空」的空行之后）返回 null，调用方负责提示；
     * - 首点写入 `originText/originCoord`，末点写入 `destText/destCoord`，中间按顺序拼成
     *   `waypointsText/waypointsCoord`；
     * - `waypointsCoord` **全有才写**：只要有任意一个点（含首尾）没有合法坐标，整串留空。
     *
     * @param base 提供 id / direction（编辑时沿用原 id，不在这里生成）
     * @param name 路线名称（必定回填，不从点列表推）
     */
    fun encode(base: Route, points: List<RoutePoint>, name: String): Route? {
        // 空行（用户点了「＋」但没填）不参与保存：否则会在 waypointsText 里留下空段
        val pts = points.filter { it.name.isNotBlank() || it.location.isNotBlank() }
        if (pts.size < 2) return null

        val origin = pts.first()
        val dest = pts.last()
        val mids = pts.subList(1, pts.size - 1)

        val allHaveCoord = pts.all { AmapClient.isLonLat(it.location.trim()) }
        val midCoord = if (mids.isNotEmpty() && allHaveCoord) {
            mids.joinToString(SEP) { it.location.trim() }
        } else {
            ""
        }

        return Route(
            id = base.id,
            name = name.trim(),
            direction = base.direction,
            originText = origin.name.trim(),
            destText = dest.name.trim(),
            originCoord = validCoord(origin.location),
            destCoord = validCoord(dest.location),
            waypointsText = mids.joinToString(SEP) { it.name.trim() },
            waypointsCoord = midCoord
        )
    }

    /** 合法坐标原样返回（trim 后），非法一律空串。 */
    private fun validCoord(raw: String): String {
        val v = raw.trim()
        return if (AmapClient.isLonLat(v)) v else ""
    }
}
