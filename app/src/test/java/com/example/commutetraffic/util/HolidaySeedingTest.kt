package com.example.commutetraffic.util

import com.example.commutetraffic.model.HolidayTable
import com.example.commutetraffic.model.RemindMode
import com.example.commutetraffic.net.HolidayClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/**
 * QA 第 2 轮 G / H 修复的 JVM 单测。
 *
 * 为什么这里能测到「月中首装打包表落地」而不依赖模拟器：
 *  - 纯 JVM 没有真实 android Context / Resources（本工程未引 Robolectric，
 *    `unitTests.isReturnDefaultValues = true` 下 filesDir / resources 都是空壳），
 *    所以测不了 `HolidayStore.load(ctx)` 这种真实 IO。
 *  - 但 G 的根因是「读表时没在缓存缺失后自动打底 + 落盘」这个**决策流程**，
 *    已抽成纯函数 [loadWithFallback]：三处 IO 以 lambda 注入，本测试用内存变量模拟
 *    filesDir 缓存，完整覆盖「缓存缺失 → 读打包表 → 写回缓存 → 返回」以及
 *    「缓存命中绝不覆盖好表」「打包坏 JSON 丢弃不写半截表」两条既有约定。
 *  - 「真机上 filesDir 是否真的出现 holiday_table.json、闹钟是否按表跳过节假日」
 *    仍由 QA 第 2 轮在模拟器上实测（pm clear + 拨月中日期 + 仅触发一次闹钟），
 *    本测试负责把纯逻辑那一半钉死，二者合起来覆盖整条链路。
 *
 * H（更新按钮假成功）的判定口径抽成 [HolidayClient.isFreshEnough] 纯函数，
 * 在这里覆盖：表为 null / 仍过期 / 刚好覆盖目标 / 超出目标 / 日期串解析失败。
 */
class HolidaySeedingTest {

    /** 模拟 res/raw/holidays_2027.json 打底出来的表（只列特殊日，普通日用星期兜底）。 */
    private fun bundled2027(): HolidayTable = HolidayTable(
        coveredThrough = "2027-12-31",
        offDays = setOf("2027-01-01", "2027-10-01", "2027-10-02"),
        makeUpWorkdays = setOf("2027-01-31", "2027-10-09"),
        source = "bundled",
        updatedAt = 1700000000000L
    )

    /** 模拟已经联网拉到、覆盖到 2028 年底的好表。 */
    private fun cached2028(): HolidayTable = HolidayTable(
        coveredThrough = "2028-12-31",
        offDays = setOf("2028-01-01"),
        makeUpWorkdays = setOf("2028-02-12"),
        source = "network",
        updatedAt = 1800000000000L
    )

    // ------------------------------------------------------------------
    // G：缓存缺失 → 自动用打包表打底，并立即写回文件缓存
    // ------------------------------------------------------------------

    @Test
    fun cacheMissing_seedsFromBundled_andPersistsIt() {
        var cache: HolidayTable? = null            // 全新安装：filesDir 下没有 holiday_table.json
        var bundledReads = 0
        var writes = 0
        val bundled = bundled2027()

        val result = loadWithFallback(
            fromCache = { cache },
            fromBundled = { bundledReads++; bundled },
            writeCache = { t -> cache = t; writes++ }
        )

        assertSame("应返回打包表", bundled, result)
        assertEquals("打包表必须落盘一次（QA-G 的核心）", 1, writes)
        assertEquals("落盘的就是那张打包表", bundled, cache)
        assertEquals("source 应为 bundled", "bundled", cache!!.source)
        assertTrue("offDays 应含 2027 放假日", "2027-01-01" in cache!!.offDays)
        assertEquals(1, bundledReads)
    }

    @Test
    fun secondLoad_hitsCache_andNeverSeedsOrWritesAgain() {
        var cache: HolidayTable? = null
        var bundledReads = 0
        var writes = 0
        val bundled = bundled2027()

        val first = loadWithFallback(
            fromCache = { cache },
            fromBundled = { bundledReads++; bundled },
            writeCache = { t -> cache = t; writes++ }
        )
        val second = loadWithFallback(
            fromCache = { cache },
            fromBundled = { bundledReads++; bundled2027() },
            writeCache = { writes++ }
        )

        assertEquals("第一次落盘后，第二次应命中缓存", first, second)
        assertEquals("总共只该写一次盘", 1, writes)
        assertEquals("缓存命中后不再读打包资源", 1, bundledReads)
    }

    @Test
    fun cacheHit_neverOverwritesGoodTable() {
        val good = cached2028()
        var bundledReads = 0
        var writes = 0

        val result = loadWithFallback(
            fromCache = { good },
            fromBundled = { bundledReads++; bundled2027() },
            writeCache = { writes++ }
        )

        assertSame("缓存是好表时必须原样返回，绝不覆盖", good, result)
        assertEquals("好表命中时不应去读打包表", 0, bundledReads)
        assertEquals("好表命中时不应写盘", 0, writes)
    }

    @Test
    fun corruptCache_isTreatedAsMissing_andSeedsFromBundled() {
        // 文件存在但 JSON 损坏：HolidayStore.readCache 会归一成 null，等价于「缓存缺失」。
        var cache: HolidayTable? = null
        var writes = 0
        val bundled = bundled2027()

        val result = loadWithFallback(
            fromCache = { cache },
            fromBundled = { bundled },
            writeCache = { t -> cache = t; writes++ }
        )

        assertSame(bundled, result)
        assertEquals(1, writes)
    }

    @Test
    fun cacheMissingAndBundledUnavailable_returnsNull_withoutWritingHalfTable() {
        var writes = 0
        val result = loadWithFallback(
            fromCache = { null },
            fromBundled = { null },           // 打包 raw 缺失 / 坏 JSON 全被丢弃
            writeCache = { writes++ }
        )

        assertNull("拿不到任何表时应返回 null，交给上层按每天兜底", result)
        assertEquals("绝不留一张半截的表", 0, writes)
    }

    /**
     * 把 G 修复串到 QA 实测现象上：2027-06-19（周六，非补班日）月中首装，
     * 有了打底表后法定工作日模式应「不提醒」，且不是「表过期按每天兜底」；
     * 而没有表（修复前）会错误地按每天提醒 —— 正是 QA 看到的 id=2000 通知。
     */
    @Test
    fun midMonthFirstInstall_seededTable_skipsSaturdayInsteadOfDailyFallback() {
        var cache: HolidayTable? = null
        val bundled = bundled2027()
        val table = loadWithFallback(
            fromCache = { cache },
            fromBundled = { bundled },
            writeCache = { t -> cache = t }
        )

        val day = LocalDate.of(2027, 6, 19) // 周六

        val after = RemindPolicy.shouldRemind(day, RemindMode.STATUTORY_WORKDAY, 31, table)
        assertFalse("普通周六不应提醒", after.first)
        assertFalse("有打底表就不该走「表过期 → 每天兜底」", after.second)

        val before = RemindPolicy.shouldRemind(day, RemindMode.STATUTORY_WORKDAY, 31, null)
        assertTrue("修复前表为 null 会退化为每天提醒（QA 复现的假通知）", before.first)
        assertTrue(before.second)
    }

    // ------------------------------------------------------------------
    // H：更新成功口径 —— 本地表存在且覆盖到「明年年底」
    // ------------------------------------------------------------------

    @Test
    fun freshEnough_nullTable_isFailure() {
        assertFalse(HolidayClient.isFreshEnough(null, LocalDate.of(2028, 12, 31)))
    }

    @Test
    fun freshEnough_stillExpired_isFailure() {
        // 断网四个源全失败：表仍只覆盖到 2027 年底，目标却是 2028 年底 → 失败，不弹「已更新」。
        assertFalse(HolidayClient.isFreshEnough(bundled2027(), LocalDate.of(2028, 12, 31)))
    }

    @Test
    fun freshEnough_exactlyTargetEnd_isSuccess() {
        // 边界：coveredThrough == targetEnd（>=）视为成功。
        assertTrue(HolidayClient.isFreshEnough(cached2028(), LocalDate.of(2028, 12, 31)))
    }

    @Test
    fun freshEnough_beyondTargetEnd_isSuccess() {
        assertTrue(HolidayClient.isFreshEnough(cached2028(), LocalDate.of(2027, 12, 31)))
    }

    @Test
    fun freshEnough_unparsableCoveredThrough_isFailure() {
        val broken = bundled2027().copy(coveredThrough = "not-a-date")
        assertFalse(HolidayClient.isFreshEnough(broken, LocalDate.of(2028, 12, 31)))
    }
}
