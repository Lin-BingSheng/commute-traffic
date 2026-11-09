package com.example.commutetraffic.util

import com.example.commutetraffic.model.DIR_WORK
import com.example.commutetraffic.model.Route
import com.example.commutetraffic.model.RoutePoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [RoutePointCodec] 的 JVM 单测。
 *
 * 这一层是「地图编辑态」与「扁平存储格式」之间唯一的转换点，错一个顺序就会出现
 * 「文字和坐标不是同一个地点」的路线 —— 到点查路况时才会暴露，所以必须单测。
 *
 * 重点覆盖两条兼容约定：
 * 1. 有坐标的三途经点路线，`decode -> encode` 必须**逐字**还原；
 * 2. 未配 Key 保存的老路线（没有坐标）也要能 round-trip（点在、坐标空）；
 * 3. `waypointsCoord` 只能「与文字等长」或「空串」，绝不能出现半截。
 */
class RoutePointCodecTest {

    private fun route(
        originText: String = "家",
        destText: String = "公司",
        originCoord: String = "",
        destCoord: String = "",
        waypointsText: String = "",
        waypointsCoord: String = ""
    ) = Route(
        id = "r1",
        name = "走环线",
        direction = DIR_WORK,
        originText = originText,
        destText = destText,
        originCoord = originCoord,
        destCoord = destCoord,
        waypointsText = waypointsText,
        waypointsCoord = waypointsCoord
    )

    @Test
    fun decodeThenEncode_threeWaypointsWithCoords_roundTripsExactly() {
        val src = route(
            originCoord = "116.400000,39.900000",
            destCoord = "116.500000,40.000000",
            waypointsText = "A;B;C",
            waypointsCoord = "116.41,39.91;116.42,39.92;116.43,39.93"
        )

        val points = RoutePointCodec.decode(src)
        assertEquals(5, points.size) // 起点 + 3 途经 + 终点
        assertEquals("家", points.first().name)
        assertEquals("公司", points.last().name)
        assertEquals(listOf("A", "B", "C"), points.subList(1, 4).map { it.name })
        assertEquals(
            listOf("116.41,39.91", "116.42,39.92", "116.43,39.93"),
            points.subList(1, 4).map { it.location }
        )

        val out = RoutePointCodec.encode(src, points, src.name)
        assertEquals(src.originText, out?.originText)
        assertEquals(src.destText, out?.destText)
        assertEquals(src.originCoord, out?.originCoord)
        assertEquals(src.destCoord, out?.destCoord)
        assertEquals(src.waypointsText, out?.waypointsText)
        assertEquals(src.waypointsCoord, out?.waypointsCoord)
        assertEquals(src.id, out?.id)
        assertEquals(src.direction, out?.direction)
    }

    @Test
    fun decodeThenEncode_noKeyRouteWithoutCoords_roundTripsExactly() {
        // 未配 Key 时保存的老数据：只有文字，没有任何坐标
        val src = route(waypointsText = "A;B;C")

        val points = RoutePointCodec.decode(src)
        assertEquals(5, points.size)
        assertTrue(points.all { it.location.isEmpty() })

        val out = RoutePointCodec.encode(src, points, src.name)
        assertEquals("家", out?.originText)
        assertEquals("公司", out?.destText)
        assertEquals("", out?.originCoord)
        assertEquals("", out?.destCoord)
        assertEquals("A;B;C", out?.waypointsText)
        assertEquals("", out?.waypointsCoord)
    }

    @Test
    fun encode_partialWaypointCoords_keepsWaypointsCoordEmpty() {
        // 老数据可能出现「3 个途经点文字、只有 1 个坐标」的半截情况：
        // decode 按位置对齐（缺的按无坐标），encode 必须整串留空，而不是补空串凑长度。
        val src = route(
            originCoord = "116.400000,39.900000",
            destCoord = "116.500000,40.000000",
            waypointsText = "A;B;C",
            waypointsCoord = "116.41,39.91"
        )

        val points = RoutePointCodec.decode(src)
        val out = RoutePointCodec.encode(src, points, src.name)
        assertEquals("A;B;C", out?.waypointsText)
        assertEquals("", out?.waypointsCoord)
        // 起点 / 终点的坐标仍然保留（它们是独立字段，不受途经点「全有或全无」影响）
        assertEquals("116.400000,39.900000", out?.originCoord)
        assertEquals("116.500000,40.000000", out?.destCoord)
    }

    @Test
    fun encode_lessThanTwoPoints_returnsNull() {
        val base = route()
        assertNull(RoutePointCodec.encode(base, emptyList(), "x"))
        assertNull(RoutePointCodec.encode(base, listOf(RoutePoint("家", "116.4,39.9")), "x"))
        // 两个「空行」过滤后仍是 0 个点
        assertNull(
            RoutePointCodec.encode(
                base,
                listOf(RoutePoint("", ""), RoutePoint("", "")),
                "x"
            )
        )
    }

    @Test
    fun encode_dropsBlankRowsBeforeValidating() {
        // 用户在终点前点「＋」留下一个空行后直接保存：空行不应变成 waypointsText 里的空段
        val base = route()
        val points = listOf(
            RoutePoint("家", "116.4,39.9"),
            RoutePoint("", ""),
            RoutePoint("公司", "116.5,40.0")
        )
        val out = RoutePointCodec.encode(base, points, "走环线")
        assertEquals("家", out?.originText)
        assertEquals("公司", out?.destText)
        assertEquals("", out?.waypointsText)
        assertEquals("", out?.waypointsCoord)
    }

    @Test
    fun decode_invalidCoord_becomesEmpty() {
        val src = route(
            originCoord = "[]",
            destCoord = "116.5,40.0",
            waypointsText = "A",
            waypointsCoord = "bad"
        )
        val points = RoutePointCodec.decode(src)
        assertEquals("", points.first().location)
        assertEquals("", points[1].location)
        assertEquals("116.5,40.0", points.last().location)
    }
}
