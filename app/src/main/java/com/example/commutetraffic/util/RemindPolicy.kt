package com.example.commutetraffic.util

import com.example.commutetraffic.model.HolidayTable
import com.example.commutetraffic.model.RemindMode
import java.time.LocalDate

/**
 * 提醒日闸门：给定「今天」和当前模式，决定今天要不要响。
 *
 * 返回 `Pair<是否提醒, 是否因表过期走了每天兜底>`：第二个分量只用于统计 / 埋点，
 * 不影响「今天响不响」这个结论（兜底时结论就是「响」，和 [RemindMode.EVERY_DAY] 完全一致）。
 *
 * 全部纯函数、不碰 Context、不联网：闹钟进程冷启动也能直接算；
 * [com.example.commutetraffic.RemindPolicyTest] 在 JVM 上无资源环境跑全套用例。
 *
 * @param date 按系统钟点取来的「今天」（调用方用 `java.time.LocalDate.now()`）。
 *   用标准库的 LocalDate，因为 minSdk=26 已经覆盖；星期用 `dayOfWeek.value`（周一=1…周日=7）。
 * @param mode 当前提醒模式（来自 [Prefs.getRemindMode] 解析出的枚举）。
 * @param weekdaysMask 自选星期模式的位掩码：第 (dayOfWeek.value - 1) 位 = 1 表示那天响。
 *   例：周一到周五 = `0b011111 = 31`。
 * @param table 法定工作日模式下的放假表；其它模式不依赖它（传 null 即可）。
 */
object RemindPolicy {

    /**
     * 判断今天是否提醒。
     *
     * 三种模式分支：
     *  - [RemindMode.EVERY_DAY] 永远响；
     *  - [RemindMode.CUSTOM_WEEKDAYS] 纯本地、不联网：按位掩码判断今天星期是否勾选；
     *  - [RemindMode.STATUTORY_WORKDAY] 法定工作日：表在覆盖内时按「补班日 ∪（工作日且非放假）」，
     *    表为 null 或今天已超出表覆盖范围（过期）时，兜底按「每天提醒」并标记过期。
     */
    fun shouldRemind(
        date: LocalDate,
        mode: RemindMode,
        weekdaysMask: Int,
        table: HolidayTable?
    ): Pair<Boolean, Boolean> {
        return when (mode) {
            RemindMode.EVERY_DAY -> true to false

            RemindMode.CUSTOM_WEEKDAYS -> {
                // 纯本地、不联网：今天星期对应的那一位是否为 1。
                // 括号必须显式包住 `(bit and weekdaysMask)`，因为 Kotlin 里 `!=` 的优先级高于 `and`，
                // 写成 `bit and weekdaysMask != 0` 会被解析成 `bit and (weekdaysMask != 0)`，结果永远错。
                val bit = 1 shl (date.dayOfWeek.value - 1)
                val hit = (bit and weekdaysMask) != 0
                hit to false
            }

            RemindMode.STATUTORY_WORKDAY -> {
                // LocalDate.toString() 就是 ISO "YYYY-MM-DD"，正好和表里存的 key 同格式，直接比。
                val key = date.toString()
                val covered = table != null && !date.isAfter(LocalDate.parse(table.coveredThrough))
                if (covered) {
                    // 表还在覆盖范围内：补班日一定响；否则「周一~周五 且不在放假日」才响。
                    // 标准库没有 isWeekday()，用 `dayOfWeek.value in 1..5` 表达工作日。
                    val workday = key in table!!.makeUpWorkdays ||
                        (date.dayOfWeek.value in 1..5 && key !in table.offDays)
                    workday to false
                } else {
                    // 表为 null，或今天已经超出表的覆盖范围（过期）→ 兜底按「每天提醒」，
                    // 并打上过期标志（主页据此显示黄字提示 + 更新按钮）。
                    // 绝不做「退化成周一到周五」这种静默降级：那样放假当天反而会响，比不响更糟，
                    // 而且用户完全无感知（没有任何报错或提示）。
                    true to true
                }
            }
        }
    }
}
