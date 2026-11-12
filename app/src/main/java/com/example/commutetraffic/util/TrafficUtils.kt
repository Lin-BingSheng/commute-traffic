package com.example.commutetraffic.util

import com.example.commutetraffic.R
import com.example.commutetraffic.model.CongestedRoad
import com.example.commutetraffic.model.DIR_HOME
import com.example.commutetraffic.model.RouteTraffic
import com.example.commutetraffic.model.TrafficSegment

object TrafficUtils {

    /**
     * 通知展开态色带格数：14 格（色带独占一行，方块之间不加空格）。
     *
     * **格数是产品定的「看几段」的粒度，不是设备宽度的推算结果**：14 段能看出红黄分布，
     * 又不至于细到读不出「哪一段红」。它不随屏幕、字体、ROM 通知模板变化，换机型不重新标定。
     * 一行放不下时由系统从右往左省略，先丢色带尾段；代码不做任何宽度判定。
     * 要改粒度就改这一个常量，Kotlin 与 node-ref/index.js 同步改。
     */
    const val NOTIF_BAND_CELLS = 14

    /**
     * 通知**折叠态**（锁屏）色带格数：4 格。
     *
     * 与 [NOTIF_BAND_CELLS]（展开态 14 格）分开，是因为两处要说的详略不一样：
     * 锁屏只是「瞄一眼」，4 段足够判断堵在头还是尾；展开态才是给用户认真比几条路线用的。
     * 与展开态一样，**4 是产品粒度、不是设备宽度的推算结果**，不随屏幕、字体、ROM 变化。
     *
     * 折叠态正文固定按「结论 → 两个半角空格 → 色带」输出，色带在行尾。窄屏或大字号下
     * 由系统从右往左省略，先丢的是色带尾段，保住「拥堵」这个结论；代码不做任何宽度判定。
     *
     * 与 node-ref/index.js: NOTIF_BAND_CELLS_COLLAPSED 逐字对应。
     */
    const val NOTIF_BAND_CELLS_COLLAPSED = 4

    /**
     * **已停用**：详情页改用 `widget/BandView` 直接按原始 tmc 分段绘制（一条路 100~200 段，
     * 每段宽度 = 控件宽度 × 该段距离 / 总距离），不再把路压成固定 20 格。
     *
     * 常量保留**只为 node 镜像**（`node-ref/index.js: DETAIL_BAND_CELLS`、`test.js` 的 20 格用例、
     * `verify_iter2.js` 的三边常量核对）继续成立；**不要再拿它做 UI**。
     * 通知栏不读它 —— 通知栏用 [NOTIF_BAND_CELLS]（14 格）。
     */
    @Deprecated("详情页已改用 BandView 按原始 tmc 分段绘制；常量仅保留给 node 镜像与回归用例")
    const val DETAIL_BAND_CELLS = 20

    /**
     * 通知展开态最多显示几条路线。
     * 每条路线最多 2 行（说明行 + 色带行），3 条 = 6 行（+ title 1 行 = 7 行，落在展开态预算内；
     * 旧的三行格式是 10 行，第三条的色带必被系统截掉）。
     * 超出部分压成一行「另有 N 条更慢」（降级时该行先被裁掉，见 [buildNotificationContent]）。
     */
    const val MAX_NOTIFICATION_ROUTES = 3

    /**
     * 详情页「拥堵路段清单」一行的宽度预算（口径同 [displayWidth]：汉字 = 1、ASCII = 0.5）。
     *
     * 换算：条目宽 1216px（真机实测屏宽）− 左右各 12dp 内边距 = 1138px ≈ 350dp；
     * 13sp 的汉字宽约 13dp，一行也就约 26 个字。这里取 24 —— 贴着 26 写，
     * 换台窄一点的机器、或者用户把系统字体调大一档，这一行立刻折成两行，
     * 而这一行折行会把三条路线的色带间距推开、横向对比就散了。
     *
     * 只在**折叠态**用它决定截到哪；展开态一律给全部（用户自己点的，折行也认）。
     */
    const val ROADS_LINE_MAX_WIDTH = 24.0

    /** 路段清单里段落之间的连接符（展开、折叠、截断后缀都用它，别各写一份）。 */
    private const val ROADS_SEP = " · "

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

    /**
     * 色带 / 路线折线用的**填充色**：对齐高德的观感（更亮的绿黄红）。
     * 只用于大面积色块，不用于文字。
     */
    fun bandColorRes(status: String): Int = when (status) {
        "严重拥堵" -> R.color.status_heavy
        "拥堵" -> R.color.status_jam
        "缓行" -> R.color.status_slow
        "畅通" -> R.color.status_smooth
        else -> R.color.status_unknown
    }

    /**
     * 文字用的**前景色**：保持原来的深色调，保证在浅色卡片上的对比度。
     * 保留 [colorRes] 这个名字是因为详情页的状态行已经在用它。
     */
    fun colorRes(status: String): Int = when (status) {
        "严重拥堵" -> R.color.status_heavy_text
        "拥堵" -> R.color.status_jam_text
        "缓行" -> R.color.status_slow_text
        "畅通" -> R.color.status_smooth_text
        else -> R.color.status_unknown_text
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
     * 把路况分段压成固定格数的「色带单元」（**仅通知栏色带使用**的核心纯函数）。
     *
     * 通知栏是字符网格：14 个 emoji 就要占满一行，所以必须先把 196 段压成 14 格。
     * App 详情页**不再用它**：详情页是像素画布，直接按分段距离比例 drawRect
     * （见 `widget/BandView`），段数不受格数限制。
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

    /**
     * 色带单元 -> emoji 方块（通知栏用，纯文本，不依赖自定义布局）。返回单字符，不要拼多格。
     *
     * 对齐高德路况图例的四级配色：绿（畅通）/ 黄（缓行）/ 橙（拥堵）/ 红（严重拥堵）/ 灰（无数据）。
     * 纯文本方块里没有「深红」，所以按色深递进用 🟧 表示拥堵、🟥 表示严重拥堵 ——
     * **这两档必须可区分**，不能合并成同一个字符。
     */
    fun bandEmoji(status: String): String = when (status) {
        "畅通" -> "🟩"
        "缓行" -> "🟨"
        "拥堵" -> "🟧"
        "严重拥堵" -> "🟥"
        else -> "⬜"
    }

    /** 通知四槽位内容（折叠态正文 + 展开态正文 + 标题 + 副标题）。 */
    data class NotificationContent(
        val title: String,
        /**
         * **已停用槽位**：`NotificationHelper` 不再调 `setSubText`，本字段恒为 `""`。
         * 保留字段只是为了让「四槽位」结构与 node-ref 镜像不变；要删需同步契约 §7。
         * 停用原因见 [buildNotificationContent]（给 title 腾宽度）。
         */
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
     *
     * **通知标题已不再调用本函数**（2026-10 起路线名放在 title 最前面，全名展示，被系统截断的也是它
     * 后半的「N分」，不影响识别是哪条路线）。保留为公共纯函数：契约与 node-ref 仍以它为准。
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
     * 状态行：`{状态词}[ · 堵{里程}][ · 最堵{路名}]`。
     *
     * **详情页折叠态**（`RouteDetailActivity` 的 `resStatus`）用这一个函数；通知里它只出现在
     * **单条路线的展开态那一行**（只有 1 条时不跟别人比，折行不掉信息，所以路名照给）。分支：
     * - 无拥堵（congestedMeters <= 0）-> 只有状态词；
     * - 有拥堵 -> 追加「堵{里程}」；`congestedRoads` 非空时再追加「最堵{路名}」
     *   （路名缺失时只有「堵{里程}」，不出现半截的「最堵」）。
     *
     * 通知折叠态**不用**它（改用 [statusShort]，与它前两段一样、去掉「最堵{路名}」）；
     * 展开态的多路线行（[notifRowLine]）也不给路名 —— 那两行是「结论 + 色带」的固定顺序，
     * 塞第五个字段只会挤掉更重要的信息，而路名只在单条路线、用户想细看时才有意义。
     * 详情页折叠态在「全程不堵」时由调用处（`RouteDetailActivity.render`）补一句「 · 全程{km}」——
     * 它拼完这一行就是详情页折叠态的全部文字，所以这一行必须自己把里程说清，不能指望别的行。
     * **本函数一个字都不改**（详情页依赖它）。
     *
     * 纯函数、无 android.* 依赖（中文硬编码以保持与 node 镜像），与 node-ref/index.js: statusLine 逐字对应。
     */
    fun statusLine(rt: RouteTraffic): String = buildString {
        append(label(rt.worstStatus))
        if (rt.congestedMeters > 0) {
            append(" · 堵").append(formatMeters(rt.congestedMeters))
            val worst = worstCongestedRoad(rt.congestedRoads)
            if (worst != null) append(" · 最堵").append(worst.name)
        }
    }

    /**
     * 详情页「拥堵路段清单」的一行文本。
     *
     * - `expanded = true`：全部路段，` · ` 连接，每段 `{路名} {里程}`（路名与米数之间一个空格）。
     * - `expanded = false`：按**起点→终点**顺序（= [RouteTraffic.congestedRoads] 的原始顺序，
     *   解析层已按首次出现排序，这里**不许再排**）逐段累加，放不下就截断，
     *   末尾追加 ` · 另 N 处`（N = 没显示出来的处数）。宽度口径见 [ROADS_LINE_MAX_WIDTH]。
     * - 空列表 → `""` + false（调用方据此把整行收起）。
     *
     * 为什么要截断而不是让它自然折行：这一页的价值是「几条路线的色带上下紧挨、一眼横向对比
     * 红色分布」。只要有一条路线的路段行折成两行，三条色带的间距就被拉散了 —— 真机实测
     * 折叠 81.2dp / 全展开 146.5dp，差出来的就是这种感觉。所以默认只给一行，想全看的人自己点。
     *
     * **截断时后缀的宽度必须算进预算**（这一条踩过坑）：先按段落宽度累加决定留下几段，
     * 但截断之后还要挂 ` · 另 N 处`，它的宽度（` · ` 2 + `另 N 处` 3.5 ≈ 5.5）没算进去的话，
     * 就会出现「算出来没超 24，拼上后缀变成 24.5」—— 照样折行，而折行正是这个函数要避免的事。
     * 所以判定要截断之后，从末尾**逐段往回丢**、N 相应加一，直到「正文 + 后缀」真的放得下。
     * 不采用「构建时统一预留一个常数」的写法：那会让本来正好放得下两段的正常情况退化成只放一段。
     *
     * **第一段无条件保留**：第一段单独就超预算（路名很长）时也不截成空串 —— 空串等于这一行
     * 白占位置，用户还看不出是哪一段堵。这时「是否被截断」仍按「有没有段落被藏起来」算，
     * 所以只有一段时不会给展开箭头：点开看到的内容一模一样，给箭头是骗人。
     * 这种「首段自己就超预算」的情况是唯一允许这一行折两行的例外，代价换的是「能看见哪段堵」。
     *
     * 纯函数、无 android.* 依赖，可单独跑 JVM 单测（`TrafficUtilsTest`）。
     *
     * @return Pair(要显示的文本, 是否有段落被藏起来)
     */
    fun roadsLine(
        roads: List<CongestedRoad>,
        expanded: Boolean,
        maxWidth: Double = ROADS_LINE_MAX_WIDTH
    ): Pair<String, Boolean> {
        if (roads.isEmpty()) return "" to false
        val parts = roads.map { "${it.name} ${formatMeters(it.meters)}" }
        if (expanded) return parts.joinToString(ROADS_SEP) to false

        val kept = mutableListOf<String>()
        var width = 0.0
        for (part in parts) {
            // 除第一段以外，每多一段要多算一个连接符的宽度
            val add = displayWidth(part) + if (kept.isEmpty()) 0.0 else displayWidth(ROADS_SEP)
            if (kept.isNotEmpty() && width + add > maxWidth) break
            kept.add(part)
            width += add
        }
        if (kept.size == parts.size) return kept.joinToString(ROADS_SEP) to false

        // 要截断了：后缀 ` · 另 N 处` 也要占地方，所以从末尾逐段丢掉，直到整行真的放得下。
        // 循环里每次都按当前 hidden 重新拼文本再量：N 从 9 变 10 会多半个字宽，不能只量一次。
        var hidden = parts.size - kept.size
        var text: String
        while (true) {
            text = kept.joinToString(ROADS_SEP) + ROADS_SEP + "另 $hidden 处"
            // 至少保留第一段：只剩一段还放不下，就只能让它折行（见 KDoc 的例外说明）
            if (displayWidth(text) <= maxWidth || kept.size <= 1) break
            kept.removeAt(kept.size - 1)
            hidden++
        }
        return text to true
    }

    /**
     * 纯函数：生成通知的四个槽位文案。逐字规格见 `docs/notification-copy-spec.md`（该文案链的唯一真相源）。
     * 无 android.* 依赖（中文直接硬编码，与 node-ref 保持 1:1 镜像），
     * 与 node-ref/index.js: buildNotificationContent 逐字对应。
     *
     * 三个原则 + 一条基准（所有取舍都从这里来）：
     * 1. **一个槽位只说一件事，且说这件事的那一半** —— title 说「谁 + 多久」，
     *    折叠态正文说「多难受」，展开态说「其他选项 + 堵在哪」。
     * 2. **凡是两种状态都能看到的信息，只写在 title 里** —— 展开态走 `BigTextStyle`，
     *    `contentText` 会被 `bigText` 顶掉而不再渲染。所以「上班还是下班」只能放 title。
     * 3. **结论在前、颜色在后** —— 通知栏从右往左省略，丢色带尾段可以忍，丢「拥堵」这个词不行。
     * 基准：**通知链不做任何宽度判定** —— 不按像素算一行能放几个字、不按设备决定输出几格。
     *    本函数只输出固定的字段顺序，一行放不下交给系统省略；[NOTIF_BAND_CELLS] /
     *    [NOTIF_BAND_CELLS_COLLAPSED] 是产品定的分段粒度，与设备无关，换机型不需要重新标定。
     *
     * title      `{方向} {路线名全名} {分钟}分`，例：`上班 海翔大道 27分`。
     *            **方向钉在第 1 个字段**：通知栏从右往左省略，名字尾部和耗时可能被吃掉，
     *            方向在最前面就永远保得住。
     *            **不放状态 emoji**：折叠态第二行已经有「状态词 + 色带」两个颜色信号，title 再来一个是第三个。
     *            路线名**用全名、不主动截断**：能显示多少由系统决定，代码不做截断也不做宽度自检。
     * subText    **固定空串，槽位已停用**（`NotificationHelper` 不再调 `setSubText`）。
     *            Android 12+ 把 subText 与 title 挤在同一行并叠加系统时间标签，把它停用后整行归 title。
     *            data class 字段保留，只是不再有值。
     * contentText 折叠态正文（锁屏唯一一行）：`{状态词} · [{路名}]{里程}` + **两个半角空格** +
     *            4 格色带（[NOTIF_BAND_CELLS_COLLAPSED]）。色带在**行尾**，被系统省略时先丢带子尾段；
     *            这里没有「放不放得下」的判断，输出顺序本身就是适配策略。
     *            色带为空（无分段 / 总距离 0）时退化为纯文字，**行尾不留空格**。
     *            锁屏**不再**出现总里程（用户原话：「公里数对于通勤前看一眼路况来说是没有意义」）。
     * bigText    按 `shown.size` 分两种行格式（**只看这一个数**，含失败路线）：
     *            - `shown.size == 1`：畅通 -> `全程没有堵点`；其余 -> `statusShort(rt)`（与折叠态同源）。
     *              不写名字和耗时（title 已说），下一行是 14 格色带 —— 共 2 行。
     *            - `shown.size >= 2`：每条路线 `{名} {n}分 {状态}[ {里程}]`（里程含缓行里程，无「堵」字）
     *              + 下一行 14 格色带 —— 每条 2 行，最多 [MAX_NOTIFICATION_ROUTES] 条 = 6 行。
     *            两种格式都**不放状态 emoji**（颜色由紧跟其后的色带表达）。
     *            错误路线 `⚪ {名} 没取到` 只占 **1 行**、不画色带，排最后；
     *            超出 [MAX_NOTIFICATION_ROUTES] 时末行 `另有 N 条更慢`（降级时该行先被裁掉）。
     *
     * **「推荐」标识已取消**（2026-10）：按耗时排序后第一条就是最快的那条，排序本身就是推荐，
     * 不再给某一条加箭头前缀（隐式推荐 = 第一条）。
     *
     * **降级**：本函数不为降级删任何内容；唯一保留的降级裁剪是「另有 N 条更慢」——
     * 降级时 `NotificationHelper` 要多占一行提示（`⚠️` 前缀 + 末行 `R.string.degraded_hint`），
     * 故先裁掉这行最不值钱的截断提示。判定口径 `results.any { it.degraded }` 与
     * NotificationHelper 追加提示的条件**同一口径**，否则会出现「多了提示行却没省下行」的错配。
     *
     * @param direction  DIR_WORK(0) / DIR_HOME(1)
     * @param results    该方向全部候选路线的评估结果（顺序为用户录入顺序，内部会按耗时重排）
     * @param timeLabel  查询时间（形如 "08:05"）。**本版不参与任何槽位**（「预计几点到」是 P1，
     *                   见规格 §10），保留参数只为让四槽位镜像签名与调用方保持不变。
     */
    @Suppress("UNUSED_PARAMETER")
    fun buildNotificationContent(
        direction: Int,
        results: List<RouteTraffic>,
        timeLabel: String
    ): NotificationContent {
        val dirLabel = if (direction == DIR_HOME) "下班" else "上班"
        // 先排序：列表顺序是用户录入顺序，不能直接拿来展示；排序后第一条 = 隐式推荐
        val sorted = sortByDuration(results)
        val recommended = pickRecommended(sorted)

        if (recommended == null) {
            // 全部失败（或无候选）：折叠态/展开态都给出可点击重试的提示（本分支行为不变）
            return NotificationContent(
                title = "⚪ ${dirLabel}路况",
                subText = "",
                contentText = "路况没取到，点开重试",
                bigText = "⚪ 路况没取到，点开重试"
            )
        }

        // 方向只放得进 title：展开态里 contentText 不渲染，写在别处就只能锁屏看到
        val title = "$dirLabel ${recommended.route.name} ${recommended.durationMin}分"
        // subText 停用（恒空串）：把整条宽度让给 title，原因见 KDoc
        val subText = ""

        // 折叠态正文：结论（状态词 + 里程，有路名时路名紧贴里程前）在前，色带在后；色带为空时行尾不留空格
        val bandCollapsed = bandLine(recommended, NOTIF_BAND_CELLS_COLLAPSED)
        val head = statusShort(recommended)
        val contentText = if (bandCollapsed.isEmpty()) head else head + "  " + bandCollapsed

        // 与 NotificationHelper 追加降级提示的条件一致（任一结果 degraded）
        val degraded = results.any { it.degraded }

        val shown = sorted.take(MAX_NOTIFICATION_ROUTES)
        // 行格式只看条目数（含失败路线）：只剩一条成功、另一条失败时，成功那条也必须带名字
        val multi = shown.size >= 2

        val lines = mutableListOf<String>()
        for (rt in shown) {
            if (rt.error != null) {
                // 取数失败的路线：一行说清，不画色带（画一条空白带会被误读成"全程未知"）
                lines.add("⚪ ${rt.route.name} 没取到")
                continue
            }
            lines.add(if (multi) notifRowLine(rt) else notifSingleLine(rt))
            val band = bandLine(rt)
            if (band.isNotEmpty()) lines.add(band)
        }

        val hidden = sorted.size - shown.size
        // 降级时裁掉「另有 N 条更慢」，把行数让给降级提示（唯一保留的降级裁剪）
        if (hidden > 0 && !degraded) lines.add("另有 $hidden 条更慢")

        return NotificationContent(title, subText, contentText, lines.joinToString("\n"))
    }

    /**
     * 展开态、**只有 1 条路线**时的那一行说明。
     *
     * 与折叠态同源（同一个 [statusShort]），是同一条事实在两态各出现一次，不是两套说法：
     * - 畅通（`worstStatus == "畅通"`）-> `全程没有堵点`（全通畅只剩一句确认）；
     * - 其余（缓行 / 拥堵 / 严重拥堵 / 未知）-> [statusShort]。
     *
     * 过去「无拥堵一律输出『全程没有堵点』」会让纯缓行路线误报「全程没有堵点」——
     * 缓行也是堵的一种、只是不记录路名。改为「只有畅通才报全通畅」，缓行走 [statusShort]
     * 输出 `缓行 · 800米`，消除误报（真机实测「缓行 + 全绿色带」却显示「全程没有堵点」的矛盾根源）。
     *
     * 只有 1 条路线时这一行**允许折行**（路名不截断）：没有别的路线要跟它上下对比，折行不会打散版面。
     * 与 node-ref/index.js: notifSingleLine 逐字对应。
     */
    internal fun notifSingleLine(rt: RouteTraffic): String =
        if (rt.worstStatus == "畅通") "全程没有堵点" else statusShort(rt)

    /**
     * 展开态、**2 条及以上**时每条路线的那一行说明：
     * `{路线名}␣{分钟}分␣{状态词}[␣{里程}]`（字段之间全部一个半角空格）。
     *
     * 与 [statusShort] 共用同一个里程 m（含缓行里程）：缓行也给里程。
     * 不含「堵」字（状态词已说明这串数字是什么）；不带路名（对比表的行，路名由锁屏那一行给，无需逐条报）。
     *
     * 多条路线时每一行必须自报姓名和耗时，否则读者没法把行和路线对上 —— 横向对比就是展开态存在的理由。
     * 分隔符用单空格而不是 ` · `：表格行字段多，每处 ` · ` 多花 1 个字。
     *
     * 与 node-ref/index.js: notifRowLine 逐字对应。
     */
    internal fun notifRowLine(rt: RouteTraffic): String = buildString {
        append(rt.route.name).append(' ').append(rt.durationMin).append("分 ")
        append(label(rt.worstStatus))
        val m = if (rt.congestedMeters > 0) rt.congestedMeters
                else if (rt.worstStatus == "缓行") slowMeters(rt.segments) else 0
        if (m > 0) append(' ').append(formatMeters(m))
    }

    /**
     * 缓行里程：仅统计 `segments` 中 `status == "缓行"` 的分段距离之和。
     *
     * 不改数据模型、不改 [RouteTraffic.congestedMeters] 的语义（后者只统计拥堵 / 严重拥堵）。
     * 缓行段的路名不记录（见 [buildNotificationContent] 的窄口径说明 / 规格 §11），
     * 所以缓行里程拼进文案时**不带路名**。
     *
     * 纯函数、无 android.* 依赖，与 node-ref/index.js: slowMeters 逐字对应。
     */
    internal fun slowMeters(segments: List<TrafficSegment>): Int =
        segments.filter { it.status == "缓行" }.sumOf { it.distance }

    /**
     * 折叠态正文主体 + 展开态单路线行：**同一函数**。
     * `{状态词} · [{路名}]{里程}`（路名与里程紧贴，中间不加空格）。
     *
     * 缓行与拥堵统一句式（用户拍板）：都走「状态 · 里程」，不再写「堵」字
     * （状态词已经把「这串数字是什么」说清楚了，再补一个「堵」字是同一件事说第三次）。
     * 里程 m 三种行共用：
     *   - `congestedMeters > 0` -> 拥堵分支，里程 = congestedMeters，路名取自 [worstCongestedRoad]；
     *   - `worstStatus == "缓行"` -> 缓行里程 = [slowMeters]，缓行段不记录路名，故不带路名；
     *   - 其余（顺畅 / 未知）-> 0，不拼里程。
     * 路名缺位（`congestedRoads` 为空，或取到的路名为空串）时退化为 `{状态词} · {里程}`，句式不变。
     *
     * 纯函数、无 android.* 依赖，与 node-ref/index.js: statusShort 逐字对应。
     */
    internal fun statusShort(rt: RouteTraffic): String = buildString {
        append(label(rt.worstStatus))
        val m = if (rt.congestedMeters > 0) rt.congestedMeters
                else if (rt.worstStatus == "缓行") slowMeters(rt.segments) else 0
        if (m > 0) {
            append(" · ")
            val road = worstCongestedRoad(rt.congestedRoads)
            if (road != null && road.name.isNotBlank()) append(road.name)
            append(formatMeters(m))
        }
    }

    /**
     * 估算**纯文字行**的显示宽度（汉字/全角 = 1，ASCII = 0.5；按 UTF-16 码元逐个计数，
     * 与 JS 的 charCodeAt 循环一致）。
     *
     * 只用于**详情页路段清单**（[ROADS_LINE_MAX_WIDTH]）的截断判定。**不参与任何输出**，
     * **通知链上不再有任何调用者**：通知文案不做宽度判定，格数是产品粒度、不是量出来的。
     *
     * **绝对不要拿它量色带**：一个 🟩 是代理对，这里按 2 个 UTF-16 码元算 2.0，
     * 与视觉宽度完全不是一回事。色带格数（折叠 4 / 展开 14）与设备无关，不进这个函数。
     *
     * 与 node-ref/index.js: displayWidth 逐字对应。
     *
     * `internal` 而不是 `private`：详情页路段清单的截断单测要直接量它，
     * 那条不变量如果不能在测试里直接量，就只能靠肉眼核对字符串，等于没锁。
     */
    internal fun displayWidth(s: String): Double {
        var w = 0.0
        for (c in s) w += if (c.code < 0x80) 0.5 else 1.0
        return w
    }

    /**
     * 色带行：`cells` 个 emoji 方块连成一串（**格子之间不加空格**，连起来才像一条带子）。
     *
     * @param cells 格数：展开态用 [NOTIF_BAND_CELLS]（14），折叠态用 [NOTIF_BAND_CELLS_COLLAPSED]（4）。
     *              **格数是产品定的分段粒度，与设备无关，不进 [displayWidth]**，理由见那个函数的注释。
     * segments 为空（无分段 / 总距离 0）时返回空串，调用方据此跳过该行 / 不留行尾空格。
     */
    private fun bandLine(rt: RouteTraffic, cells: Int = NOTIF_BAND_CELLS): String =
        bandCells(rt.segments, cells).joinToString("") { bandEmoji(it) }

    private fun statusRank(s: String) = when (s) {
        "畅通" -> 0; "缓行" -> 1; "拥堵" -> 2; "严重拥堵" -> 3; else -> 4
    }
}
