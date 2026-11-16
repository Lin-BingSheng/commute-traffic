package com.example.commutetraffic.util

import com.example.commutetraffic.model.DIR_HOME
import com.example.commutetraffic.model.DIR_WORK
import com.example.commutetraffic.model.Route
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * RouteMirror 纯函数单元测试（JVM，不触达 Android / 资源）。
 *
 * **本函数没有 Node 镜像，这是刻意的**：它只做本地路线数据变换，不参与解析、推荐、通知文案，
 * 不产生跨端契约，所以 node-ref 下没有对应实现，也不需要 node 侧对拍。
 */
class RouteMirrorTest {

    private fun route(
        id: String = "r_work_1",
        name: String = "上班走环线",
        direction: Int = DIR_WORK,
        originText: String = "家",
        destText: String = "公司",
        originCoord: String = "116.10,39.10",
        destCoord: String = "116.20,39.20",
        waypointsText: String = "",
        waypointsCoord: String = ""
    ) = Route(
        id = id,
        name = name,
        direction = direction,
        originText = originText,
        destText = destText,
        originCoord = originCoord,
        destCoord = destCoord,
        waypointsText = waypointsText,
        waypointsCoord = waypointsCoord
    )

    // ------------------------------------------------------------------
    // reverse
    // ------------------------------------------------------------------

    @Test
    fun reverse_swapsOriginAndDest() {
        val out = RouteMirror.reverse(route(), "r_home_1", DIR_HOME)
        assertEquals("公司", out.originText)
        assertEquals("家", out.destText)
        assertEquals("116.20,39.20", out.originCoord)
        assertEquals("116.10,39.10", out.destCoord)
    }

    @Test
    fun reverse_reversesWaypoints() {
        val src = route(
            waypointsText = "A;B;C",
            waypointsCoord = "1,1;2,2;3,3"
        )
        val out = RouteMirror.reverse(src, "r_home_1", DIR_HOME)
        assertEquals("C;B;A", out.waypointsText)
        assertEquals("3,3;2,2;1,1", out.waypointsCoord)
    }

    @Test
    fun reverse_singleWaypointStaysAsIs() {
        val out = RouteMirror.reverse(
            route(waypointsText = "A", waypointsCoord = "1,1"), "r_home_1", DIR_HOME
        )
        assertEquals("A", out.waypointsText)
        assertEquals("1,1", out.waypointsCoord)
    }

    @Test
    fun reverse_withoutWaypoints_keepsEmpty() {
        val out = RouteMirror.reverse(route(), "r_home_1", DIR_HOME)
        assertEquals("", out.waypointsText)
        assertEquals("", out.waypointsCoord)
    }

    /**
     * 关键边界：两侧**都有值**但数量对不上 = 数据残缺（旧版本可能存过半截坐标串）。
     * 此时必须**丢弃全部途经点**，只反序起终点 —— 错位的坐标串会拼出非法 waypoints。
     *
     * 注意「只有文字、没有坐标」不算残缺：未配 Key 时保存的路线本来就没有坐标，
     * 那是正常状态，途经点文字要保留（见下面第二个用例）。
     */
    @Test
    fun reverse_waypointCountMismatch_dropsAllWaypoints() {
        val halfCoord = RouteMirror.reverse(
            route(waypointsText = "A;B;C", waypointsCoord = "1,1;2,2"), "r_home_1", DIR_HOME
        )
        assertEquals("", halfCoord.waypointsText)
        assertEquals("", halfCoord.waypointsCoord)

        // 只有文字、没有坐标：未配 Key 时保存的路线就是这样，属于正常状态 —— 途经点要保留
        val textOnly = RouteMirror.reverse(
            route(waypointsText = "A;B", waypointsCoord = ""), "r_home_2", DIR_HOME
        )
        assertEquals("B;A", textOnly.waypointsText)
        assertEquals("", textOnly.waypointsCoord)

        // 反向残缺（有坐标没文字）仍要丢弃：文字是途经点的语义，没有文字就无从展示
        val coordOnly = RouteMirror.reverse(
            route(waypointsText = "", waypointsCoord = "1,1;2,2"), "r_home_3", DIR_HOME
        )
        assertEquals("", coordOnly.waypointsText)
        assertEquals("", coordOnly.waypointsCoord)
    }

    @Test
    fun reverse_setsDirectionIdAndKeepsName() {
        val out = RouteMirror.reverse(route(name = "上班走五环"), "r_home_9", DIR_HOME)
        assertEquals(DIR_HOME, out.direction)
        assertEquals("r_home_9", out.id)
        assertEquals("上班走五环", out.name)
    }

    // ------------------------------------------------------------------
    // mirror
    // ------------------------------------------------------------------

    @Test
    fun mirror_skipsExistingByCoord() {
        val covered = route(
            id = "r_home_1", name = "上班走环线", direction = DIR_HOME,
            originText = "公司", destText = "家",
            originCoord = "116.20,39.20", destCoord = "116.10,39.10"
        )
        val missing = route(
            id = "r_work_2", name = "上班走四环",
            originCoord = "116.30,39.30", destCoord = "116.40,39.40"
        )
        val added = RouteMirror.mirror(listOf(route(), missing), listOf(covered), DIR_HOME) { "n" }
        assertEquals(1, added.size)
        assertEquals("上班走四环", added[0].name)
        assertEquals("116.40,39.40", added[0].originCoord)
        assertEquals("116.30,39.30", added[0].destCoord)
    }

    @Test
    fun mirror_allCovered_returnsEmpty() {
        val covered = route(
            id = "r_home_1", direction = DIR_HOME,
            originText = "公司", destText = "家",
            originCoord = "116.20,39.20", destCoord = "116.10,39.10"
        )
        val added = RouteMirror.mirror(listOf(route()), listOf(covered), DIR_HOME) { "n" }
        assertTrue(added.isEmpty())
    }

    @Test
    fun mirror_withoutCoords_fallsBackToText() {
        val src = route(originCoord = "", destCoord = "")
        val covered = route(
            id = "r_home_1", direction = DIR_HOME,
            originText = "公司", destText = "家",
            originCoord = "", destCoord = ""
        )
        val added = RouteMirror.mirror(listOf(src), listOf(covered), DIR_HOME) { "n" }
        assertTrue(added.isEmpty())

        // 文字不同（即使坐标都为空）就不算同一份，应生成
        val other = route(
            id = "r_work_2", originCoord = "", destCoord = "",
            originText = "望京", destText = "国贸"
        )
        assertEquals(1, RouteMirror.mirror(listOf(other), listOf(covered), DIR_HOME) { "n" }.size)
    }

    /** 同一批里两条源路线反向结果相同 -> 只保留一条（跳过的也已经进了判重集合）。 */
    @Test
    fun mirror_deduplicatesWithinBatch() {
        val a = route(id = "r_work_a", name = "上班走环线")
        val b = route(id = "r_work_b", name = "上班走环线-副本")
        var seq = 0
        val added = RouteMirror.mirror(listOf(a, b), emptyList(), DIR_HOME) { "r_1_${seq++}" }
        assertEquals(1, added.size)
        assertEquals(1, seq) // 被跳过的那条不消耗 id
        assertEquals(DIR_HOME, added[0].direction)
    }

    /** 判重只看坐标，不看名称：同事同名但坐标不同 -> 两条都会生成。 */
    @Test
    fun mirror_sameNameDifferentCoords_bothGenerated() {
        val a = route(id = "r_work_a", name = "路线1")
        val b = route(
            id = "r_work_b", name = "路线1",
            originCoord = "116.50,39.50", destCoord = "116.60,39.60"
        )
        var seq = 0
        val added = RouteMirror.mirror(listOf(a, b), emptyList(), DIR_HOME) { "n_${seq++}" }
        assertEquals(2, added.size)
        // 名称原样保留（不替换方向词、不加后缀），两条同名是允许的
        assertEquals("路线1", added[0].name)
        assertEquals("路线1", added[1].name)
    }

    // ------------------------------------------------------------------
    // 下班 -> 上班（mirrorHomeToWork 的对称用例；RouteMirror 本身方向无关）
    // ------------------------------------------------------------------

    /** 下班路线反向生成上班路线：起终点互换、途经点倒序、方向换成 DIR_WORK、名称原样保留。 */
    @Test
    fun mirror_homeToWork_swapsReversesAndKeepsName() {
        val home = route(
            id = "r_home_1", name = "下班走环线", direction = DIR_HOME,
            originText = "公司", destText = "家",
            originCoord = "116.20,39.20", destCoord = "116.10,39.10",
            waypointsText = "A;B", waypointsCoord = "2,2;1,1"
        )
        val added = RouteMirror.mirror(listOf(home), emptyList(), DIR_WORK) { "r_work_1" }
        assertEquals(1, added.size)
        val out = added[0]
        assertEquals(DIR_WORK, out.direction)
        assertEquals("r_work_1", out.id)
        assertEquals("下班走环线", out.name) // 不加后缀、不替换方向词
        assertEquals("家", out.originText)
        assertEquals("公司", out.destText)
        assertEquals("116.10,39.10", out.originCoord)
        assertEquals("116.20,39.20", out.destCoord)
        assertEquals("B;A", out.waypointsText)
        assertEquals("1,1;2,2", out.waypointsCoord)
    }

    /** 上班侧已存在的反向版本按坐标判重跳过，不覆盖用户改过的内容。 */
    @Test
    fun mirror_homeToWork_skipsExistingByCoord() {
        val home = route(
            id = "r_home_1", direction = DIR_HOME,
            originText = "公司", destText = "家",
            originCoord = "116.20,39.20", destCoord = "116.10,39.10"
        )
        val existingWork = route(
            id = "r_work_1", direction = DIR_WORK,
            originText = "家", destText = "公司",
            originCoord = "116.10,39.10", destCoord = "116.20,39.20"
        )
        assertTrue(RouteMirror.mirror(listOf(home), listOf(existingWork), DIR_WORK) { "n" }.isEmpty())
    }

    /** 同批多条下班路线生成的 id 必须唯一；被跳过的那条不消耗序号。 */
    @Test
    fun mirror_homeToWork_batchIdsUniqueAndSkippedIdNotConsumed() {
        // a: 家(116.10) → 公司(116.20)，其反向版本 = 公司(116.20) → 家(116.10)
        val a = route(id = "r_home_a", direction = DIR_HOME)
        // b 与 a 坐标完全相同 -> 本批判重也跳过
        val b = route(id = "r_home_b", direction = DIR_HOME, name = "副本")
        // 上班侧已存在 a 的反向版本（公司 → 家），判重键与 reverse(a) 一致
        val existingWork = route(
            id = "r_work_existing", direction = DIR_WORK,
            originText = "公司", destText = "家",
            originCoord = "116.20,39.20", destCoord = "116.10,39.10"
        )
        var seq = 0
        val added = RouteMirror.mirror(listOf(a, b), listOf(existingWork), DIR_WORK) { "r_1_${seq++}" }
        // a 的反向版本已被 existingWork 覆盖 -> 跳过；b 与 a 同坐标 -> 本批判重也跳过
        assertTrue(added.isEmpty())
        assertEquals(0, seq) // 两条都被跳过，不消耗 id

        // c 坐标不同 -> 两条都生成，验证同批 id 唯一
        val c = route(
            id = "r_home_c", direction = DIR_HOME,
            originCoord = "116.30,39.30", destCoord = "116.40,39.40"
        )
        var seq2 = 0
        val added2 = RouteMirror.mirror(listOf(a, c), emptyList(), DIR_WORK) { "r_2_${seq2++}" }
        assertEquals(2, added2.size)
        assertEquals("r_2_0", added2[0].id)
        assertEquals("r_2_1", added2[1].id)
    }
}
