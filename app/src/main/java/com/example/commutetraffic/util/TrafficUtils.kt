package com.example.commutetraffic.util

import com.example.commutetraffic.R
import com.example.commutetraffic.model.CongestedRoad
import com.example.commutetraffic.model.DIR_HOME
import com.example.commutetraffic.model.RouteTraffic
import com.example.commutetraffic.model.TrafficSegment

object TrafficUtils {

    /**
     * 通知展开态色带格数：14 格（色带独占一行，方块之间不加空格）。
     * 宽度账：14 × 1.2 ≈ 16.8，按一行 20 字宽预算留 3.2 余量；16 格只在大字号/窄屏下不安全。
     * 真机若折行，**只改这一个常量**（12 / 16 皆可），Kotlin 与 node-ref/index.js 同步改。
     */
    const val NOTIF_BAND_CELLS = 14

    /** App 详情页色带格数：20 格（屏幕更宽，比通知栏细腻；但绝不为每个 tmc 分段生成 View）。 */
    const val DETAIL_BAND_CELLS = 20

    /**
     * 通知展开态最多显示几条路线。
     * 每条路线占 2 行（说明 + 色带），3 条 = 6 行；展开态预算 7~8 行，故上限就是 3。
     * 超出部分压成一行「另有 N 条更慢」（降级时该行先被裁掉，见 buildNotificationContent）。
     */
    const val MAX_NOTIFICATION_ROUTES = 3

    // 高德返回的 tmc_status 是中文，统一成我们的标准状态
    fun normalizeStatus(raw: String?): String {
        return when {
            raw == null -> "未知"
            raw.contains("严重拥堵") -> "严重拥堵"
            raw.contains("拥堵") -> "拥堵"
            raw.contains("缓行") -> "缓行"
            raw.contains("畅通") -> "畅通"
            else -> "未知"
        }
    }

    fun emoji(status: String): String = when (status) {
        "严重拥堵", "拥堵" -> "🔴"
        "缓行" -> "🟡"
        "畅通" -> "🟢"
        else -> "⚪"
    }

    fun label(status: String): String = when (status) {
        "严重拥堵" -> "严重拥堵"
        "拥堵" -> "拥堵"
        "缓行" -> "缓行"
        "畅通" -> "顺畅"
        else -> "未知"
    }

    // 返回 colors.xml 里的颜色资源 id
    fun colorRes(status: String): Int = when (status) {
        "严重拥堵", "拥堵" -> R.color.status_jam
        "缓行" -> R.color.status_slow
        "畅通" -> R.color.status_smooth
        else -> R.color.status_unknown
    }

    /**
     * Key 掩码：只显示前 4 位与后 4 位，中间固定用 4 个 `*` 代替（定长，不泄露真实长度）。
     * - 空串 / 全空白 -> `""`（调用方据此判断"未配置"）
     * - 长度 <= 8 -> `"****"`（前后 4 位会拼成完整 Key，一律全掩码）
     *
     * 纯函数，无 android.* 依赖，与 node-ref/index.js: maskKey 逐字对应。
     */
    fun maskKey(key: String): String {
        val k = key.trim()
        if (k.isEmpty()) return ""
        if (k.length <= 8) return "****"
        return k.take(4) + "****" + k.takeLast(4)
    }

    // 选推荐路线：优先耗时最短；耗时相近时优先更顺畅
    fun pickRecommended(list: List<RouteTraffic>): RouteTraffic? {
        val ok = list.filter { it.error == null }
        if (ok.isEmpty()) return null
        return ok.minWithOrNull(compareBy({ it.durationSec }, { statusRank(it.worstStatus) }))
    }

    /**
     * 按耗时升序排序。error 非空的路线排在最后（它们没有有效耗时）。
     * 耗时相同时，更顺畅的排前面（用 statusRank）。
     * 稳定排序：完全并列时保持输入顺序。与 node-ref/index.js: sortByDuration 逐字对应。
     */
    fun sortByDuration(list: List<RouteTraffic>): List<RouteTraffic> =
        list.sortedWith(
            compareBy<RouteTraffic>(
                { if (it.error != null) 1 else 0 },
                { it.durationSec },
                { statusRank(it.worstStatus) }
            )
        )

    /**
     * 把路况分段压成固定格数的「色带单元」（通知与 App 共用的核心纯函数）。
     *
     * 算法（与 node-ref/index.js: bandCells 逐字对应）：
     *   1. total = Σ segment.distance；total <= 0 或 cells <= 0 -> 空列表
     *   2. cellWidth = total / cells（浮点）
     *   3. 分段按顺序占 [cursor, cursor+distance)，与每个格求重叠长度，按状态累加票数（Double）
     *   4. 每格取票数最大者；并列时取 statusRank 更大者（更堵，保守）
     *   5. 空票格（分段总距离小于格宽等边界）：先向前找最近的非空格，找不到再向后找
     *
     * 用 Double 累加避免整数截断；不做四舍五入，避免浮点误差导致某些格漏判。
     * 返回的每个元素是标准状态字符串（畅通/缓行/拥堵/严重拥堵/未知）。
     */
    fun bandCells(segments: List<TrafficSegment>, cells: Int): List<String> {
        if (cells <= 0) return emptyList()
        val total = segments.sumOf { it.distance }
        if (total <= 0) return emptyList()

        val cellWidth = total.toDouble() / cells
        val votes = Array(cells) { HashMap<String, Double>() }
        var cursor = 0.0
        for (seg in segments) {
            val segStart = cursor
            val segEnd = cursor + seg.distance
            if (seg.distance <= 0) {
                cursor = segEnd
                continue
            }
            for (i in 0 until cells) {
                val cStart = i * cellWidth
                val cEnd = (i + 1) * cellWidth
                val overlap = minOf(segEnd, cEnd) - maxOf(segStart, cStart)
                if (overlap > 0.0) {
                    votes[i][seg.status] = (votes[i][seg.status] ?: 0.0) + overlap
                }
            }
            cursor = segEnd
        }

        // 票数最大者；并列取更堵（statusRank 更大）
        val out = arrayOfNulls<String>(cells)
        for (i in 0 until cells) {
            var best: String? = null
            var bestVotes = -1.0
            for ((status, v) in votes[i]) {
                val cur = best
                if (v > bestVotes ||
                    (cur != null && v == bestVotes && statusRank(status) > statusRank(cur))
                ) {
                    best = status
                    bestVotes = v
                }
            }
            out[i] = best
        }

        // 空格回填：向前找最近非空格，再不行向后找；都没有 -> 未知
        for (i in 0 until cells) {
            if (out[i] != null) continue
            var j = i - 1
            while (j >= 0 && out[j] == null) j--
            if (j >= 0) {
                out[i] = out[j]
                continue
            }
            var k = i + 1
            while (k < cells && out[k] == null) k++
            out[i] = if (k < cells) out[k] else "未知"
        }
        // 至此 out 已全非空（上面每个分支都赋了值）
        return out.map { it ?: "未知" }
    }

    /** 色带单元 -> emoji 方块（通知栏用，纯文本，不依赖自定义布局）。返回单字符，不要拼多格。 */
    fun bandEmoji(status: String): String = when (status) {
        "畅通" -> "🟩"
        "缓行" -> "🟨"
        "拥堵", "严重拥堵" -> "🟥"
        else -> "⬜"
    }

    /** 色带单元 -> colors.xml 里的颜色资源 id（App 内真色块用）。复用 colorRes 的映射。 */
    fun bandColorRes(status: String): Int = colorRes(status)

    /** 通知四槽位内容（折叠态正文 + 展开态正文 + 标题 + 副标题）。 */
    data class NotificationContent(
        val title: String,
        val subText: String,
        val contentText: String,
        val bigText: String
    )

    /**
     * 里程格式化（统一规则）：
     *   >= 1000m -> "3.2公里"（四舍五入到 0.1 公里；整数公里不带小数，如 "22公里"）
     *   <  1000m -> "800米"
     * 纯函数，无 android.* 依赖，与 node-ref/index.js: formatMeters 逐字对应。
     */
    fun formatMeters(meters: Int): String {
        if (meters < 1000) return "${meters}米"
        val km10 = (meters + 50) / 100  // 整数四舍五入到 0.1 公里，避免浮点误差
        val whole = km10 / 10
        val frac = km10 % 10
        return if (frac == 0) "${whole}公里" else "$whole.${frac}公里"
    }

    /**
     * 路线名截断：超过 12 字 -> 取前 11 字 + "…"，否则原样返回。
     * 仅做纯字符数截断，**严禁**任何「去方向词 / 缩写」式的启发式改写
     * （用户可能把路线命名成「京通快速」「避开国贸的走法」，擅自裁剪会吃掉认路的关键词）。
     * 纯函数，与 node-ref/index.js: shortName 逐字对应。
     */
    fun shortName(name: String): String =
        if (name.length > 12) name.take(11) + "…" else name

    /**
     * 最堵的那一段路：按 [CongestedRoad.meters] 取最大；列表为空返回 null（即「无拥堵」）。
     * 米数并列时保留**首次出现**的那条（maxByOrNull 只在严格更大时替换，与 node 侧 `>` 判断一致）。
     *
     * 纯函数、无 android.* 依赖，与 node-ref/index.js: worstCongestedRoad 逐字对应。
     * 调用方只在 congestedMeters > 0 时取用它（无拥堵时路名没有意义）。
     */
    fun worstCongestedRoad(roads: List<CongestedRoad>): CongestedRoad? =
        roads.maxByOrNull { it.meters }

    /**
     * 纯函数：生成通知的四个槽位文案。
     * 无 android.* 依赖（中文直接硬编码，与 node-ref 保持 1:1 镜像），
     * 与 node-ref/index.js: buildNotificationContent 逐字对应。
     *
     * 分工原则：**title 讲「哪条、多久」，contentText 讲「多难受、堵在哪」**，两者不重复。
     *
     * title      `{状态emoji} {分钟}分 · {short(推荐名)}`
     * subText    `{上班|下班}路况 · {HH:mm}`
     * contentText `{状态词} · 堵{km} · 最堵{路名}`（有拥堵才带后两段；路名缺失时只剩「堵{km}」）
     * bigText    每条路线 **2 行**（按耗时升序，最多 [MAX_NOTIFICATION_ROUTES] 条）：
     *              说明行 `{emoji} {名} {分钟}分 {状态词} [堵{km}]`（推荐那条行首加 `👉 `，
     *                     并在有拥堵时追加 ` 最堵{路名}`）
     *              色带行 14 个 emoji 方块，**不加分隔空格**，左端=出发地、右端=目的地
     *
     * **折行取舍（有意为之）**：推荐那条多了「最堵{路名}」约 5 字，行宽约 27 > 20，
     * 必然折成两行。这是可接受的——色带已经独立成行，折行只会多占一行，**不会吃掉色带**；
     * 这也是「色带独占一行」相对旧版（挤在行尾被折行挤掉）的核心收益。
     *
     * **降级取舍**：degraded == true 时 NotificationHelper 要在 bigText 末行追加提示，
     * 行数预算只剩 8 行，故推荐行**不显示路名**，把推荐行压回一行（3 条路线 = 6 行 + 1 行提示 = 7 行）。
     * 此时路名信息只保留在 contentText 里（锁屏折叠态仍可见）。
     * 降级判定用 `results.any { it.degraded }`，与 NotificationHelper 追加提示的条件**同一口径**，
     * 否则会出现「多了提示行却没省下路名行」的错配。
     *
     * 错误路线 `⚪ {名} 没取到` 排最后（sortByDuration 保证），不画色带；
     * 超过 [MAX_NOTIFICATION_ROUTES] 条只显示前 3 条 + `另有 N 条更慢`。
     *
     * @param direction  DIR_WORK(0) / DIR_HOME(1)
     * @param results    该方向全部候选路线的评估结果（顺序为用户录入顺序，内部会按耗时重排）
     * @param timeLabel  查询时间，形如 "08:05"（由调用方用 SimpleDateFormat 生成后传入）
     */
    fun buildNotificationContent(
        direction: Int,
        results: List<RouteTraffic>,
        timeLabel: String
    ): NotificationContent {
        val dirLabel = if (direction == DIR_HOME) "下班" else "上班"
        // 先排序：列表顺序是用户录入顺序，不能直接拿来展示
        val sorted = sortByDuration(results)
        val recommended = pickRecommended(sorted)

        if (recommended == null) {
            // 全部失败（或无候选）：折叠态/展开态都给出可点击重试的提示
            return NotificationContent(
                title = "⚪ ${dirLabel}路况",
                subText = timeLabel,
                contentText = "路况没取到，点开重试",
                bigText = "⚪ 路况没取到，点开重试"
            )
        }

        // 标题：结论放最大的字 —— 状态圆点 + 耗时 + 路线名（数字前置，名字被截断也不丢关键信息）
        val title = "${emoji(recommended.worstStatus)} ${recommended.durationMin}分 · " +
            shortName(recommended.route.name)
        val subText = "${dirLabel}路况 · $timeLabel"

        // 折叠态正文（锁屏不下拉唯一能看的一行）：只讲「多难受、堵在哪」，不再重复路线名与耗时。
        // 无拥堵 -> 只有状态词；有拥堵但路名缺失 -> 只有「堵{km}」。
        val contentText = buildString {
            append(label(recommended.worstStatus))
            if (recommended.congestedMeters > 0) {
                append(" · 堵").append(formatMeters(recommended.congestedMeters))
                val worst = worstCongestedRoad(recommended.congestedRoads)
                if (worst != null) append(" · 最堵").append(worst.name)
            } else if (recommended.distanceMeters > 0) {
                // 全程不堵时「堵X公里」无处可说，改说全程里程。
                // 否则锁屏正文只剩「顺畅」两个字，那一眼等于什么也没告诉用户。
                append(" · 全程").append(formatMeters(recommended.distanceMeters))
            }
        }

        // 与 NotificationHelper 追加降级提示的条件一致（任一结果 degraded）
        val degraded = results.any { it.degraded }

        val shown = sorted.take(MAX_NOTIFICATION_ROUTES)
        val lines = mutableListOf<String>()
        for (rt in shown) {
            val isRecommended = rt === recommended
            if (rt.error != null) {
                // 取数失败的路线：一行说清，不画色带（画一条空白带会被误读成"全程未知"）
                lines.add("⚪ ${rt.route.name} 没取到")
                continue
            }
            lines.add(
                routeLine(
                    rt,
                    isRecommended = isRecommended,
                    showWorstRoad = isRecommended && !degraded
                )
            )
            val band = bandLine(rt)
            if (band.isNotEmpty()) lines.add(band)
        }

        val hidden = sorted.size - shown.size
        // 降级时先裁掉「另有 N 条更慢」（它是最不值钱的一行），把行数让给降级提示
        if (hidden > 0 && !degraded) lines.add("另有 $hidden 条更慢")

        return NotificationContent(title, subText, contentText, lines.joinToString("\n"))
    }

    /**
     * 单条路线的说明行（与 node-ref/index.js: routeLine 逐字对应）：
     *   推荐那条 `👉 {名} {durationMin}分 {状态词}[ 堵{km}][ 最堵{路名}]`
     *   备选那条 `{E} {名} {durationMin}分 {状态词}[ 堵{km}]`
     * 推荐那条用 `👉` **代替**状态圆点（不并列出现，避免行首两个 emoji 挤占宽度）：
     * 颜色兜底由紧随其后的状态词（缓行/拥堵/顺畅/未知）承担，信息不丢。
     * 分隔符统一为**一个半角空格**（色带已独立成行，说明行不再需要为对齐留两个空格）。
     */
    private fun routeLine(rt: RouteTraffic, isRecommended: Boolean, showWorstRoad: Boolean): String =
        buildString {
            if (isRecommended) append("👉 ") else append(emoji(rt.worstStatus)).append(' ')
            append(rt.route.name)
            append(' ').append(rt.durationMin).append("分 ").append(label(rt.worstStatus))
            if (rt.congestedMeters > 0) {
                append(" 堵").append(formatMeters(rt.congestedMeters))
                if (showWorstRoad) {
                    val worst = worstCongestedRoad(rt.congestedRoads)
                    if (worst != null) append(" 最堵").append(worst.name)
                }
            }
        }

    /**
     * 色带行：通知格数个 emoji 方块连成一串（**格子之间不加空格**，连起来才像一条带子）。
     * segments 为空（无分段 / 总距离 0）时返回空串，调用方跳过该行。
     */
    private fun bandLine(rt: RouteTraffic): String =
        bandCells(rt.segments, NOTIF_BAND_CELLS).joinToString("") { bandEmoji(it) }

    private fun statusRank(s: String) = when (s) {
        "畅通" -> 0; "缓行" -> 1; "拥堵" -> 2; "严重拥堵" -> 3; else -> 4
    }
}
