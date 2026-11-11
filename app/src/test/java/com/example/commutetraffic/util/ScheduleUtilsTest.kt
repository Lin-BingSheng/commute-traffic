package com.example.commutetraffic.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

/**
 * ScheduleUtils.nextAfterFire 的纯函数单元测试（JVM，不触达 Android / 资源）。
 *
 * 被测语义：**从「这次本该响的时刻」往后推**，而不是从"现在"往后推。
 * 这条修复针对的是真机实测出来的问题：某厂商 ROM 会提前触发闹钟
 * （23:25 的闹钟 23:24:39.5 就响了）。若响完之后按"现在"算「今天 23:25」，
 * 那个时刻还在未来 → 不加一天 → 主槽位被排成 20 秒后再响一次 → 同一天响两次；
 * 每次都提前触发的话会反复重触发，真正的下一次永远排不出去。
 *
 * **时间一律用 Calendar 构造、用 Calendar 断言，不写死任何 epoch 数字**：
 * CI 跑在 UTC、开发机在 UTC+8，写死毫秒数在不同时区会挂。
 */
class ScheduleUtilsTest {

    // ------------------------------------------------------------------
    // 小工具：只用 Calendar 造时刻、读时刻
    // ------------------------------------------------------------------

    /** 造一个本地时区的时刻。month 用 Calendar 的常量（Calendar.JANUARY 等，从 0 起）。 */
    private fun at(
        year: Int,
        month: Int,
        day: Int,
        hour: Int,
        minute: Int,
        second: Int = 0,
        millis: Int = 0
    ): Long = Calendar.getInstance().apply {
        set(year, month, day, hour, minute, second)
        set(Calendar.MILLISECOND, millis)
    }.timeInMillis

    private fun calOf(ms: Long): Calendar = Calendar.getInstance().apply { timeInMillis = ms }

    private fun hourOf(ms: Long): Int = calOf(ms).get(Calendar.HOUR_OF_DAY)

    private fun minuteOf(ms: Long): Int = calOf(ms).get(Calendar.MINUTE)

    private fun dayOf(ms: Long): Int = calOf(ms).get(Calendar.DAY_OF_MONTH)

    private fun monthOf(ms: Long): Int = calOf(ms).get(Calendar.MONTH)

    private fun yearOf(ms: Long): Int = calOf(ms).get(Calendar.YEAR)

    /** 断言「这个时刻就是某天 23:25」——钟点必须原样保持，天必须是期望那天。 */
    private fun assertIsAt(ms: Long, year: Int, month: Int, day: Int, hour: Int, minute: Int) {
        assertEquals("年", year, yearOf(ms))
        assertEquals("月", month, monthOf(ms))
        assertEquals("日", day, dayOf(ms))
        assertEquals("时", hour, hourOf(ms))
        assertEquals("分", minute, minuteOf(ms))
        assertEquals("秒", 0, calOf(ms).get(Calendar.SECOND))
    }

    // ------------------------------------------------------------------
    // 1. 准点
    // ------------------------------------------------------------------

    /**
     * 准点响（被叫醒的时刻比应响时刻晚 50 毫秒）：下一次必须是**明天**同一钟点。
     */
    @Test
    fun nextAfterFire_onTime_goesToTomorrowSameClock() {
        val firedAt = at(2025, Calendar.MAY, 12, 23, 25)
        val now = firedAt + 50L

        val next = ScheduleUtils.nextAfterFire(firedAt, 1, now)

        assertIsAt(next, 2025, Calendar.MAY, 13, 23, 25)
        assertTrue("下一次必须严格晚于现在", next > now)
    }

    // ------------------------------------------------------------------
    // 2. 早触发（本次修复的核心）
    // ------------------------------------------------------------------

    /**
     * **早触发**：23:25 的闹钟在 23:24:39.500 就响了（比应响时刻早 20.5 秒，真机实测值）。
     *
     * 下一次必须还是**明天** 23:25，**绝不能是今天 23:25** —— 后者意味着 20 秒后
     * 还会再响一次，同一天触发两次；每次都提前触发就会反复重触发。
     *
     * 这个用例正是老实现（从"现在"算）会挂的地方：那时「今天 23:25」还在未来，
     * 不加一天，结果就是今天。
     */
    @Test
    fun nextAfterFire_earlyFire_stillGoesToTomorrow_notToday() {
        val firedAt = at(2025, Calendar.MAY, 12, 23, 25)
        val now = firedAt - 20_500L // 23:24:39.500

        val next = ScheduleUtils.nextAfterFire(firedAt, 1, now)

        assertIsAt(next, 2025, Calendar.MAY, 13, 23, 25)
        assertNotEquals(
            "早触发时不许把下一次排成今天（那就是 20 秒后再响一次）",
            firedAt,
            next
        )
        assertTrue("下一次必须晚于应响时刻一天", next > firedAt)
    }

    // ------------------------------------------------------------------
    // 3. 晚触发好几天（关机 / 深度休眠后才响）
    // ------------------------------------------------------------------

    /**
     * 晚了 3 天才响：只加一天会落在一个过去的时刻，AlarmManager 会立刻再触发 → 连发。
     * 所以结果必须**严格大于 now**，且钟点原样保持 23:25。
     */
    @Test
    fun nextAfterFire_firedThreeDaysLate_skipsPastNow() {
        val firedAt = at(2025, Calendar.MAY, 12, 23, 25)
        val now = at(2025, Calendar.MAY, 15, 23, 25) // firedAt + 3 天

        val next = ScheduleUtils.nextAfterFire(firedAt, 1, now)

        assertTrue("必须严格晚于现在，否则系统会立刻再触发一次", next > now)
        assertEquals("钟点必须保持不变", 23, hourOf(next))
        assertEquals("分钟必须保持不变", 25, minuteOf(next))
        assertIsAt(next, 2025, Calendar.MAY, 16, 23, 25)
    }

    // ------------------------------------------------------------------
    // 4. 跨月（日历加法，不是硬加毫秒）
    // ------------------------------------------------------------------

    /**
     * 1 月 31 日推一天必须是 2 月 1 日，不是"1 月 32 日"。
     * 用 `add(Calendar.DAY_OF_MONTH, n)` 天然成立；写成 `+ 86400000L` 也凑巧对，
     * 但夏令时切换日会偏一小时，所以实现里走的是日历加法。
     */
    @Test
    fun nextAfterFire_monthEnd_rollsIntoNextMonth() {
        val firedAt = at(2025, Calendar.JANUARY, 31, 7, 30)
        val now = firedAt // 准点响

        val next = ScheduleUtils.nextAfterFire(firedAt, 1, now)

        assertIsAt(next, 2025, Calendar.FEBRUARY, 1, 7, 30)
    }

    // ------------------------------------------------------------------
    // 5. 备用槽位 = 主槽位 + 1 天，同一钟点
    // ------------------------------------------------------------------

    /**
     * 备用槽位从主槽位推一天（rescheduleAfterFire 里就是这么算的）：
     * 两者相差一天、钟点相同。备用槽位常态下不该和主槽位同日，否则每天响两条。
     */
    @Test
    fun nextAfterFire_spareSlotIsMainPlusOneDay() {
        val firedAt = at(2025, Calendar.MAY, 12, 23, 25)
        val now = firedAt - 20_500L

        val mainTrigger = ScheduleUtils.nextAfterFire(firedAt, 1, now)
        val spareTrigger = ScheduleUtils.nextAfterFire(mainTrigger, 1, now)

        assertIsAt(mainTrigger, 2025, Calendar.MAY, 13, 23, 25)
        assertIsAt(spareTrigger, 2025, Calendar.MAY, 14, 23, 25)
        assertEquals("备用槽位与主槽位必须同一钟点", hourOf(mainTrigger), hourOf(spareTrigger))
        assertEquals("备用槽位与主槽位必须同一分钟", minuteOf(mainTrigger), minuteOf(spareTrigger))
        assertTrue("备用槽位必须晚于主槽位", spareTrigger > mainTrigger)
    }

    // ------------------------------------------------------------------
    // 6. plusDays <= 0 按 1 处理
    // ------------------------------------------------------------------

    /**
     * `plusDays <= 0` 一律按 1 天处理：绝不允许推出"还是今天"。
     * 真出现 0 的话（调用方算错）也要退化成"明天"，而不是原地踏步导致立刻再响。
     */
    @Test
    fun nextAfterFire_zeroOrNegativePlusDays_treatedAsOneDay() {
        val firedAt = at(2025, Calendar.MAY, 12, 23, 25)
        val now = firedAt - 20_500L

        val fromZero = ScheduleUtils.nextAfterFire(firedAt, 0, now)
        val fromNegative = ScheduleUtils.nextAfterFire(firedAt, -3, now)

        assertIsAt(fromZero, 2025, Calendar.MAY, 13, 23, 25)
        assertIsAt(fromNegative, 2025, Calendar.MAY, 13, 23, 25)
    }

    // ------------------------------------------------------------------
    // 7. 不变量：无论什么时候被叫醒，结果永远晚于 now、钟点不变
    // ------------------------------------------------------------------

    /**
     * 把「准点 / 早 20.5 秒 / 晚 50 毫秒 / 晚 3 天 / 晚 40 天」五种叫醒时刻放在一起，
     * 断言同一个不变量：结果严格大于 now，且钟点原样是 23:25、日号至少是应响日的次日。
     *
     * 这条是所有用例的公共底座 —— 只要漏了"晚触发要补推"或"早触发要多加一天"，
     * 总会有一个叫醒时刻把它暴露出来。
     */
    @Test
    fun nextAfterFire_alwaysStrictlyAfterNowKeepingClock() {
        val firedAt = at(2025, Calendar.MAY, 12, 23, 25)
        val firedDay = dayOf(firedAt)
        val nows = listOf(
            firedAt - 20_500L,          // 早触发 20.5 秒
            firedAt,                    // 准点
            firedAt + 50L,              // 晚 50 毫秒
            firedAt + 3L * 86_400_000L, // 晚 3 天
            firedAt + 40L * 86_400_000L // 晚 40 天
        )

        for (now in nows) {
            val next = ScheduleUtils.nextAfterFire(firedAt, 1, now)
            // 模板一律写 ${now}：$now 后面紧跟全角字符会被 Kotlin 当成一个整体标识符
            assertTrue("下一次必须严格晚于 now=${now}", next > now)
            assertEquals("钟点必须保持不变（now=${now}）", 23, hourOf(next))
            assertEquals("分钟必须保持不变（now=${now}）", 25, minuteOf(next))
            assertTrue(
                "日号必须至少是应响日的次日（now=${now}）",
                dayOf(next) != firedDay || monthOf(next) != monthOf(firedAt)
            )
        }
    }
}
