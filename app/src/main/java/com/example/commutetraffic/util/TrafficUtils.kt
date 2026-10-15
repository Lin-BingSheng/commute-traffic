package com.example.commutetraffic.util

import com.example.commutetraffic.R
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

    // 选推荐路线：优先耗时最短；耗时相近时优先更顺畅
    fun pickRecommended(list: List<RouteTraffic>): RouteTraffic? {
        val ok = list.filter { it.error == null }
        if (ok.isEmpty()) return null
        return ok.minWithOrNull(compareBy({ it.durationSec }, { statusRank(it.worstStatus) }))
    }

    /**
     * 纯函数：生成通知 BigTextStyle 正文（无 android.* 依赖，与 node-ref 一致）。
     * 逐行输出每条候选的状态/耗时/标签，末尾追加推荐路线；多行以 '\n' 拼接。
     * 注意：降级提示（"⚠️ 数据可能不准"）不在本函数内，由 NotificationHelper / 详情页负责前置。
     */
    fun buildNotificationText(direction: Int, results: List<RouteTraffic>): String {
        val lines = results.map { rt ->
            if (rt.error != null) {
                "⚠️ ${rt.route.name}：获取失败"
            } else {
                val extra = if (rt.extraMin > 0) "（多${rt.extraMin}分）" else ""
                "${emoji(rt.worstStatus)} ${rt.route.name} ${rt.durationMin}分·${label(rt.worstStatus)}$extra"
            }
        }
        val recommended = pickRecommended(results)
        val footer = if (recommended != null) "👉 推荐走${recommended.route.name}" else null
        return (lines + (footer?.let { listOf(it) } ?: emptyList())).joinToString("\n")
    }

    private fun statusRank(s: String) = when (s) {
        "畅通" -> 0; "缓行" -> 1; "拥堵" -> 2; "严重拥堵" -> 3; else -> 4
    }
}
