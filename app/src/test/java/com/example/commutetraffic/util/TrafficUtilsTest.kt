package com.example.commutetraffic.util

import com.example.commutetraffic.model.CongestedRoad
import com.example.commutetraffic.model.Route
import com.example.commutetraffic.model.RouteTraffic
import com.example.commutetraffic.model.TrafficSegment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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
     *
     * **[status] 必须等于 segments 派生出来的 `worstStatus`**：`worstStatus` 是计算属性
     * （`model/Models.kt:95`），由 segments 决定，不由入参决定。下面那道 `require` 就是拦这件事——
     * 注释只在有人翻到函数定义时才看得到，而写用例的人常常是照着上一条复制粘贴。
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
        val built = RouteTraffic(
            route = route(id, name),
            durationSec = durSec,
            distanceMeters = dist,
            segments = segs,
            congestedRoads = roads
        )
        // worstStatus 是计算属性（Models.kt:95），由 segments 派生，不由入参决定。
        // 传入的 status 必须等于派生结果，否则这个组合在真实数据里不存在
        // （例如「畅通 + cong>0」会派生成「缓行」），拿它写断言等于测一个假场景。
        require(built.worstStatus == status) {
            // 注意模板一律用大括号形式（如 ${name}）：裸插值紧跟全角逗号时，Kotlin 词法会把
            // 「变量名 + 中文标点」当成一个整体标识符（中文字符是合法标识符字符）→ 编译失败。
            // test.js 的 B-14 守卫专拦这一类，注释里也别写裸插值。
            "rt(${name})：传入 status=${status}，但 segments 派生出 ${built.worstStatus}。" +
                "status 应当写「最堵那一段」的状态，不是整条路的平均；" +
                "想造拥堵就把它放进 cong 参数（拥堵段），不要同时传 status=\"畅通\"。"
        }
        return built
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
    fun statusLine_isDetailCopy_unchangedByNotification() {
        // statusLine 只服务详情页（折叠态 resStatus / 通知单条路线那一行），本函数一个字都没改：
        // 有拥堵 -> 带「最堵{路名}」；无拥堵 -> 只有状态词
        val jam = rt(
            "a", "走环线", 2760, "拥堵", 21200, 3200,
            listOf(CongestedRoad("西直门北大街", 3000))
        )
        assertEquals("拥堵 · 堵3.2公里 · 最堵西直门北大街", TrafficUtils.statusLine(jam))
        val smooth = rt("b", "走环线", 2760, "畅通", 22000, 0)
        assertEquals("顺畅", TrafficUtils.statusLine(smooth))
    }

    @Test
    fun buildNotificationContent_contentText_isStatusShort_notStatusLine() {
        // 折叠态正文只用 statusShort（状态词 · 里程），**没有**「最堵{路名}」也**没有**「全程{km}」：
        // 锁屏这行固定是「结论 → 两个空格 → 色带」，路名是最先被系统省略的尾段，给了也看不见
        val jam = rt(
            "a", "成功大道", 1860, "拥堵", 17800, 5100,
            listOf(CongestedRoad("仙岳路", 3200))
        )
        val c = TrafficUtils.buildNotificationContent(0, listOf(jam), "08:05")
        assertEquals("拥堵 · 仙岳路5.1公里  🟨🟨🟨🟧", c.contentText)
        assertFalse("折叠态不显示最堵路名", c.contentText.contains("最堵"))
        assertFalse("折叠态不显示总里程（用户明确说没用）", c.contentText.contains("全程"))
        assertFalse("折叠态不重复路线名", c.contentText.contains("成功大道"))
        // 展开态（只有 1 条路线）同样用 statusShort：给路名、但不带「最堵{路名}」（那是 statusLine 的活）
        assertTrue("展开态单条行仍给路名（紧贴里程前）", c.bigText.contains("仙岳路"))
        assertFalse("展开态单条行不带「最堵」", c.bigText.contains("最堵"))
    }

    // ------------------------------------------------------------------
    // 通知四槽位（docs/notification-copy-spec.md 是唯一真相源；下面 S1–S6 逐字对齐它 §3）
    //
    // 样例数据见规格 §3.0：上班；海翔大道 27分 畅通 / 成功大道 31分 拥堵 5.1km 最堵仙岳路 /
    // 环岛干道 38分 严重拥堵 12.5km 最堵演武大桥。色带字符由 bandCells 按 segments 切格算出，
    // 不是写死的（下面的 segments 是 rt() 按「缓行填充 + 拥堵尾段」构造，色带因此是左黄右红）。
    // ------------------------------------------------------------------

    private fun specHaiXiang() = rt("a", "海翔大道", 1620, "畅通", 19300, 0)

    private fun specChengGong() = rt(
        "b", "成功大道", 1860, "拥堵", 17800, 5100,
        listOf(CongestedRoad("仙岳路", 3200))
    )

    private fun specHuanDao() = rt(
        "c", "环岛干道", 2280, "严重拥堵", 21000, 12500,
        listOf(CongestedRoad("演武大桥", 6000))
    )

    /** 色带行的码点数（emoji 是代理对，必须按码点算，不能按 length 算）。 */
    private fun cells(line: String) = line.codePointCount(0, line.length)

    @Test
    fun buildNotificationContent_S1_singleRoute_smooth() {
        val c = TrafficUtils.buildNotificationContent(0, listOf(specHaiXiang()), "08:05")
        // title：方向在最前（两态都能看到），路线名全名，耗时垫后
        assertEquals("上班 海翔大道 27分", c.title)
        assertEquals("subText 槽位已停用", "", c.subText)
        // 折叠态：状态词 + 两个半角空格 + 4 格色带（色带在行尾）
        assertEquals("顺畅  🟩🟩🟩🟩", c.contentText)
        // 展开态：只有 1 条 -> 不重复名字和耗时，改说「堵在哪」；全通畅时只剩一句确认
        assertEquals(
            "全程没有堵点\n🟩🟩🟩🟩🟩🟩🟩🟩🟩🟩🟩🟩🟩🟩",
            c.bigText
        )
        assertEquals("1 条路线 = 2 行 bigText（+ title）", 3, c.bigText.split("\n").size + 1)
    }

    @Test
    fun buildNotificationContent_S2_singleRoute_jammed() {
        val c = TrafficUtils.buildNotificationContent(0, listOf(specChengGong()), "08:05")
        assertEquals("上班 成功大道 31分", c.title)
        assertEquals("拥堵 · 仙岳路5.1公里  🟨🟨🟨🟧", c.contentText)
        // 单条路线那一行直接用 notifSingleLine（= statusShort），允许折行、路名不截断
        assertEquals(
            "拥堵 · 仙岳路5.1公里\n🟨🟨🟨🟨🟨🟨🟨🟨🟨🟨🟧🟧🟧🟧",
            c.bigText
        )
        assertEquals(3, c.bigText.split("\n").size + 1)
    }

    @Test
    fun buildNotificationContent_S3_multiRoute_allSmooth() {
        // 三条全部畅通：每条仍要自报名字和耗时（否则读者对不上谁是谁）
        val a = specHaiXiang()
        val b = rt("b", "成功大道", 1860, "畅通", 17800, 0)
        val cc = rt("c", "环岛干道", 2280, "畅通", 21000, 0)
        val c = TrafficUtils.buildNotificationContent(0, listOf(a, b, cc), "08:05")

        assertEquals("上班 海翔大道 27分", c.title)
        assertEquals("顺畅  🟩🟩🟩🟩", c.contentText)
        val expected = """
            海翔大道 27分 顺畅
            🟩🟩🟩🟩🟩🟩🟩🟩🟩🟩🟩🟩🟩🟩
            成功大道 31分 顺畅
            🟩🟩🟩🟩🟩🟩🟩🟩🟩🟩🟩🟩🟩🟩
            环岛干道 38分 顺畅
            🟩🟩🟩🟩🟩🟩🟩🟩🟩🟩🟩🟩🟩🟩
        """.trimIndent()
        assertEquals(expected, c.bigText)
        assertEquals("3 条 × 2 行 = 6 行 bigText（+ title = 7）", 7, c.bigText.split("\n").size + 1)
    }

    @Test
    fun buildNotificationContent_S4_multiRoute_withJam() {
        val c = TrafficUtils.buildNotificationContent(
            0, listOf(specHaiXiang(), specChengGong(), specHuanDao()), "08:05"
        )
        assertEquals("上班 海翔大道 27分", c.title)
        assertEquals("顺畅  🟩🟩🟩🟩", c.contentText)
        val expected = """
            海翔大道 27分 顺畅
            🟩🟩🟩🟩🟩🟩🟩🟩🟩🟩🟩🟩🟩🟩
            成功大道 31分 拥堵 5.1公里
            🟨🟨🟨🟨🟨🟨🟨🟨🟨🟨🟧🟧🟧🟧
            环岛干道 38分 严重拥堵 12.5公里
            🟨🟨🟨🟨🟨🟨🟥🟥🟥🟥🟥🟥🟥🟥
        """.trimIndent()
        assertEquals(expected, c.bigText)
        val lines = c.bigText.split("\n")
        assertEquals(7, lines.size + 1)
        // 多路线行不给路名：路名只在单条路线时才有意义，且是最先被系统省略的尾段。
        // 这里没有「一行能放几个字」的断言 —— 通知链不做宽度判定，那是设备的事。
        assertFalse("多路线行不给最堵路名", c.bigText.contains("最堵"))
        // 展开态每一行都不得带状态 emoji（颜色由紧跟的色带表达）
        for (i in listOf(0, 2, 4)) {
            assertFalse("说明行不放 emoji：${lines[i]}", lines[i].startsWith("🟩") || lines[i].startsWith("🟧") || lines[i].startsWith("🟥"))
            assertFalse("说明行不放 emoji：${lines[i]}", lines[i].startsWith("🔴") || lines[i].startsWith("🟡"))
        }
        // 色带行独占一行、14 格、格子之间不加空格
        for (i in listOf(1, 3, 5)) {
            assertEquals("第 ${i + 1} 行应为 14 格色带", TrafficUtils.NOTIF_BAND_CELLS, cells(lines[i]))
            assertFalse("色带行内不得有空格", lines[i].contains(" "))
        }
        // 色带左端=出发地、右端=目的地：拥堵在尾段 -> 红色集中在右端
        assertTrue("拥堵在尾段时色带右端应为红", lines[5].endsWith("🟥🟥"))
        assertTrue("色带左端应为出发地侧（缓行=黄）", lines[5].startsWith("🟨"))
    }

    @Test
    fun buildNotificationContent_S5_alternateFailed() {
        // 一条成功 + 一条失败：bigText 里有 2 个条目，所以成功那条**也要带名字**
        // （只剩一条成功也不能省名字，否则读者对不上谁是谁 —— 规格 §7.2）
        val ok = specHaiXiang()
        val bad = RouteTraffic(route = route("b", "成功大道"), error = "获取失败")
        val c = TrafficUtils.buildNotificationContent(0, listOf(ok, bad), "08:05")
        assertEquals("上班 海翔大道 27分", c.title)
        assertEquals("顺畅  🟩🟩🟩🟩", c.contentText)
        val expected = """
            海翔大道 27分 顺畅
            🟩🟩🟩🟩🟩🟩🟩🟩🟩🟩🟩🟩🟩🟩
            ⚪ 成功大道 没取到
        """.trimIndent()
        assertEquals(expected, c.bigText)
        // 失败行只占 1 行、不画色带（画一条空白带会被误读成「全程未知」）
        assertEquals("成功 2 行 + 失败 1 行 = 3（+ title = 4）", 4, c.bigText.split("\n").size + 1)
        assertFalse("失败行不应画色带", c.bigText.split("\n").last().contains("⬜"))
    }

    @Test
    fun buildNotificationContent_S6_allFailed() {
        // 全部失败：本场景一个字都没改（今天已经带方向、已经说清该怎么办）
        val err = RouteTraffic(route = route("e", "海翔大道"), error = "获取失败")
        val c = TrafficUtils.buildNotificationContent(0, listOf(err), "08:05")
        assertEquals("⚪ 上班路况", c.title)
        assertEquals("subText 槽位已停用，恒空串", "", c.subText)
        assertEquals("路况没取到，点开重试", c.contentText)
        assertEquals("⚪ 路况没取到，点开重试", c.bigText)
    }

    @Test
    fun buildNotificationContent_title_directionFirst_noEmoji() {
        // title 是唯一「折叠态和展开态都会渲染」的槽位，方向必须钉在最前面：
        // 通知栏从右往左省略，名字尾部和耗时可能被吃掉，方向在最前面就永远保得住。
        val ten = "一二三四五六七八九十"   // 长路线名：不主动截断，也不做宽度自检
        val a = rt("a", ten, 1620, "严重拥堵", 21000, 12500)
        val c = TrafficUtils.buildNotificationContent(0, listOf(a), "08:05")
        assertTrue("方向必须是 title 第 1 个字段", c.title.startsWith("上班 "))
        assertEquals("上班 一二三四五六七八九十 27分", c.title)
        assertFalse("title 不放状态 emoji", c.title.startsWith("🔴") || c.title.startsWith("🟢"))
        // 另一档长名同样给全名：能显示多少由系统决定，纯函数只管字段顺序
        val eight = rt("b", "一二三四五六七八", 1620, "畅通", 21000, 0)
        assertEquals(
            "上班 一二三四五六七八 27分",
            TrafficUtils.buildNotificationContent(0, listOf(eight), "08:05").title
        )
        // 下班方向同样把方向钉在最前面
        assertEquals("下班 海翔大道 27分", TrafficUtils.buildNotificationContent(1, listOf(specHaiXiang()), "18:30").title)
    }

    @Test
    fun buildNotificationContent_collapsedBand_atEnd_fourCells() {
        val c = TrafficUtils.buildNotificationContent(0, listOf(specChengGong()), "08:05")
        assertEquals("折叠态色带 4 格", 4, TrafficUtils.NOTIF_BAND_CELLS_COLLAPSED)
        assertEquals("展开态仍是 14 格", 14, TrafficUtils.NOTIF_BAND_CELLS)
        // 结论在前、色带在行尾：被截时先丢带子尾段，不会丢掉「拥堵」这个结论
        val head = "拥堵 · 仙岳路5.1公里"
        assertTrue("contentText 必须以状态词开头", c.contentText.startsWith("拥堵"))
        assertTrue("色带必须在行尾", c.contentText.endsWith("🟧"))
        // 文字与色带之间是**两个半角空格**（emoji 自带左右留白不均匀，一个空格会粘在一起）
        assertTrue("文字与色带之间必须两个半角空格", c.contentText.startsWith("$head  🟨"))
        assertFalse("行尾不得留空格", c.contentText.endsWith(" "))
        // 格数是产品定的分段粒度，与设备无关；这里只核对格数，不做任何宽度判定
        assertEquals(4, cells(c.contentText.substring(head.length + 2)))
    }

    @Test
    fun buildNotificationContent_emptySegments_unknownAndNoTrailingSpace() {
        // 「色带为空」的来源之一：**没有分段**。
        // 注意 worstStatus 是**计算属性**（Models.kt:95），空列表走 maxByOrNull -> ?: "未知"，
        // 所以这条路线的状态是「未知」，不是「畅通」——「没填状态」不等于「一路畅通」。
        val noSeg = RouteTraffic(
            route = route("x", "海翔大道"),
            durationSec = 1620,
            distanceMeters = 0,
            segments = emptyList()
        )
        val c = TrafficUtils.buildNotificationContent(0, listOf(noSeg), "08:05")
        assertEquals("未知", c.contentText)
        assertFalse("色带为空时行尾不得留空格", c.contentText.endsWith(" "))
        // 状态未知既不是「畅通」也不是「拥堵」，展开态同样走 statusShort 给「未知」：
        // 空分段是「不知道」，不能误报「全程没有堵点」（同轮已修掉纯缓行误报，未知同理）
        assertEquals("未知", c.bigText)
    }

    @Test
    fun buildNotificationContent_zeroDistanceSegments_bandEmptyNoTrailingSpace() {
        // 「色带为空」的来源之二：**有分段但总距离为 0**（bandCells 里 total <= 0 -> []）。
        // 这条状态是「畅通」（segments 真的给了畅通段），所以折叠态结论是「顺畅」。
        // 与上一条的差别就在这：色带都为空，状态词却不同 —— 断言不能混用。
        val zero = RouteTraffic(
            route = route("x", "海翔大道"),
            durationSec = 1620,
            distanceMeters = 0,
            segments = listOf(TrafficSegment(status = "畅通", distance = 0))
        )
        val c = TrafficUtils.buildNotificationContent(0, listOf(zero), "08:05")
        assertEquals("顺畅", c.contentText)
        assertFalse("色带为空时行尾不得留空格", c.contentText.endsWith(" "))
        assertEquals("全程没有堵点", c.bigText)
    }

    @Test
    fun buildNotificationContent_singleRoute_noNameNoDuration() {
        // 只有 1 条时，展开态不再重复 title 已经说过的名字和耗时，只给「状态 · 里程」
        // （缓行也给里程，消除「纯缓行误报全程没有堵点」）
        val a = rt("a", "上班走环线", 2760, "缓行", 22000, 0)
        val c = TrafficUtils.buildNotificationContent(0, listOf(a), "08:05")
        assertEquals("上班 上班走环线 46分", c.title)
        assertFalse("单条展开态不重复路线名", c.bigText.contains("上班走环线"))
        assertFalse("单条展开态不重复耗时", c.bigText.contains("46分"))
        assertEquals("缓行 · 22公里", c.bigText.split("\n")[0])
        assertFalse("纯缓行不得报全程没有堵点", c.bigText.contains("全程没有堵点"))
        assertEquals("1 条路线 = 2 行", 2, c.bigText.split("\n").size)
    }

    @Test
    fun buildNotificationContent_rowBudget() {
        // 每条最多 2 行：1/2/3 条 = 2/4/6 行；4 条 = 6 + 「另有 1 条更慢」= 7 行
        fun mk(i: Int) = rt("r$i", "路线$i", 1800 + i * 60, "畅通", 20000, 0)
        fun count(n: Int) =
            TrafficUtils.buildNotificationContent(0, (0 until n).map { mk(it) }, "08:05")
                .bigText.split("\n").size
        assertEquals("1 条 = 2 行", 2, count(1))
        assertEquals("2 条 = 4 行", 4, count(2))
        assertEquals("3 条 = 6 行", 6, count(3))

        val four = TrafficUtils.buildNotificationContent(0, (0 until 4).map { mk(it) }, "08:05")
        val fourLines = four.bigText.split("\n")
        assertEquals("4 条 = 3×2 + 1", 7, fourLines.size)
        assertEquals("另有 1 条更慢", fourLines.last())
        assertFalse("第 4 条不应出现", four.bigText.contains("路线3"))
        // 加 title 共 8 行，落在展开态常见 6~8 行预算内（旧三行格式这里是 11 行，必被截）
        assertEquals(8, fourLines.size + 1)

        // 降级：先裁掉「另有 N 条更慢」（唯一保留的降级裁剪），把行数让给末行提示
        val fourDeg = TrafficUtils.buildNotificationContent(
            0, (0 until 4).map { mk(it).copy(degraded = true) }, "08:05"
        )
        assertEquals("降级时裁掉截断提示行", 6, fourDeg.bigText.split("\n").size)
        assertFalse("降级时不应出现「另有」", fourDeg.bigText.contains("另有"))
    }

    @Test
    fun buildNotificationContent_rowLine_neverCarriesWorstRoad() {
        // 展开态多路线行**永远不给**「最堵{路名}」：一行里已有名字/耗时/状态/堵多少四个字段，
        // 第五个字段既读不出来、又是最先被系统省略的尾段；路名只在单条路线时才有意义。
        // 与设备宽度无关，所以这里不量任何「一行能放几个字」。
        val wide = rt(
            "a", "一二三四五六七八", 2280, "严重拥堵", 21000, 12500,
            listOf(CongestedRoad("演武大桥", 6000))
        )
        val c = TrafficUtils.buildNotificationContent(0, listOf(specHaiXiang(), wide), "08:05")
        val rowLine = c.bigText.split("\n")[2]
        assertEquals("一二三四五六七八 38分 严重拥堵 12.5公里", rowLine)
        assertFalse("多路线行不给路名", rowLine.contains("最堵"))
        assertFalse("不许截成 …", rowLine.contains("…"))
        // 真实路名下的常见行同样只给四个固定字段
        val s4 = TrafficUtils.buildNotificationContent(
            0, listOf(specHaiXiang(), specChengGong(), specHuanDao()), "08:05"
        )
        assertEquals("环岛干道 38分 严重拥堵 12.5公里", s4.bigText.split("\n")[4])
        assertFalse("多路线行一律不给路名", s4.bigText.contains("最堵"))
    }

    @Test
    fun buildNotificationContent_rowLine_longName_keepsAllFields() {
        // 通知链对任何长度的路线名都只输出固定四字段：不截断名字、不砍耗时、也不追加路名。
        // 一行放不下时交给系统从右往左省略，纯函数不因名字变长而改变输出结构。
        val eight = rt(
            "a", "一二三四五六七八", 2280, "严重拥堵", 21000, 12500,
            listOf(CongestedRoad("沪昆高速上海段北侧辅道", 12500))
        )
        val lines = TrafficUtils.buildNotificationContent(0, listOf(specHaiXiang(), eight), "08:05")
            .bigText.split("\n")
        assertEquals("一二三四五六七八 38分 严重拥堵 12.5公里", lines[2])
        assertFalse("即便名字很长也不给路名", lines[2].contains("最堵"))
        assertFalse("也不主动截断名字", lines[2].contains("…"))
    }

    @Test
    fun buildNotificationContent_degraded_keepsRowContent() {
        // 降级不删任何内容：展开态的说明行照常给名字、耗时、状态、堵多少（只是没有路名）
        val jam = specChengGong().copy(degraded = true)
        val c = TrafficUtils.buildNotificationContent(0, listOf(specHaiXiang(), jam), "08:05")
        assertTrue("降级时说明行仍要自报名字和耗时", c.bigText.contains("成功大道 31分 拥堵 5.1公里"))
        assertFalse("多路线行不给路名（与降级无关）", c.bigText.contains("最堵"))
        assertEquals("降级不动折叠态", "顺畅  🟩🟩🟩🟩", c.contentText)
    }

    @Test
    fun buildNotificationContent_allFailed() {
        // 与 S6 同一场景，这里再钉一次「subText 恒空串」（槽位停用，NotificationHelper 不再 setSubText）
        val err = RouteTraffic(route = route("e", "走环线"), error = "获取失败")
        val c = TrafficUtils.buildNotificationContent(0, listOf(err), "08:05")
        assertEquals("⚪ 上班路况", c.title)
        assertEquals("subText 槽位已停用，恒空串", "", c.subText)
        assertEquals("路况没取到，点开重试", c.contentText)
        assertEquals("⚪ 路况没取到，点开重试", c.bigText)
    }

    @Test
    fun buildNotificationContent_sortsByDuration_soFastestIsFirst() {
        // 录入顺序：最慢的排第一；title 与展开态都按耗时升序（隐式推荐 = 第一条，无箭头标识）
        val slow = rt(
            "slow", "上班走五环", 3600, "严重拥堵", 20000, 12500,
            listOf(CongestedRoad("北五环", 12500))
        )
        val fast = rt("fast", "上班走环线", 2760, "缓行", 21200, 0)
        val c = TrafficUtils.buildNotificationContent(0, listOf(slow, fast), "08:05")
        assertEquals("上班 上班走环线 46分", c.title)
        val lines = c.bigText.split("\n")
        assertEquals(4, lines.size)
        assertEquals("上班走环线 46分 缓行 21.2公里", lines[0])
        assertEquals("上班走五环 60分 严重拥堵 12.5公里", lines[2])
    }

    @Test
    fun buildNotificationContent_truncatesAfterThreeRoutes() {
        val routes = (0 until 7).map {
            rt("r$it", "路线$it", 1800 + it * 60, "畅通", 20000, 0)
        }
        val c = TrafficUtils.buildNotificationContent(0, routes, "08:05")
        val lines = c.bigText.split("\n")
        // 3 条路线 × 2 行 + 1 行「另有 N 条更慢」（加 title 共 8 行，正好压住预算）
        assertEquals(7, lines.size)
        assertEquals("另有 4 条更慢", lines[6])
        assertEquals("路线2 32分 顺畅", lines[4])
        assertFalse(c.bigText.contains("路线3"))
    }

    @Test
    fun buildNotificationContent_homeDirection_label() {
        // 方向必须自己写出来：路线名是真路名（海翔大道），不能指望名字里带「上班/下班」
        val a = rt("a", "海翔大道", 1620, "畅通", 19300, 0)
        val c = TrafficUtils.buildNotificationContent(1, listOf(a), "18:30")
        assertEquals("下班 海翔大道 27分", c.title)
        assertEquals("subText 槽位已停用", "", c.subText)
        val err = RouteTraffic(route = route("e", "海翔大道"), error = "获取失败")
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

    // ------------------------------------------------------------------
    // statusShort / slowMeters / notifSingleLine（缓行与拥堵统一「状态 · 里程」，删「堵」字）
    // ------------------------------------------------------------------

    @Test
    fun statusShort_sixInputs() {
        // 六输入：畅通 / 缓行 / 拥堵(有路名) / 严重拥堵(有路名) / 拥堵(无路名) / 未知
        // 统一句式 {状态词} · [{路名}]{里程}；路名缺位退化为 {状态词} · {里程}
        val smooth = rt("a", "海翔大道", 1620, "畅通", 19300, 0)
        assertEquals("畅通不拼里程，只有状态词", "顺畅", TrafficUtils.statusShort(smooth))

        val pureSlow = rt("b", "缓行路", 1320, "缓行", 10000, 0)
        assertEquals("纯缓行走 slowMeters 拼里程（无路名）", "缓行 · 10公里", TrafficUtils.statusShort(pureSlow))

        val jam = specChengGong()
        assertEquals("拥堵带路名：路名紧贴里程前", "拥堵 · 仙岳路5.1公里", TrafficUtils.statusShort(jam))

        val severe = specHuanDao()
        assertEquals("严重拥堵带路名", "严重拥堵 · 演武大桥12.5公里", TrafficUtils.statusShort(severe))

        val jamNoRoad = rt("c", "成功大道", 1860, "拥堵", 17800, 5100) // 有拥堵里程但 congestedRoads 为空 -> 路名缺位
        assertEquals("拥堵无路名退化为 {状态} · {里程}", "拥堵 · 5.1公里", TrafficUtils.statusShort(jamNoRoad))

        val unknown = RouteTraffic(
            route = route("u", "海翔大道"),
            durationSec = 1620, distanceMeters = 0,
            segments = listOf(TrafficSegment("未知", 19300))
        )
        assertEquals("未知无里程", "未知", TrafficUtils.statusShort(unknown))
    }

    @Test
    fun slowMeters_boundaries() {
        // 只统计 status == 缓行 的段；拥堵 / 严重拥堵不计入（与 congestedMeters 正交）
        assertEquals("空分段 -> 0", 0, TrafficUtils.slowMeters(emptyList()))
        val allSlow = listOf(TrafficSegment("缓行", 500), TrafficSegment("缓行", 800))
        assertEquals("全缓行 -> 求和", 1300, TrafficUtils.slowMeters(allSlow))
        val onlyJam = listOf(TrafficSegment("拥堵", 3000), TrafficSegment("严重拥堵", 2000))
        assertEquals("只有拥堵/严重拥堵 -> 0（缓行里程不含它们）", 0, TrafficUtils.slowMeters(onlyJam))
        val mixed = listOf(TrafficSegment("畅通", 1000), TrafficSegment("缓行", 2200), TrafficSegment("拥堵", 500))
        assertEquals("混合：只累加缓行段", 2200, TrafficUtils.slowMeters(mixed))
    }

    @Test
    fun notifSingleLine_matchesStatusShort_whenNotClear() {
        // 不变量：非畅通时 notifSingleLine(rt) 必须 == statusShort(rt)（同源；消除「纯缓行误报全程没有堵点」）
        val cases = listOf(
            specChengGong(),
            specHuanDao(),
            rt("s", "缓行路", 1320, "缓行", 10000, 0),
            RouteTraffic(
                route = route("u", "海翔大道"),
                durationSec = 1620, distanceMeters = 0,
                segments = listOf(TrafficSegment("未知", 19300))
            )
        )
        for (r in cases) {
            assertEquals(
                "非畅通：notifSingleLine 必须与 statusShort 同源（${r.route.name}）",
                TrafficUtils.statusShort(r),
                TrafficUtils.notifSingleLine(r)
            )
        }
        // 畅通是唯一例外：notifSingleLine -> 全程没有堵点，但 statusShort -> 顺畅
        val smooth = specHaiXiang()
        assertEquals("顺畅", TrafficUtils.statusShort(smooth))
        assertEquals("全程没有堵点", TrafficUtils.notifSingleLine(smooth))
        assertNotEquals(TrafficUtils.statusShort(smooth), TrafficUtils.notifSingleLine(smooth))
    }

    @Test
    fun pureSlow_neverReportsAllClear() {
        // 纯缓行不能报「全程没有堵点」（缓行也是堵的一种），必须走 statusShort 出「缓行 · {里程}」
        val pureSlow = rt("a", "缓行路", 1320, "缓行", 10000, 0)
        val c = TrafficUtils.buildNotificationContent(0, listOf(pureSlow), "08:05")
        assertEquals("缓行 · 10公里  🟨🟨🟨🟨", c.contentText)
        assertFalse("纯缓行不得报全程没有堵点", c.bigText.contains("全程没有堵点"))
        assertEquals("缓行 · 10公里", c.bigText.split("\n")[0])
        assertTrue("纯缓行首行仍是状态词开头", c.bigText.split("\n")[0].startsWith("缓行"))
    }

    @Test
    fun statusLine_unchanged_keepsWorstRoad() {
        // statusLine 一个字都未改（只服务详情页）：有拥堵带「最堵{路名}」，无拥堵只有状态词
        val jam = rt(
            "a", "走环线", 2760, "拥堵", 21200, 3200,
            listOf(CongestedRoad("西直门北大街", 3000))
        )
        assertEquals("拥堵 · 堵3.2公里 · 最堵西直门北大街", TrafficUtils.statusLine(jam))
        val smooth = rt("b", "走环线", 2760, "畅通", 22000, 0)
        assertEquals("顺畅", TrafficUtils.statusLine(smooth))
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
        assertEquals("🟧", TrafficUtils.bandEmoji("拥堵"))
        assertEquals("🟥", TrafficUtils.bandEmoji("严重拥堵"))
        assertEquals("⬜", TrafficUtils.bandEmoji("未知"))
        // 高德四级配色：拥堵（橙）与严重拥堵（红）必须可区分，防止以后又被合并回一个字符
        assertNotEquals(TrafficUtils.bandEmoji("拥堵"), TrafficUtils.bandEmoji("严重拥堵"))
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
