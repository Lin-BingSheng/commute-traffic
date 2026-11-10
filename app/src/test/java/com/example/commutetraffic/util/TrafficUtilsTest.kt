package com.example.commutetraffic.util

import com.example.commutetraffic.model.CongestedRoad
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
 * shortName/worstCongestedRoad/statusLine/buildNotificationContent），以及纯函数 sortByDuration / bandCells / bandEmoji。
 * bandColorRes 返回 R.color.*，本机无资源环境，不在单测里断言具体颜色。
 * `widget/BandView` 的 onDraw 是纯 UI 绘制，需要 Robolectric/真机才能验证，不在 JVM 单测范围内。
 */
class TrafficUtilsTest {

    private fun route(id: String, name: String) =
        Route(id = id, name = name, direction = 0, originText = "家", destText = "公司")

    /**
     * 构造自洽的 RouteTraffic：worstStatus 与 congestedMeters 都由 segments 派生，二者保持一致。
     * congMeters > 0 时用一段「缓行」填满非拥堵部分 + 一段 status（拥堵/严重拥堵）作为拥堵部分。
     * [roads] 是这条路线的拥堵路段清单（用于「最堵{路名}」）。
     */
    private fun rt(
        id: String,
        name: String,
        durSec: Int,
        status: String,
        dist: Int,
        congMeters: Int,
        roads: List<CongestedRoad> = emptyList()
    ): RouteTraffic {
        val segs = mutableListOf<TrafficSegment>()
        if (congMeters > 0) {
            segs.add(TrafficSegment("缓行", dist - congMeters))
            segs.add(TrafficSegment(status, congMeters))
        } else {
            segs.add(TrafficSegment(status, dist))
        }
        return RouteTraffic(
            route = route(id, name),
            durationSec = durSec,
            distanceMeters = dist,
            segments = segs,
            congestedRoads = roads
        )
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

    // ------------------------------------------------------------------
    // worstCongestedRoad（纯函数，按 meters 取最大）
    // ------------------------------------------------------------------

    @Test
    fun worstCongestedRoad_picksLargest_elseNull() {
        val dong = CongestedRoad("东三环", 3000)
        val xi = CongestedRoad("西大望路", 6000)
        assertEquals("应取米数最大的那条", xi, TrafficUtils.worstCongestedRoad(listOf(dong, xi)))
        assertNull("空列表（无拥堵）应返回 null", TrafficUtils.worstCongestedRoad(emptyList()))
        assertEquals("单条应返回它自己", dong, TrafficUtils.worstCongestedRoad(listOf(dong)))
        // 并列取首次出现（Kotlin maxByOrNull 只在严格更大时替换）
        val t1 = CongestedRoad("A", 5000)
        val t2 = CongestedRoad("B", 5000)
        assertEquals("并列应保留首次出现的那条", t1, TrafficUtils.worstCongestedRoad(listOf(t1, t2)))
    }

    // ------------------------------------------------------------------
    // statusLine（详情页折叠态 + 通知折叠态正文共用同一套拼装）
    // ------------------------------------------------------------------

    @Test
    fun statusLine_jam_reportsWorstRoad() {
        val a = rt(
            "a", "上班走环线", 2760, "拥堵", 21200, 3200,
            listOf(CongestedRoad("阜成路", 800), CongestedRoad("西直门北大街", 3000))
        )
        assertEquals("拥堵 · 堵3.2公里 · 最堵西直门北大街", TrafficUtils.statusLine(a))
    }

    @Test
    fun statusLine_noJam_isStatusOnly() {
        // 详情页折叠态无拥堵时只有状态词（「全程」留给展开明细的摘要行）
        val a = rt("a", "上班走环线", 2760, "畅通", 22000, 0)
        assertEquals("顺畅", TrafficUtils.statusLine(a))
    }

    @Test
    fun statusLine_jamWithoutRoadName_omitsWorst() {
        // 有拥堵但路名缺失：只到「堵X」为止，不输出半截的「最堵」
        val a = rt("a", "上班走环线", 2760, "拥堵", 21200, 3200)
        assertEquals("拥堵 · 堵3.2公里", TrafficUtils.statusLine(a))
    }

    @Test
    fun statusLine_isNotificationContentTextBody() {
        // 通知折叠态 = statusLine（全程不堵时再补「全程」）；详情页直接用 statusLine —— 两边不会说不同的话
        val jam = rt(
            "a", "走环线", 2760, "拥堵", 21200, 3200,
            listOf(CongestedRoad("西直门北大街", 3000))
        )
        assertEquals(
            TrafficUtils.statusLine(jam),
            TrafficUtils.buildNotificationContent(0, listOf(jam), "8:05").contentText
        )
        val smooth = rt("b", "走环线", 2760, "畅通", 22000, 0)
        assertEquals(
            TrafficUtils.statusLine(smooth) + " · 全程22公里",
            TrafficUtils.buildNotificationContent(0, listOf(smooth), "8:05").contentText
        )
    }

    // ------------------------------------------------------------------
    // 通知四槽位（2026-10 三行改版：title 路线名优先 / subText 停用 / 每条路线 3 行）
    // ------------------------------------------------------------------

    @Test
    fun buildNotificationContent_twoRoutes_fourSlots() {
        val a = rt("a", "上班走环线", 2760, "缓行", 21200, 0)     // 46 分，无拥堵
        val b = rt(
            "b", "上班走四环", 3300, "拥堵", 18000, 8000,
            listOf(CongestedRoad("东四环", 8000))
        )                                                          // 55 分，堵 8 公里
        val c = TrafficUtils.buildNotificationContent(0, listOf(a, b), "8:05")
        // title 路线名优先：被系统截断时先丢末尾「N分」，路线名留在最前
        assertEquals("🟡 上班走环线 46分", c.title)
        // subText 槽位停用（NotificationHelper 不再调 setSubText），恒空串
        assertEquals("", c.subText)
        // 折叠态只讲「多难受、堵在哪」，不重复 title 的耗时/路线名
        assertEquals("缓行 · 全程21.2公里", c.contentText)
        val expectedBigText = """
            上班走环线
            46分 · 缓行
            🟨🟨🟨🟨🟨🟨🟨🟨🟨🟨🟨🟨🟨🟨
            上班走四环  最堵东四环
            55分 · 拥堵 · 堵8公里
            🟨🟨🟨🟨🟨🟨🟨🟨🟥🟥🟥🟥🟥🟥
        """.trimIndent()
        assertEquals(expectedBigText, c.bigText)
        assertEquals("2 条 × 3 行 = 6", 6, c.bigText.split("\n").size)
    }

    @Test
    fun buildNotificationContent_contentText_threeStates() {
        // ① 有拥堵 + 有路名 -> 状态词 · 堵X · 最堵Y（取米数最大的那条）
        val withRoad = rt(
            "a", "走环线", 2760, "拥堵", 21200, 3200,
            listOf(CongestedRoad("阜成路", 800), CongestedRoad("西直门北大街", 3000))
        )
        assertEquals(
            "拥堵 · 堵3.2公里 · 最堵西直门北大街",
            TrafficUtils.buildNotificationContent(0, listOf(withRoad), "8:05").contentText
        )
        // ② 无拥堵 -> 只有状态词，不出现「堵」
        val noJam = rt("b", "走环线", 2760, "畅通", 22000, 0)
        val c2 = TrafficUtils.buildNotificationContent(0, listOf(noJam), "8:05")
        assertEquals("顺畅 · 全程22公里", c2.contentText)
        assertFalse("无拥堵不应出现「堵」", c2.contentText.contains("堵"))
        // ③ 有拥堵但路名缺失 -> 只有「堵X」
        val noRoadName = rt("c", "走环线", 2760, "拥堵", 21200, 3200)
        assertEquals(
            "拥堵 · 堵3.2公里",
            TrafficUtils.buildNotificationContent(0, listOf(noRoadName), "8:05").contentText
        )
    }

    @Test
    fun buildNotificationContent_threeRoutes_threeLinesEach() {
        // 每条 3 行：路线名 + 最堵路名 / 耗时 + 状态 + 拥堵 / 14 格色带
        val a = rt(
            "a", "银河SOHO线", 1320, "拥堵", 22000, 3200,
            listOf(CongestedRoad("阜成路", 800), CongestedRoad("西直门北大街", 3000))
        )
        val b = rt("b", "中关村线", 2940, "拥堵", 18000, 8500, listOf(CongestedRoad("中关村大街", 8500)))
        val c = rt("c", "望京线", 3240, "拥堵", 20000, 4500, listOf(CongestedRoad("京密路", 4500)))
        val n = TrafficUtils.buildNotificationContent(0, listOf(a, b, c), "08:05")

        assertEquals("🔴 银河SOHO线 22分", n.title)
        assertEquals("", n.subText)
        assertEquals("拥堵 · 堵3.2公里 · 最堵西直门北大街", n.contentText)
        val expected = """
            银河SOHO线  最堵西直门北大街
            22分 · 拥堵 · 堵3.2公里
            🟨🟨🟨🟨🟨🟨🟨🟨🟨🟨🟨🟨🟥🟥
            中关村线  最堵中关村大街
            49分 · 拥堵 · 堵8.5公里
            🟨🟨🟨🟨🟨🟨🟨🟥🟥🟥🟥🟥🟥🟥
            望京线  最堵京密路
            54分 · 拥堵 · 堵4.5公里
            🟨🟨🟨🟨🟨🟨🟨🟨🟨🟨🟨🟥🟥🟥
        """.trimIndent()
        assertEquals(expected, n.bigText)

        val lines = n.bigText.split("\n")
        assertEquals("3 条路线 = 9 行", 9, lines.size)
        // 第 1 行不再有状态 emoji（状态由第 2 行文字 + 第 3 行色带表达）
        assertFalse("第 1 行不应以状态圆点开头", lines[0].startsWith("🔴"))
        assertTrue("第 1 行用两个空格分隔路线名与「最堵」", lines[0].contains("  "))
        assertFalse("第 2 行不应重复「最堵」", lines[1].contains("最堵"))
        // 色带行独立、14 格、格子之间无空格（emoji 是代理对，按码点计数）
        for (i in listOf(2, 5, 8)) {
            val cells = lines[i].codePointCount(0, lines[i].length)
            assertEquals("第 ${i + 1} 行应为 14 格色带", TrafficUtils.NOTIF_BAND_CELLS, cells)
            assertFalse("色带行内不得有空格", lines[i].contains(" "))
        }
        // 色带左端=出发地、右端=目的地：该路线拥堵在末段 -> 红色集中在右端
        assertTrue("拥堵在末段时色带右端应为红", lines[2].endsWith("🟥🟥"))
        assertTrue("色带左端应为出发地侧（缓行=黄）", lines[2].startsWith("🟨"))
    }

    @Test
    fun buildNotificationContent_degraded_keepsWorstRoad() {
        // 降级不再删内容：第 1 行的路线名/路名是核心信息（原来「推荐行去掉路名」的规则已废弃）
        val a = rt(
            "a", "银河SOHO线", 1320, "拥堵", 22000, 3200,
            listOf(CongestedRoad("西直门北大街", 3000))
        ).copy(degraded = true)
        val n = TrafficUtils.buildNotificationContent(0, listOf(a), "08:05")
        assertEquals("银河SOHO线  最堵西直门北大街", n.bigText.split("\n")[0])
        assertTrue("降级时第 1 行仍带路名", n.bigText.contains("最堵"))
        // 降级提示由 NotificationHelper 追加，纯函数内不出现
        assertFalse("纯函数不应内嵌降级提示", n.bigText.contains("模拟数据"))
        // 路名同时留在折叠态正文（锁屏可见）
        assertEquals("拥堵 · 堵3.2公里 · 最堵西直门北大街", n.contentText)
    }

    @Test
    fun buildNotificationContent_singleRoute_threeLines() {
        val a = rt("a", "上班走环线", 2760, "缓行", 22000, 0)
        val c = TrafficUtils.buildNotificationContent(0, listOf(a), "8:05")
        assertEquals("🟡 上班走环线 46分", c.title)
        assertEquals("", c.subText)
        assertEquals("缓行 · 全程22公里", c.contentText)
        val expectedBigText = """
            上班走环线
            46分 · 缓行
            🟨🟨🟨🟨🟨🟨🟨🟨🟨🟨🟨🟨🟨🟨
        """.trimIndent()
        assertEquals("无拥堵：第 1 行只有路线名、第 2 行无「堵」", expectedBigText, c.bigText)
        assertEquals("1 条路线 = 3 行", 3, c.bigText.split("\n").size)
        assertFalse("无拥堵不应出现「最堵」", c.bigText.contains("最堵"))
    }

    @Test
    fun buildNotificationContent_rowBudget() {
        // 1/2/3 条 = 3/6/9 行；4 条 = 3×3 + 「另有 1 条更慢」= 10 行（已超展开态预算）
        fun mk(i: Int) = rt("r$i", "路线$i", 1800 + i * 60, "畅通", 20000, 0)
        fun count(n: Int) =
            TrafficUtils.buildNotificationContent(0, (0 until n).map { mk(it) }, "8:05")
                .bigText.split("\n").size
        assertEquals("1 条 = 3 行", 3, count(1))
        assertEquals("2 条 = 6 行", 6, count(2))
        assertEquals("3 条 = 9 行", 9, count(3))

        val four = TrafficUtils.buildNotificationContent(0, (0 until 4).map { mk(it) }, "8:05")
        val fourLines = four.bigText.split("\n")
        assertEquals("4 条 = 3×3 + 1", 10, fourLines.size)
        assertEquals("另有 1 条更慢", fourLines.last())
        assertFalse("第 4 条不应出现", four.bigText.contains("路线3"))

        // 降级：先裁掉「另有 N 条更慢」（唯一保留的降级裁剪），把行数让给末行提示
        val fourDeg = TrafficUtils.buildNotificationContent(
            0, (0 until 4).map { mk(it).copy(degraded = true) }, "8:05"
        )
        assertEquals("降级时裁掉截断提示行", 9, fourDeg.bigText.split("\n").size)
        assertFalse("降级时不应出现「另有」", fourDeg.bigText.contains("另有"))
    }

    @Test
    fun buildNotificationContent_twoLineMode_switch() {
        // NOTIF_ROUTE_LINES 改 2 时的退版行为（本测直接传 routeLines=2 验证）
        val a = rt("a", "上班走环线", 2760, "缓行", 21200, 0)
        val b = rt(
            "b", "上班走四环", 3300, "拥堵", 18000, 8000,
            listOf(CongestedRoad("东四环", 8000))
        )
        val c = TrafficUtils.buildNotificationContent(0, listOf(a, b), "8:05", routeLines = 2)
        val expected = """
            🟡 上班走环线 46分 缓行
            🟨🟨🟨🟨🟨🟨🟨🟨🟨🟨🟨🟨🟨🟨
            🔴 上班走四环 55分 拥堵 堵8公里 最堵东四环
            🟨🟨🟨🟨🟨🟨🟨🟨🟥🟥🟥🟥🟥🟥
        """.trimIndent()
        assertEquals(expected, c.bigText)
        assertEquals("2 条 × 2 行 = 4", 4, c.bigText.split("\n").size)
        // 默认仍是每条 3 行
        assertEquals(3, TrafficUtils.NOTIF_ROUTE_LINES)
    }

    @Test
    fun buildNotificationContent_longRoadName_truncatedToSixChars() {
        // 银河SOHO线(5 宽) + 1 + 最堵(2) + 13 字路名 = 21 > 18 -> 路名截前 6 字 + …
        val long = rt(
            "a", "银河SOHO线", 1380, "严重拥堵", 22000, 8000,
            listOf(CongestedRoad("京通快速路辅路建国门内大街", 8000))
        )
        assertEquals(
            "超宽应截断（避免折行吃掉行数预算）",
            "银河SOHO线  最堵京通快速路辅…",
            TrafficUtils.buildNotificationContent(0, listOf(long), "08:05").bigText.split("\n")[0]
        )
        // 14 宽（5 + 1 + 2 + 6）= 未超预算 -> 路名完整
        val ok = rt(
            "b", "银河SOHO线", 1380, "严重拥堵", 22000, 8000,
            listOf(CongestedRoad("建国门内大街", 8000))
        )
        assertEquals(
            "未超预算不得截断",
            "银河SOHO线  最堵建国门内大街",
            TrafficUtils.buildNotificationContent(0, listOf(ok), "08:05").bigText.split("\n")[0]
        )
        // 路线名本身超长时不主动截断（只截路名）
        val longName = rt("c", "一二三四五六七八九十壹贰叁", 1380, "严重拥堵", 22000, 0)
        assertEquals(
            "路线名全名保留（不主动截断）",
            "一二三四五六七八九十壹贰叁",
            TrafficUtils.buildNotificationContent(0, listOf(longName), "08:05").bigText.split("\n")[0]
        )
    }

    @Test
    fun buildNotificationContent_allFailed() {
        val err = RouteTraffic(route = route("e", "走环线"), error = "获取失败")
        val c = TrafficUtils.buildNotificationContent(0, listOf(err), "8:05")
        assertEquals("⚪ 上班路况", c.title)
        assertEquals("subText 槽位已停用，恒空串", "", c.subText)
        assertEquals("路况没取到，点开重试", c.contentText)
        assertEquals("⚪ 路况没取到，点开重试", c.bigText)
    }

    @Test
    fun buildNotificationContent_alternateFailed() {
        val ok = rt("a", "上班走环线", 2760, "缓行", 21200, 0)
        val bad = RouteTraffic(route = route("b", "上班走四环"), error = "获取失败")
        val c = TrafficUtils.buildNotificationContent(0, listOf(ok, bad), "8:05")
        assertEquals("缓行 · 全程21.2公里", c.contentText)
        val expectedBigText = """
            上班走环线
            46分 · 缓行
            🟨🟨🟨🟨🟨🟨🟨🟨🟨🟨🟨🟨🟨🟨
            ⚪ 上班走四环 没取到
        """.trimIndent()
        assertEquals(expectedBigText, c.bigText)
        // 失败行只占 1 行、不画色带（画一条空白带会被误读成"全程未知"）
        assertEquals("成功 3 行 + 失败 1 行 = 4", 4, c.bigText.split("\n").size)
        assertFalse("失败行不应画色带", c.bigText.split("\n").last().contains("⬜"))
    }

    @Test
    fun buildNotificationContent_sortsByDuration_soFastestIsFirst() {
        // 录入顺序：最慢的排第一；展开态应按耗时升序、「最快那条」自然落在最前（无推荐箭头标识）
        val slow = rt("slow", "上班走五环", 3600, "严重拥堵", 20000, 12500)
        val fast = rt("fast", "上班走环线", 2760, "缓行", 21200, 0)
        val c = TrafficUtils.buildNotificationContent(0, listOf(slow, fast), "8:05")
        assertEquals("🟡 上班走环线 46分", c.title)
        val lines = c.bigText.split("\n")
        assertEquals(6, lines.size)
        assertEquals("上班走环线", lines[0])
        assertEquals("46分 · 缓行", lines[1])
        assertEquals("上班走五环", lines[3])
        assertEquals("60分 · 严重拥堵 · 堵12.5公里", lines[4])
    }

    @Test
    fun buildNotificationContent_truncatesAfterThreeRoutes() {
        val routes = (0 until 7).map {
            rt("r$it", "路线$it", 1800 + it * 60, "畅通", 20000, 0)
        }
        val c = TrafficUtils.buildNotificationContent(0, routes, "8:05")
        val lines = c.bigText.split("\n")
        // 3 条路线 × 3 行 + 1 行「另有 N 条更慢」
        assertEquals(10, lines.size)
        assertEquals("另有 4 条更慢", lines[9])
        assertEquals("路线2", lines[6])
        assertFalse(c.bigText.contains("路线3"))
    }

    @Test
    fun buildNotificationContent_homeDirection_label() {
        // 方向只影响「全部失败」时的 title；正常情况下 title 是路线名优先
        val a = rt("a", "下班走环线", 2760, "缓行", 21200, 0)
        val c = TrafficUtils.buildNotificationContent(1, listOf(a), "18:30")
        assertEquals("🟡 下班走环线 46分", c.title)
        assertEquals("subText 不再显示方向/时间", "", c.subText)
        val err = RouteTraffic(route = route("e", "下班走环线"), error = "获取失败")
        assertEquals(
            "⚪ 下班路况",
            TrafficUtils.buildNotificationContent(1, listOf(err), "18:30").title
        )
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

    // ------------------------------------------------------------------
    // roadsLine：详情页「拥堵路段清单」（常显一行，装不下才截断并给 ▾）
    // ------------------------------------------------------------------

    private fun roadList(vararg pairs: Pair<String, Int>): List<CongestedRoad> =
        pairs.map { CongestedRoad(it.first, it.second) }

    @Test
    fun roadsLine_emptyList_isBlankAndNotTruncated() {
        // 空列表 = 全程畅通：整行收起，也不能让调用方以为「有东西没显示」
        assertEquals("" to false, TrafficUtils.roadsLine(emptyList(), expanded = false))
        assertEquals("" to false, TrafficUtils.roadsLine(emptyList(), expanded = true))
    }

    @Test
    fun roadsLine_singleShortRoad_isWhole() {
        // 「天马山隧道 1.2公里」= 5 + 0.5 + 3.5 = 9，预算 24 内
        val (text, truncated) = TrafficUtils.roadsLine(roadList("天马山隧道" to 1200), expanded = false)
        assertEquals("天马山隧道 1.2公里", text)
        assertFalse(truncated)
    }

    @Test
    fun roadsLine_twoRoadsWithinBudget_isWhole() {
        // 9 + 2（" · "）+ 7 = 18 <= 24：两段都放得下，不截断、不给箭头
        val (text, truncated) = TrafficUtils.roadsLine(
            roadList("天马山隧道" to 1200, "海翔大道" to 800),
            expanded = false
        )
        assertEquals("天马山隧道 1.2公里 · 海翔大道 800米", text)
        assertFalse(truncated)
    }

    @Test
    fun roadsLine_fiveRoads_truncatedWithHiddenCount() {
        // 9 + 2 + 7 = 18 放得下两段；再加「翔安隧道 500米」（7）→ 27 > 24，停在这里。
        // 没显示的 3 段压成「另 3 处」，N 必须是「没显示的处数」，不是总处数。
        // 后缀也要留地方：18 + 2 + 3.5 = 23.5 <= 24，所以两段都能留下。
        val list = roadList(
            "天马山隧道" to 1200,
            "海翔大道" to 800,
            "翔安隧道" to 500,
            "环岛路" to 300,
            "仙岳路" to 1500
        )
        val (text, truncated) = TrafficUtils.roadsLine(list, expanded = false)
        assertTrue(truncated)
        assertEquals("天马山隧道 1.2公里 · 海翔大道 800米 · 另 3 处", text)
        assertTrue(
            "截断后整行宽度必须仍 <= 预算（否则照样折行，等于这个函数白做）：${TrafficUtils.displayWidth(text)}",
            TrafficUtils.displayWidth(text) <= TrafficUtils.ROADS_LINE_MAX_WIDTH
        )
    }

    @Test
    fun roadsLine_suffixWidthCountedInBudget_dropsLastSegment() {
        // 这条是 review 抓到的漏洞：累加阶段两段正好占满 24.0，但截断后还要挂「 · 另 1 处」（3.5），
        // 拼上去 29.5 就折行了。修法是判定要截断后从末尾往回丢，直到整行真的放得下。
        val list = roadList(
            "沪昆高速上海段北侧辅道" to 1200,   // 11 + 0.5 + 3.5 = 15
            "海翔大道" to 800,                  // 7
            "仙岳路" to 1500                    // 7
        )
        // 15 + 2 + 7 = 24.0（不超），所以累加阶段会留下两段；算上后缀就超，必须丢成一段
        val (text, truncated) = TrafficUtils.roadsLine(list, expanded = false)
        assertTrue(truncated)
        assertEquals("沪昆高速上海段北侧辅道 1.2公里 · 另 2 处", text)
        assertTrue(
            "算上后缀后仍须 <= 预算：${TrafficUtils.displayWidth(text)}",
            TrafficUtils.displayWidth(text) <= TrafficUtils.ROADS_LINE_MAX_WIDTH
        )
    }

    @Test
    fun roadsLine_reviewCounterexample_fitsInOneLine() {
        // review 给的真实反例（改之前会输出 24.5 宽的两段文本）：
        // ["道 800米", "集桥大沧环门路道海道 300米", "道 800米"]
        val list = roadList("道" to 800, "集桥大沧环门路道海道" to 300, "道" to 800)
        val (text, truncated) = TrafficUtils.roadsLine(list, expanded = false)
        assertTrue(truncated)
        assertEquals("道 800米 · 另 2 处", text)
        assertTrue(
            "反例也必须落在一行内：${TrafficUtils.displayWidth(text)}",
            TrafficUtils.displayWidth(text) <= TrafficUtils.ROADS_LINE_MAX_WIDTH
        )
    }

    @Test
    fun roadsLine_truncatedTextNeverExceedsBudget() {
        // 不变量（穷举里已按 1~6 段 × 1~12 字 × 1~12 米全跑过）：只要 truncated 为真，
        // 整行宽度就必须 <= 预算。这里挑几组代表值钉在单测里，CI 每次都会复查。
        val cases = listOf(
            roadList("天马山隧道" to 1200, "海翔大道" to 800, "翔安隧道" to 500),
            roadList("道" to 800, "集桥大沧环门路道海道" to 300, "道" to 800),
            roadList("环岛路" to 300, "仙岳路" to 1500, "海翔大道" to 800, "翔安隧道" to 500),
            roadList("一二三四五六七八九十壹" to 999, "海翔大道" to 800)
        )
        for (list in cases) {
            val (text, truncated) = TrafficUtils.roadsLine(list, expanded = false)
            if (truncated) {
                assertTrue(
                    "截断后超预算：${text} = ${TrafficUtils.displayWidth(text)}",
                    TrafficUtils.displayWidth(text) <= TrafficUtils.ROADS_LINE_MAX_WIDTH
                )
            }
        }
    }

    @Test
    fun roadsLine_suffixSaysAnotherNotDeng() {
        // 「等 N 处」会被读成「总共 N 处」（苹果、香蕉等 3 种水果），而这里的意思是「还有 N 处没显示」。
        // 「另 N 处」没有这个歧义，N=1 时也通顺，所以后缀只能用「另」。
        val list = roadList(
            "天马山隧道" to 1200, "海翔大道" to 800, "翔安隧道" to 500,
            "环岛路" to 300, "仙岳路" to 1500
        )
        val (text, truncated) = TrafficUtils.roadsLine(list, expanded = false)
        assertTrue(truncated)
        assertTrue("后缀必须是「另 N 处」，实际：$text", text.endsWith("另 3 处"))
        assertFalse("不许再用「等 N 处」，实际：$text", text.contains("等 "))
    }

    @Test
    fun roadsLine_firstSegmentOverBudget_isKeptAndMayFold() {
        // 首段 15 字路名 = 19 宽；再加后缀 5.5 → 24.5，超了。
        // 但这里**必须**保留首段：截成空串等于这一行白占位置，用户还不知道是哪一段堵。
        // 代价是这一行会折成两行 —— 这是唯一允许折行的例外，比「看不见哪段堵」划算。
        val list = roadList(
            "沪昆高速上海段北侧辅道应急车道" to 1200,
            "海翔大道" to 800,
            "仙岳路" to 1500
        )
        val (text, truncated) = TrafficUtils.roadsLine(list, expanded = false)
        assertTrue(truncated)
        assertEquals("沪昆高速上海段北侧辅道应急车道 1.2公里 · 另 2 处", text)
        assertTrue("首段必须留着", text.startsWith("沪昆高速上海段北侧辅道应急车道"))
    }

    @Test
    fun roadsLine_singleOverlongRoad_keptWholeAndNotTruncated() {
        // 只有一段、且这一段单独就超预算：仍然原样返回、且**不算截断**。
        // 理由：没有段落被藏起来，点开看到的内容一模一样，给 ▾ 就是骗人
        // （RouteDetailActivity 也只在 truncated 时才接点击）。这一行交给 TextView 折行即可。
        val long = "北京市朝阳区建国路辅路京通快速入口南侧辅路"
        val (text, truncated) = TrafficUtils.roadsLine(roadList(long to 1200), expanded = false)
        assertEquals("$long 1.2公里", text)
        assertFalse(truncated)
    }

    @Test
    fun roadsLine_expanded_alwaysWhole() {
        // 展开态一律给全部、且不算截断：用户自己点的，折行也认
        val list = roadList(
            "天马山隧道" to 1200,
            "海翔大道" to 800,
            "翔安隧道" to 500,
            "环岛路" to 300,
            "仙岳路" to 1500
        )
        val (text, truncated) = TrafficUtils.roadsLine(list, expanded = true)
        assertEquals(
            "天马山隧道 1.2公里 · 海翔大道 800米 · 翔安隧道 500米 · 环岛路 300米 · 仙岳路 1.5公里",
            text
        )
        assertFalse(truncated)
    }

    @Test
    fun roadsLine_budgetIsTunable() {
        // maxWidth 可传入：调大以后同样的列表就不再截断（这条用例同时说明 24 这个数字
        // 是「预算」而不是「写死的截断点」，改屏幕宽度时只该动常量、不该改逻辑）
        val list = roadList("天马山隧道" to 1200, "海翔大道" to 800, "翔安隧道" to 500)
        assertFalse(TrafficUtils.roadsLine(list, expanded = false, maxWidth = 100.0).second)
        assertTrue(TrafficUtils.roadsLine(list, expanded = false, maxWidth = 10.0).second)
    }
}
