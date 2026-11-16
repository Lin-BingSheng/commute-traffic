package com.example.commutetraffic.util

import com.example.commutetraffic.model.DIR_HOME
import com.example.commutetraffic.model.DIR_WORK
import com.example.commutetraffic.model.RoutePoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * PlacePrefsCodec 纯函数单测（JVM，不触达 Android / Context）。
 *
 * 覆盖：空串 / 坏 JSON 宽容降级、8 条上限、按 location 去重且最新在前、
 * 无坐标点不沉淀、默认起终点 round-trip、反推只换序不落盘（不改原 map）。
 */
class PlacePrefsCodecTest {

    private fun place(name: String, loc: String, addr: String = "addr-$name") =
        RoutePoint(name, loc, addr)

    // ------------------------------------------------------------------
    // 常用地点
    // ------------------------------------------------------------------

    @Test
    fun decodeFav_emptyAndBadJson_returnEmpty() {
        assertTrue(PlacePrefsCodec.decodeFav("").isEmpty())
        assertTrue(PlacePrefsCodec.decodeFav("   ").isEmpty())
        assertTrue(PlacePrefsCodec.decodeFav("{not json").isEmpty())
        assertTrue(PlacePrefsCodec.decodeFav("[1,2,3]").isEmpty()) // 非对象项被跳过
    }

    @Test
    fun fav_roundTrip_keepsNameLocationAddress() {
        val list = listOf(
            place("家", "116.10,39.10", "朝阳区xx小区"),
            place("公司", "116.20,39.20", "海淀区yy大厦")
        )
        val decoded = PlacePrefsCodec.decodeFav(PlacePrefsCodec.encodeFav(list))
        assertEquals(2, decoded.size)
        assertEquals("家", decoded[0].name)
        assertEquals("116.10,39.10", decoded[0].location)
        assertEquals("朝阳区xx小区", decoded[0].address)
        assertEquals("公司", decoded[1].name)
        assertEquals("海淀区yy大厦", decoded[1].address)
    }

    @Test
    fun pushFav_dedupByLocation_newestFirst() {
        val a = place("A", "1.0,1.0")
        val b = place("B", "2.0,2.0")
        val aRenamed = place("A renamed", "1.0,1.0", "新地址")
        val out = PlacePrefsCodec.pushFav(PlacePrefsCodec.pushFav(listOf(a), b), aRenamed)
        assertEquals(2, out.size)
        assertEquals("A renamed", out[0].name) // 同 location 的新点排最前并覆盖旧项
        assertEquals("新地址", out[0].address)
        assertEquals("B", out[1].name)
    }

    @Test
    fun pushFav_cap8_dropsOldest() {
        var list = emptyList<RoutePoint>()
        for (i in 0 until 10) {
            list = PlacePrefsCodec.pushFav(list, place("P$i", "${i + 1}.0,${i + 1}.0"))
        }
        assertEquals(PlacePrefsCodec.MAX_FAV, list.size)
        assertEquals("P9", list[0].name) // 最新
        assertEquals("P2", list[7].name) // 最旧的被挤掉后剩下第 2 个
    }

    @Test
    fun pushFav_ignoresPointWithoutValidCoord() {
        val textOnly = place("纯文字", "")
        val badCoord = place("坏坐标", "abc")
        assertEquals(emptyList<RoutePoint>(), PlacePrefsCodec.pushFav(emptyList(), textOnly))
        assertEquals(emptyList<RoutePoint>(), PlacePrefsCodec.pushFav(emptyList(), badCoord))
        // 已有列表不被无坐标点改变
        val existing = listOf(place("家", "1.0,1.0"))
        assertEquals(existing, PlacePrefsCodec.pushFav(existing, textOnly))
    }

    // ------------------------------------------------------------------
    // 默认起终点
    // ------------------------------------------------------------------

    @Test
    fun defaults_roundTrip_bothDirections() {
        val work = DefaultEndpoints(place("家", "1.0,1.0", "家地址"), place("公司", "2.0,2.0", "公司地址"))
        val home = DefaultEndpoints(place("公司", "2.0,2.0", "公司地址"), place("家", "1.0,1.0", "家地址"))
        val decoded = PlacePrefsCodec.decodeDefaults(
            PlacePrefsCodec.encodeDefaults(mapOf(DIR_WORK to work, DIR_HOME to home))
        )
        assertEquals(2, decoded.size)
        assertEquals("家", decoded[DIR_WORK]!!.origin.name)
        assertEquals("公司地址", decoded[DIR_WORK]!!.dest.address)
        assertEquals("公司", decoded[DIR_HOME]!!.origin.name)
        assertEquals("家地址", decoded[DIR_HOME]!!.dest.address)
    }

    @Test
    fun defaults_nullDirectionDecodesToAbsent() {
        val work = DefaultEndpoints(place("家", "1.0,1.0"), place("公司", "2.0,2.0"))
        val decoded = PlacePrefsCodec.decodeDefaults(PlacePrefsCodec.encodeDefaults(mapOf(DIR_WORK to work)))
        assertEquals(1, decoded.size)
        assertNull(decoded[DIR_HOME])
    }

    @Test
    fun defaults_emptyAndBadJson_returnEmpty() {
        assertTrue(PlacePrefsCodec.decodeDefaults("").isEmpty())
        assertTrue(PlacePrefsCodec.decodeDefaults("garbage").isEmpty())
    }

    @Test
    fun deriveOpposite_swapsEndpointsWithoutMutatingSource() {
        val work = DefaultEndpoints(place("家", "1.0,1.0"), place("公司", "2.0,2.0"))
        val defaults = mapOf(DIR_WORK to work)
        val home = PlacePrefsCodec.deriveOpposite(defaults, DIR_HOME)
        assertEquals("公司", home!!.origin.name)
        assertEquals("家", home.dest.name)
        // 反推只产生新对象，不写回 map（不落盘）
        assertEquals(1, defaults.size)
        assertEquals("家", defaults[DIR_WORK]!!.origin.name)
        assertNull(PlacePrefsCodec.deriveOpposite(defaults, DIR_WORK))
    }
}
