package com.example.commutetraffic.util

import com.example.commutetraffic.model.Route
import com.example.commutetraffic.model.RouteTraffic
import com.example.commutetraffic.model.TrafficSegment
import com.example.commutetraffic.net.MockClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * TrafficUtils 纯函数单元测试（JVM，无需真机）。
 * 只测不触达 android 资源的方法（emoji/label/normalizeStatus/pickRecommended/buildNotificationText）。
 */
class TrafficUtilsTest {

    private fun route(id: String, name: String) =
        Route(id = id, name = name, direction = 0, originText = "家", destText = "公司")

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
    fun buildNotificationText_hasDataLinesAndRecommendation() {
        val a = MockClient.driving(route("r1", "走环线"), "2025-05-12", 8)
        val b = MockClient.driving(route("r2", "走地面"), "2025-05-12", 8)
        val text = TrafficUtils.buildNotificationText(0, listOf(a, b))
        val lines = text.split("\n")
        // 两条候选各一行（含「分·」）+ 末尾推荐行
        val dataLines = lines.filter { it.contains("分·") }
        assertEquals(2, dataLines.size)
        assertTrue("应含路线名", dataLines.any { it.contains("走环线") })
        assertTrue("应含推荐行", lines.any { it.startsWith("👉 推荐走") })
    }

    @Test
    fun buildNotificationText_errorLine_noRecommendation() {
        val err = RouteTraffic(route = route("r1", "走环线"), error = "获取失败")
        val text = TrafficUtils.buildNotificationText(0, listOf(err))
        assertTrue("应含失败行", text.contains("⚠️ 走环线：获取失败"))
        assertFalse("无可用路线时不应有推荐行", text.contains("👉"))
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
}
