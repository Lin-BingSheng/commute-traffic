package com.example.commutetraffic.util

import com.example.commutetraffic.model.HolidayTable
import com.example.commutetraffic.model.RemindMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/**
 * RemindPolicy 纯函数单测（JVM，无需真机 / 模拟器）。
 * 覆盖：每天 / 自选星期 / 法定工作日 三种模式，以及表为空、表过期、跨年边界。
 *
 * 关键语义（与 AlarmReceiver 的早退路径对齐）：
 *  - 返回 Pair<是否提醒, 是否因表过期走了每天兜底>；
 *  - 法定工作日模式依赖放假表；表为 null 或今天超出 coveredThrough → 按「每天」兜底并标记过期。
 */
class RemindPolicyTest {

    /**
     * 一张 2027 年的表：coveredThrough=2027-12-31。
     * 放假日：元旦(01-01)、国庆(10-01~10-07)；补班日：01-31/02-14/05-08/09-26/10-09。
     * （普通工作日 / 普通周末不进表——real holiday-cn 只列特殊日，普通日用「星期+是否放假」兜底判断。）
     */
    private fun table2027(): HolidayTable = HolidayTable(
        coveredThrough = "2027-12-31",
        offDays = setOf(
            "2027-01-01",
            "2027-10-01", "2027-10-02", "2027-10-03", "2027-10-04",
            "2027-10-05", "2027-10-06", "2027-10-07"
        ),
        makeUpWorkdays = setOf(
            "2027-01-31", "2027-02-14", "2027-05-08", "2027-09-26", "2027-10-09"
        ),
        source = "test",
        updatedAt = 0L
    )

    // ① 每天：任何一天都提醒，且不是兜底（第二个分量 false）
    @Test
    fun everyDay_alwaysReminds() {
        val weekday = LocalDate.of(2027, 1, 4)   // 周一
        val saturday = LocalDate.of(2027, 1, 2)  // 周六
        assertTrue(RemindPolicy.shouldRemind(weekday, RemindMode.EVERY_DAY, 31, table2027()).first)
        assertTrue(RemindPolicy.shouldRemind(saturday, RemindMode.EVERY_DAY, 31, table2027()).first)
        assertFalse(RemindPolicy.shouldRemind(weekday, RemindMode.EVERY_DAY, 31, null).second)
    }

    // ② 自选星期：mask=31（周一~周五）时，周一~周五提醒、周末不提醒
    @Test
    fun customWeekdays_monToFriOnly() {
        val mon = LocalDate.of(2027, 1, 4)   // 周一
        val fri = LocalDate.of(2027, 1, 7)   // 周五
        val sat = LocalDate.of(2027, 1, 2)   // 周六
        val sun = LocalDate.of(2027, 1, 3)   // 周日
        val mask = 31 // 0b011111
        assertTrue(RemindPolicy.shouldRemind(mon, RemindMode.CUSTOM_WEEKDAYS, mask, table2027()).first)
        assertTrue(RemindPolicy.shouldRemind(fri, RemindMode.CUSTOM_WEEKDAYS, mask, table2027()).first)
        assertFalse(RemindPolicy.shouldRemind(sat, RemindMode.CUSTOM_WEEKDAYS, mask, table2027()).first)
        assertFalse(RemindPolicy.shouldRemind(sun, RemindMode.CUSTOM_WEEKDAYS, mask, table2027()).first)
        // 自选星期不依赖表，第二个分量恒 false
        assertFalse(RemindPolicy.shouldRemind(mon, RemindMode.CUSTOM_WEEKDAYS, mask, null).second)
    }

    // ② 补充：自选星期只勾周末（mask=96 = 0b1100000，周六+周日）→ 周末提醒、周一不提醒
    @Test
    fun customWeekdays_weekendOnly() {
        val mon = LocalDate.of(2027, 1, 4)
        val sat = LocalDate.of(2027, 1, 2)
        val sun = LocalDate.of(2027, 1, 3)
        val weekendMask = 96 // (1 shl 5) or (1 shl 6)
        assertFalse(RemindPolicy.shouldRemind(mon, RemindMode.CUSTOM_WEEKDAYS, weekendMask, table2027()).first)
        assertTrue(RemindPolicy.shouldRemind(sat, RemindMode.CUSTOM_WEEKDAYS, weekendMask, table2027()).first)
        assertTrue(RemindPolicy.shouldRemind(sun, RemindMode.CUSTOM_WEEKDAYS, weekendMask, table2027()).first)
    }

    // ③ 法定工作日：普通周一提醒、国庆当天不提醒、补班日（即便在周末）提醒、普通周六不提醒
    @Test
    fun statutory_normalOffMakeup() {
        val normalMon = LocalDate.of(2027, 1, 4)      // 普通周一
        val nationalDay = LocalDate.of(2027, 10, 1)   // 国庆（放假日）
        val makeupSat = LocalDate.of(2027, 1, 31)     // 补班日（即便原本是周末也提醒）
        val normalSat = LocalDate.of(2027, 1, 2)      // 普通周六
        val t = table2027()

        val r1 = RemindPolicy.shouldRemind(normalMon, RemindMode.STATUTORY_WORKDAY, 31, t)
        assertTrue(r1.first); assertFalse(r1.second)

        val r2 = RemindPolicy.shouldRemind(nationalDay, RemindMode.STATUTORY_WORKDAY, 31, t)
        assertFalse(r2.first); assertFalse(r2.second)

        val r3 = RemindPolicy.shouldRemind(makeupSat, RemindMode.STATUTORY_WORKDAY, 31, t)
        assertTrue(r3.first); assertFalse(r3.second)

        val r4 = RemindPolicy.shouldRemind(normalSat, RemindMode.STATUTORY_WORKDAY, 31, t)
        assertFalse(r4.first); assertFalse(r4.second)
    }

    // ④ 表为 null / 今天超出 coveredThrough → 兜底按每天提醒，且标记过期（第二个分量 true）
    @Test
    fun statutory_nullOrExpired_fallbackDaily() {
        val mon = LocalDate.of(2027, 1, 4)
        // 表为 null：直接兜底
        val r1 = RemindPolicy.shouldRemind(mon, RemindMode.STATUTORY_WORKDAY, 31, null)
        assertTrue(r1.first); assertTrue(r1.second)

        val t = table2027()
        // 今天超出 coveredThrough（2028-01-01 > 2027-12-31）：兜底
        val nextYear = LocalDate.of(2028, 1, 1)
        val r2 = RemindPolicy.shouldRemind(nextYear, RemindMode.STATUTORY_WORKDAY, 31, t)
        assertTrue(r2.first); assertTrue(r2.second)

        // 边界上：coveredThrough 当天（2027-12-31）仍在覆盖内，不兜底
        val lastCovered = LocalDate.of(2027, 12, 31)
        val r3 = RemindPolicy.shouldRemind(lastCovered, RemindMode.STATUTORY_WORKDAY, 31, t)
        assertTrue(r3.first); assertFalse(r3.second)
    }

    // ⑤ 跨年边界：年底最后一天（在覆盖内）提醒；次年第一天（超出覆盖）兜底
    @Test
    fun statutory_yearBoundary() {
        val t = table2027()
        val dec31 = LocalDate.of(2027, 12, 31) // 周五，覆盖内，普通工作日 → 提醒
        val jan01next = LocalDate.of(2028, 1, 1) // 超出覆盖 → 兜底

        val r1 = RemindPolicy.shouldRemind(dec31, RemindMode.STATUTORY_WORKDAY, 31, t)
        assertTrue(r1.first)
        assertFalse(r1.second)

        val r2 = RemindPolicy.shouldRemind(jan01next, RemindMode.STATUTORY_WORKDAY, 31, t)
        assertTrue(r2.first)
        assertTrue(r2.second)
    }

    // ⑤ 补充：跨年边界在「每天」与「自选星期」模式不受表影响
    @Test
    fun nonStatutory_ignoreTableOnBoundary() {
        val t = table2027()
        val jan01next = LocalDate.of(2028, 1, 1)
        assertTrue(RemindPolicy.shouldRemind(jan01next, RemindMode.EVERY_DAY, 31, t).first)
        assertFalse(RemindPolicy.shouldRemind(jan01next, RemindMode.EVERY_DAY, 31, t).second)
        // 周六在 mask=31 下仍不提醒
        assertFalse(RemindPolicy.shouldRemind(jan01next, RemindMode.CUSTOM_WEEKDAYS, 31, t).first)
    }
}
