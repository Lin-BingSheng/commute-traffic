package com.example.commutetraffic.util

import com.example.commutetraffic.model.Route

/**
 * 路线反向（起点↔终点、途经点倒序），供「从上班路线反向复制」一键生成下班路线。
 *
 * **快照语义**：点一次生成一份普通路线，之后两边各自独立；改了上班路线再点一次，
 * 只补新增的（判重键已存在就跳过），不覆盖用户在下班侧做过的调整。
 *
 * **本文件没有 Node 镜像，这是刻意的**：RouteMirror 只做本地路线数据变换，
 * 不参与解析（parseAmapV5）、不参与推荐、不产出通知文案，因此不存在跨端契约。
 * 在 `node-ref/index.js` 里找不到同名函数属于预期，不要误判成漏了镜像、更不要为了
 * 「让两边函数名成对」而在这里或那边补一个空壳。
 */
object RouteMirror {
    /** 途经点文字 / 坐标串的分隔符（与 RouteStore、RouteEditActivity 的保存格式一致）。 */
    private const val SEP = ";"

    /**
     * 把一条路线反向：起点↔终点互换、途经点列表倒序、direction 换成新方向。
     *
     * 途经点倒序的前提是 waypointsText 与 waypointsCoord **等长**（一个文字对应一个坐标）。
     * 不等长说明数据有残缺（旧版本可能存过半截坐标串），此时**丢弃全部途经点**、只反序起终点：
     * 错位的坐标串会让高德驾车接口拿到非法 waypoints，比丢掉途经点严重得多。
     *
     * 名称原样保留（不替换方向词、不加后缀）：上下班本来就在不同区块，不靠名称区分方向。
     */
    fun reverse(src: Route, newId: String, newDirection: Int): Route {
        val texts = splitNonBlank(src.waypointsText)
        val coords = splitNonBlank(src.waypointsCoord)
        // 三种情况分开处理，不能一律用「等长」判断：
        //   1. coords 整体为空 —— 未配 Key 时保存的路线就是这样（没有坐标可存）。
        //      这是**正常状态**，不是残缺：只倒序文字、坐标留空，途经点不能丢。
        //   2. 两侧都非空且等长 —— 正常配对，都倒序。
        //   3. 两侧都非空但数量对不上 —— 真残缺。必须整体丢弃：
        //      文字与坐标一旦错位，会把「丢掉途经点」换成「导航到错地方」，后者严重得多。
        val keep = texts.isNotEmpty() && (coords.isEmpty() || texts.size == coords.size)
        return Route(
            id = newId,
            name = src.name,
            direction = newDirection,
            originText = src.destText,
            destText = src.originText,
            originCoord = src.destCoord,
            destCoord = src.originCoord,
            waypointsText = if (keep) texts.asReversed().joinToString(SEP) else "",
            waypointsCoord = if (keep && coords.isNotEmpty()) coords.asReversed().joinToString(SEP) else ""
        )
    }

    /**
     * 从一批源路线生成镜像，跳过已存在的。
     *
     * 判重键用坐标而不是名称：originCoord|destCoord|waypointsCoord。
     * 坐标是路线的事实身份，名称只是标签（用户随时可能改名）。
     * 坐标为空时逐字段退回用文字判重（未配 Key 时保存的路线没有坐标）。
     *
     * @param idGen 每生成一条才调用一次。**必须保证同批唯一** —— `RouteStore.nextId()`
     *   是 `"r_" + 毫秒`，批量调用会撞成同一个 id，导致之后 update / remove 命中错条目。
     */
    fun mirror(
        sources: List<Route>,
        existing: List<Route>,
        newDirection: Int,
        idGen: () -> String
    ): List<Route> {
        val seen = HashSet<String>()
        for (r in existing) seen.add(keyOf(r))

        val out = mutableListOf<Route>()
        for (src in sources) {
            // 先用空 id 试算反向结果：判重键只由起终点 / 途经点决定，算它不必消耗 id，
            // 否则被跳过的条目也会占掉一个序号（虽然无害，但会让 id 与新增条数对不上）。
            val probe = reverse(src, "", newDirection)
            // add 返回 false = 键已在集合里（既有路线，或本批更早的那条）-> 跳过。
            // 命中时键本来就在集合中，等于「跳过的也已在集合里」，同一批不会重复添加。
            if (!seen.add(keyOf(probe))) continue
            out.add(reverse(src, idGen(), newDirection))
        }
        return out
    }

    /**
     * 判重键：坐标优先、逐字段回退到文字。
     *
     * 逐字段（而不是「整体无坐标才用文字」）是为了让「起点有坐标、途经点没有」这类
     * 半配置路线也能稳定判重；两种干净状态（全有坐标 / 全无坐标）下行为一致。
     */
    private fun keyOf(r: Route): String = listOf(
        r.originCoord.ifBlank { r.originText },
        r.destCoord.ifBlank { r.destText },
        r.waypointsCoord.ifBlank { r.waypointsText }
    ).joinToString("|")

    /**
     * 按 `;` 拆分并去掉空项：`"".split(";")` 会得到 `[""]`，
     * 直接参与计数会让「无途经点」被算成 1 个，与坐标串长度对不上。
     */
    private fun splitNonBlank(raw: String): List<String> =
        if (raw.isBlank()) emptyList()
        else raw.split(SEP).map { it.trim() }.filter { it.isNotEmpty() }
}
