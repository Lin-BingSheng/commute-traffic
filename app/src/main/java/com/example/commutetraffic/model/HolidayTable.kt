package com.example.commutetraffic.model

import java.io.Serializable

/**
 * 一张「放假安排」表：放假日集合 + 补班日集合。
 * 法定工作日 = 补班日 ∪（周一~周五 且 不在放假日）。
 *
 * 纯数据、无 `android.*` 依赖：闹钟进程是冷启动的（可能读不到任何内存态），必须能直接反序列化使用；
 * 同时 [com.example.commutetraffic.util.RemindPolicy] 的 JVM 单测也要能在没有
 * Context / Resources 的环境下随手构造它。所以不放任何 Context、Resources 相关字段。
 */
data class HolidayTable(
    /** 本表覆盖到的最后一天（ISO "YYYY-MM-DD"）。今天一旦超出这一天，就视为「过期」。 */
    val coveredThrough: String,
    /** 放假日集合（ISO "YYYY-MM-DD"）。 */
    val offDays: Set<String>,
    /** 补班日集合（ISO "YYYY-MM-DD"）：原本是周末、但国务院安排要上班的日子。 */
    val makeUpWorkdays: Set<String>,
    /**
     * 来源标记："bundled"（打包打底）/ "network"（联网拉到）/ "merged"（多源合并后）。
     * 仅用于排查与埋点，不影响「今天响不响」的判断。
     */
    val source: String,
    /** 构建这张表的时刻（epoch ms）。 */
    val updatedAt: Long
) : Serializable {
    companion object {
        private const val serialVersionUID = 1L
    }
}

/**
 * 提醒日模式：三种互斥单选，同时只生效一个规则，不叠加。
 *
 *  - [EVERY_DAY] 每天提醒；
 *  - [CUSTOM_WEEKDAYS] 只在某些星期提醒（具体哪几天由 [com.example.commutetraffic.util.Prefs]
 *    里的 weekdays_mask 位掩码决定）；
 *  - [STATUTORY_WORKDAY] 法定工作日（放假不提醒、调休补班日提醒）。
 *
 * 用字符串落库（"EVERY_DAY" / "CUSTOM_WEEKDAYS" / "STATUTORY_WORKDAY"），默认 "STATUTORY_WORKDAY"。
 */
enum class RemindMode {
    EVERY_DAY,
    CUSTOM_WEEKDAYS,
    STATUTORY_WORKDAY
}
