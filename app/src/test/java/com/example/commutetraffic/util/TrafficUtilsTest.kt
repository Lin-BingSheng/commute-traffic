package com.example.commutetraffic.util

import com.example.commutetraffic.model.Route
import com.example.commutetraffic.model.RouteTraffic
import com.example.commutetraffic.model.TrafficSegment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * TrafficUtils 纯函数单元测试（JVM，无需真机）。
 * 只测不触达 android 资源的方法（normalizeStatus/emoji/label/pickRecommended/formatMeters/
 * shortName/buildNotificationContent），以及本轮新增的纯函数 sortByDuration / bandCells / bandEmoji。
 * bandColorRes 返回 R.color.*，本机无资源环境，不在单测里断言具体颜色。
 */
class TrafficUtilsTest {

    private fun route(id: String, name: String) =
        Route(id = id, name = name, direction = 0, originText = "家", destText = "公司")

    /**
     * 构造自洽的 RouteTraffic：worstStatus 与 congestedMeters 都由 segments 派生，二者保持一致。
     * congMeters > 0 时用一段「缓行」填满非拥堵部分 + 一段 status（拥堵/严重拥堵）作为拥堵部分。
     */
    private fun rt(id: String, name: String, durSec: Int, status: String, dist: Int, congMeters: Int): RouteTraffic {
        val segs = mutableListOf<TrafficSegment>()
        if (congMeters > 0) {
            segs.add(TrafficSegment("缓行", dist - congMeters))
            segs.add(TrafficSegment(status, congMeters))
        } else {
            segs.add(TrafficSegment(status, dist))
        }
        return RouteTraffic(route = route(id, name), durationSec = durSec, distanceMeters = dist, segments = segs)
    }

    @Test
    fun normalizeStatus_mapsAmapValues() {
        assertEquals("畅通", TrafficUtils.normalizeStatus("畅通"))
        assertEquals("缓行", TrafficUtils.normalizeStatus("缓行"))
        assertEquals("拥堵", TrafficUtils.normalizeStatus("拥堵"))
        assertEquals("严重拥堵", TrafficUtils.normalizeStatus("严重拥堵"))
        assertEquals("未知", TrafficUtils.normalizeStatus(null))
        assertEquals("未知", TrafficUtils.normalizeStatus("其它值"))
    }

    @Test
    fun emoji_and_label_mapping() {
        assertEquals("🟢", TrafficUtils.emoji("畅通"))
        assertEquals("🟡", TrafficUtils.emoji("缓行"))
        assertEquals("🔴", TrafficUtils.emoji("拥堵"))
        assertEquals("🔴", TrafficUtils.emoji("严重拥堵"))
        assertEquals("⚪", TrafficUtils.emoji("未知"))
        assertEquals("顺畅", TrafficUtils.label("畅通"))
        assertEquals("拥堵", TrafficUtils.label("拥堵"))
    }

    @Test
    fun formatMeters_boundaries() {
        // <1000 -> 米；>=1000 -> 公里（整数公里不带小数，非整数保留一位）
        assertEquals("999米", TrafficUtils.formatMeters(999))
        assertEquals("1公里", TrafficUtils.formatMeters(1000))
        assertEquals("3.2公里", TrafficUtils.formatMeters(3200))
        assertEquals("22公里", TrafficUtils.formatMeters(22000))
        assertEquals("800米", TrafficUtils.formatMeters(800))
    }

    @Test
    fun shortName_boundaries() {
        val s11 = "一二三四五六七八九十壹"      // 11 字
        val s12 = "一二三四五六七八九十壹贰"    // 12 字
        val s13 = "一二三四五六七八九十壹贰叁"  // 13 字
        assertEquals("11 字不应截断", s11, TrafficUtils.shortName(s11))
        assertEquals("12 字不应截断", s12, TrafficUtils.shortName(s12))
        assertEquals("13 字应截为前 11 字 + …", s13.take(11) + "…", TrafficUtils.shortName(s13))
    }

    @Test
    fun buildNotificationContent_twoRoutes_fourSlots() {
        val a = rt("a", "上班走环线", 2760, "缓行", 21200, 0)     // 46 分，无拥堵
        val b = rt("b", "上班走四环", 3300, "拥堵", 18000, 8000)   // 55 分，堵 8 公里
        val c = TrafficUtils.buildNotificationContent(0, listOf(a, b), "8:05")
        assertEquals("🟡 46分 · 上班走环线", c.title)
        assertEquals("上班路况 · 8:05", c.subText)
        assertEquals("🟡 46分 · 上班走环线", c.contentText)
        val expectedBigText = """
            👉 建议走【上班走环线】46分 · 缓行
            🟡 上班走环线  46分  🟨🟨🟨🟨🟨🟨
            🔴 上班走四环  55分  🟨🟨🟨🟥🟥🟥  堵8公里
        """.trimIndent()
        assertEquals(expectedBigText, c.bigText)
    }

    @Test
    fun buildNotificationContent_singleRoute_distanceLine() {
        val a = rt("a", "上班走环线", 2760, "缓行", 22000, 0)
        val c = TrafficUtils.buildNotificationContent(0, listOf(a), "8:05")
        assertEquals("🟡 46分 · 上班走环线", c.title)
        assertEquals("🟡 46分 · 上班走环线", c.contentText)
        val expectedBigText = """
            👉 建议走【上班走环线】46分 · 缓行 · 全程22公里
            🟡 上班走环线  46分  🟨🟨🟨🟨🟨🟨
        """.trimIndent()
        assertEquals(expectedBigText, c.bigText)
    }

    @Test
    fun buildNotificationContent_allFailed() {
        val err = RouteTraffic(route = route("e", "走环线"), error = "获取失败")
        val c = TrafficUtils.buildNotificationContent(0, listOf(err), "8:05")
        assertEquals("⚪ 上班路况", c.title)
        assertEquals("8:05", c.subText)
        assertEquals("路况没取到，点开重试", c.contentText)
        assertEquals("⚪ 路况没取到，点开重试", c.bigText)
    }

    @Test
    fun buildNotificationContent_alternateFailed() {
        val ok = rt("a", "上班走环线", 2760, "缓行", 21200, 0)
        val bad = RouteTraffic(route = route("b", "上班走四环"), error = "获取失败")
        val c = TrafficUtils.buildNotificationContent(0, listOf(ok, bad), "8:05")
        assertEquals("🟡 46分 · 上班走环线", c.contentText)
        val expectedBigText = """
            👉 建议走【上班走环线】46分 · 缓行
            🟡 上班走环线  46分  🟨🟨🟨🟨🟨🟨
            ⚪ 【上班走四环】查询失败
        """.trimIndent()
        assertEquals(expectedBigText, c.bigText)
    }

    @Test
    fun buildNotificationContent_sortsByDuration_soFirstLineIsRecommended() {
        // 录入顺序：最慢的排第一；展开态应把推荐放第 1 行、路线行按耗时升序
        val slow = rt("slow", "上班走五环", 3600, "严重拥堵", 20000, 12500)
        val fast = rt("fast", "上班走环线", 2760, "缓行", 21200, 0)
        val c = TrafficUtils.buildNotificationContent(0, listOf(slow, fast), "8:05")
        assertEquals("🟡 46分 · 上班走环线", c.title)
        val lines = c.bigText.split("\n")
        assertEquals(3, lines.size)
        assertTrue(lines[0].startsWith("👉 建议走【上班走环线】"))
        assertTrue(lines[1].startsWith("🟡 上班走环线"))
        assertTrue(lines[2].startsWith("🔴 上班走五环"))
    }

    @Test
    fun buildNotificationContent_truncatesAfterFiveRoutes() {
        val routes = (0 until 7).map {
            rt("r$it", "路线$it", 1800 + it * 60, "畅通", 20000, 0)
        }
        val c = TrafficUtils.buildNotificationContent(0, routes, "8:05")
        val lines = c.bigText.split("\n")
        // 1 行结论 + 5 行路线 + 1 行「另有 N 条更慢」
        assertEquals(7, lines.size)
        assertEquals("另有 2 条更慢", lines[6])
        assertTrue(lines[5].contains("路线4"))
        assertFalse(c.bigText.contains("路线5"))
    }

    @Test
    fun buildNotificationContent_homeDirection_label() {
        val a = rt("a", "下班走环线", 2760, "缓行", 21200, 0)
        val c = TrafficUtils.buildNotificationContent(1, listOf(a), "18:30")
        assertEquals("下班路况 · 18:30", c.subText)
    }

    @Test
    fun buildNotificationContent_doesNotEmbedDegradedHint() {
        // 降级前缀/提示由 NotificationHelper 负责，纯函数内不内嵌（degraded 现在是「未配 Key 或调用失败」两种原因）
        val a = rt("a", "上班走环线", 2760, "缓行", 21200, 0).copy(degraded = true)
        val c = TrafficUtils.buildNotificationContent(0, listOf(a), "8:05")
        assertFalse("纯函数标题不应内嵌降级前缀", c.title.startsWith("⚠️"))
        assertFalse("纯函数正文不应内嵌降级提示", c.contentText.contains("数据可能不准"))
        assertFalse("纯函数正文不应内嵌降级提示", c.bigText.contains("数据可能不准"))
        // degraded_hint 现在的文案是「⚠️ 当前为模拟数据，非真实路况」——纯函数里也不得出现
        assertFalse("纯函数正文不应内嵌模拟数据提示", c.contentText.contains("模拟数据"))
        assertFalse("纯函数正文不应内嵌模拟数据提示", c.bigText.contains("模拟数据"))
    }

    @Test
    fun maskKey_front4_back4_shortKeysFullyMasked() {
        // 空 / 全空白 -> 空串（调用方据此判断"未配置"）
        assertEquals("", TrafficUtils.maskKey(""))
        assertEquals("", TrafficUtils.maskKey("   "))
        // 长度 <= 8：前后 4 位会拼出完整 Key，一律全掩码
        assertEquals("****", TrafficUtils.maskKey("1234"))
        assertEquals("****", TrafficUtils.maskKey("12345678"))
        // 长度 9+：前 4 + 固定 4 个 * + 后 4
        assertEquals("1234****6789", TrafficUtils.maskKey("123456789"))
        assertEquals("abcd****mnop", TrafficUtils.maskKey("abcdefghijklmnop"))
        // 首尾空白先 trim 再掩码（与 Prefs.setAmapKey 的 trim 一致）
        assertEquals("abcd****mnop", TrafficUtils.maskKey("  abcdefghijklmnop  "))
        // 真实长度 32 的高德 Key：只露前 4 后 4，中间不外泄
        val real = "0123456789abcdef0123456789abcdef"
        assertEquals("0123****cdef", TrafficUtils.maskKey(real))
        assertFalse("掩码结果不得包含完整 Key", TrafficUtils.maskKey(real).contains(real))
    }

    @Test
    fun pickRecommended_durationFirst_thenSmoother() {
        fun mk(id: String, dur: Int, status: String) =
            RouteTraffic(route = route(id, "路线$id"), durationSec = dur, segments = listOf(TrafficSegment(status, 1000)))

        val slow = mk("slow", 3000, "畅通")
        val fast = mk("fast", 1800, "拥堵")
        assertEquals("fast", TrafficUtils.pickRecommended(listOf(slow, fast))?.route?.id) // 耗时优先

        val a = mk("a", 1800, "拥堵")
        val b = mk("b", 1800, "畅通")
        assertEquals("b", TrafficUtils.pickRecommended(listOf(a, b))?.route?.id) // 并列取更顺畅
    }

    @Test
    fun pickRecommended_allError_returnsNull() {
        val r = route("r1", "走环线")
        assertNull(TrafficUtils.pickRecommended(listOf(RouteTraffic(route = r, error = "x"))))
    }

    // ------------------------------------------------------------------
    // sortByDuration
    // ------------------------------------------------------------------

    @Test
    fun sortByDuration_ascending_errorLast_tieSmootherFirst() {
        // RouteTraffic.worstStatus 由 segments 派生，这里用 segments 表达状态
        fun mk(id: String, dur: Int, status: String) =
            RouteTraffic(
                route = route(id, "路线$id"),
                durationSec = dur,
                segments = listOf(TrafficSegment(status, 1000))
            )
        val slow = mk("slow", 3000, "畅通")
        val fastJam = mk("fastJam", 1800, "拥堵")
        val fastSmooth = mk("fastSmooth", 1800, "畅通")
        val err = RouteTraffic(route = route("err", "失败线"), error = "获取失败")

        val sorted = TrafficUtils.sortByDuration(listOf(err, slow, fastJam, fastSmooth))
        assertEquals(listOf("fastSmooth", "fastJam", "slow", "err"), sorted.map { it.route.id })
    }

    @Test
    fun sortByDuration_isStableForFullTie() {
        val a = RouteTraffic(route = route("a", "A"), durationSec = 1800, segments = listOf(TrafficSegment("畅通", 1000)))
        val b = RouteTraffic(route = route("b", "B"), durationSec = 1800, segments = listOf(TrafficSegment("畅通", 1000)))
        assertEquals(listOf("a", "b"), TrafficUtils.sortByDuration(listOf(a, b)).map { it.route.id })
        assertEquals(listOf("b", "a"), TrafficUtils.sortByDuration(listOf(b, a)).map { it.route.id })
    }

    // ------------------------------------------------------------------
    // bandCells（通知与 App 共用的核心纯函数）
    // ------------------------------------------------------------------

    private fun segs(vararg pairs: Pair<String, Int>) =
        pairs.map { TrafficSegment(it.first, it.second) }

    @Test
    fun bandCells_singleStatus_allSameCell() {
        assertEquals(
            List(6) { "畅通" },
            TrafficUtils.bandCells(segs("畅通" to 21000), 6)
        )
    }

    @Test
    fun bandCells_halfAndHalf_splitsEvenly() {
        // 前 3 格畅通、后 3 格拥堵
        assertEquals(
            listOf("畅通", "畅通", "畅通", "拥堵", "拥堵", "拥堵"),
            TrafficUtils.bandCells(segs("畅通" to 1000, "拥堵" to 1000), 6)
        )
    }

    @Test
    fun bandCells_tinySegment_doesNotPaintWholeCell() {
        // 1 米的拥堵段混在 2000 米畅通里：任何一格都不该整格变红
        assertEquals(
            List(6) { "畅通" },
            TrafficUtils.bandCells(segs("拥堵" to 1, "畅通" to 2000), 6)
        )
    }

    @Test
    fun bandCells_emptyOrZeroTotal_returnsEmpty() {
        assertTrue(TrafficUtils.bandCells(emptyList(), 6).isEmpty())
        assertTrue(TrafficUtils.bandCells(segs("畅通" to 0), 6).isEmpty())
        assertTrue(TrafficUtils.bandCells(segs("畅通" to 1000), 0).isEmpty())
    }

    @Test
    fun bandCells_moreCellsThanMeters_doesNotCrash() {
        // cells 远大于总米数（每格不足 1 米）：不崩、不越界、格数正确
        val out = TrafficUtils.bandCells(segs("畅通" to 3, "拥堵" to 2), 10)
        assertEquals(10, out.size)
        assertEquals(
            listOf("畅通", "畅通", "畅通", "畅通", "畅通", "畅通",
                "拥堵", "拥堵", "拥堵", "拥堵"),
            out
        )
    }

    @Test
    fun bandCells_tie_picksWorseStatus() {
        // 一格内两种状态距离完全相等 -> 取更堵的（保守）
        assertEquals(listOf("拥堵"), TrafficUtils.bandCells(segs("畅通" to 1000, "拥堵" to 1000), 1))
    }

    @Test
    fun bandCells_unknownSegment_mapsToGrayCell() {
        assertEquals(
            listOf("未知", "畅通"),
            TrafficUtils.bandCells(segs("未知" to 500, "畅通" to 500), 2)
        )
        assertEquals("⬜", TrafficUtils.bandEmoji("未知"))
    }

    @Test
    fun bandEmoji_mapping() {
        assertEquals("🟩", TrafficUtils.bandEmoji("畅通"))
        assertEquals("🟨", TrafficUtils.bandEmoji("缓行"))
        assertEquals("🟥", TrafficUtils.bandEmoji("拥堵"))
        assertEquals("🟥", TrafficUtils.bandEmoji("严重拥堵"))
        assertEquals("⬜", TrafficUtils.bandEmoji("未知"))
        // 单字符（一个码点，不是多格拼接），保证调用方自行 join
        val one = TrafficUtils.bandEmoji("畅通")
        assertEquals(1, one.codePointCount(0, one.length))
    }
}
