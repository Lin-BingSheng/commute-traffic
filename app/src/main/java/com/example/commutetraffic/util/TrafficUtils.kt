package com.example.commutetraffic.util

import com.example.commutetraffic.R
import com.example.commutetraffic.model.DIR_HOME
import com.example.commutetraffic.model.RouteTraffic

object TrafficUtils {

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
     * 纯函数：生成通知的四个槽位文案（设计文档「方案 B」）。
     * 无 android.* 依赖（中文直接硬编码，与 node-ref 保持 1:1 镜像），
     * 与 node-ref/index.js: buildNotificationContent 逐字对应。
     *
     * 降级提示不在本函数内：由展示层 NotificationHelper 负责（标题前缀 ⚠️ + 展开态末行追加资源文案），
     * 以保证纯函数可测、可镜像。
     *
     * @param direction  DIR_WORK(0) / DIR_HOME(1)
     * @param results    该方向全部候选路线的评估结果（顺序为用户录入顺序）
     * @param timeLabel  查询时间，形如 "08:05"（由调用方用 SimpleDateFormat 生成后传入）
     */
    fun buildNotificationContent(
        direction: Int,
        results: List<RouteTraffic>,
        timeLabel: String
    ): NotificationContent {
        val dirLabel = if (direction == DIR_HOME) "下班" else "上班"
        val recommended = pickRecommended(results)

        if (recommended == null) {
            // 全部失败（或无候选）：折叠态/展开态都给出可点击重试的提示
            return NotificationContent(
                title = "⚪ ${dirLabel}路况",
                subText = timeLabel,
                contentText = "路况没取到，点开重试",
                bigText = "⚪ 路况没取到，点开重试"
            )
        }

        // 其余候选（按引用剔除推荐那条；推荐可能不在列表第 0 位）
        val others = results.filter { it !== recommended }

        // 标题：结论放最大的字 —— 状态圆点 + 耗时 + 路线名（数字前置，名字被截断也不丢关键信息）
        val title = "${emoji(recommended.worstStatus)} ${recommended.durationMin}分 · ${shortName(recommended.route.name)}"
        val subText = "${dirLabel}路况 · $timeLabel"

        // 折叠态正文
        val contentText = if (others.isEmpty()) {
            // 仅 1 条：给全程里程
            "全程${formatMeters(recommended.distanceMeters)} · 一路${label(recommended.worstStatus)}"
        } else {
            // 有备选：只放「最优备选」；若最优备选是失败路线，显示查询失败
            val bestAlt = pickRecommended(others) ?: others[0]
            if (bestAlt.error != null) {
                "备选 ${bestAlt.route.name} 查询失败"
            } else {
                "备选 ${emoji(bestAlt.worstStatus)}${bestAlt.route.name} ${bestAlt.durationMin}分 · ${label(bestAlt.worstStatus)}"
            }
        }

        // 展开态：第 1 行必须是「推荐那条」（避免"第 0 条 ≠ 推荐"的实现坑），其余按原顺序
        val lines = mutableListOf<String>()
        val single = others.isEmpty()
        val head = StringBuilder()
        head.append(
            "${emoji(recommended.worstStatus)} 建议走【${recommended.route.name}】" +
                "${recommended.durationMin}分 · ${label(recommended.worstStatus)}"
        )
        if (single) head.append(" · 全程${formatMeters(recommended.distanceMeters)}")
        if (recommended.congestedMeters > 0) head.append(" · 堵${formatMeters(recommended.congestedMeters)}")
        lines.add(head.toString())

        for (rt in others) {
            if (rt.error != null) {
                lines.add("⚪ 【${rt.route.name}】查询失败")
            } else {
                // 层级标记统一用可见符号 "›"（U+203A），不用空白做层级缩进：
                // 行首空白不保证占位 —— 实测 U+3000 与半角空格在行首均不占宽（行内空格正常），故改用可见符号。
                val sb = StringBuilder(
                    "› 备选【${rt.route.name}】${rt.durationMin}分 · ${label(rt.worstStatus)}"
                )
                if (rt.congestedMeters > 0) sb.append(" · 堵${formatMeters(rt.congestedMeters)}")
                lines.add(sb.toString())
            }
        }

        return NotificationContent(title, subText, contentText, lines.joinToString("\n"))
    }

    private fun statusRank(s: String) = when (s) {
        "畅通" -> 0; "缓行" -> 1; "拥堵" -> 2; "严重拥堵" -> 3; else -> 4
    }
}
