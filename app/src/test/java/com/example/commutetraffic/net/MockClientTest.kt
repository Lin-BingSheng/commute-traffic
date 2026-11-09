package com.example.commutetraffic.net

import com.example.commutetraffic.model.Route
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * MockClient 纯逻辑单元测试（JVM，无需真机/模拟器）。
 * 与 node-ref/test.js 的断言同源，覆盖 PRD「Mock 数据验收标准」：
 * 三态可区分 / 耗时 20–60 / 稳定可复现 / 字段完整 / degraded=false。
 */
class MockClientTest {

    private fun route(id: String, name: String = "路线$id") =
        Route(id = id, name = name, direction = 0, originText = "家", destText = "公司")

    @Test
    fun fnv1a32_emptyString_isOffsetBasis() {
        // 空串的 FNV-1a32 = offset basis 0x811C9DC5 = 2166136261
        assertEquals(2166136261L, MockClient.fnv1a32("").toLong())
    }

    @Test
    fun deterministic_sameInputsSameOutput() {
        val r = route("r1")
        val a = MockClient.driving(r, "2025-05-12", 8)
        val b = MockClient.driving(r, "2025-05-12", 8)
        assertEquals(a, b) // data class 全字段相等
    }

    @Test
    fun differentInputs_differentSeed() {
        val s1 = MockClient.fnv1a32("r1|2025-05-12|8").toLong()
        val s2 = MockClient.fnv1a32("r2|2025-05-12|8").toLong()
        assertNotEquals(s1, s2)
    }

    @Test
    fun fieldsComplete_notDegraded() {
        val rt = MockClient.driving(route("r1"), "2025-05-12", 8)
        assertNull(rt.error)
        assertFalse(rt.degraded)
        assertTrue("segments 不应为空", rt.segments.isNotEmpty())
        assertTrue("worstStatus 不应为空", rt.worstStatus.isNotEmpty())
        assertTrue("距离应在 14–28km: ${rt.distanceMeters}", rt.distanceMeters in 14000..28000)
    }

    @Test
    fun congestedMeters_equalsSumOfJamSegments() {
        // congestedMeters 由 segments 派生：拥堵/严重拥堵段距离之和（替代已删除的 extraMin）
        val rt = MockClient.driving(route("r1"), "2025-05-12", 8)
        val expected = rt.segments
            .filter { it.status == "拥堵" || it.status == "严重拥堵" }
            .sumOf { it.distance }
        assertEquals(expected.toLong(), rt.congestedMeters.toLong())
        assertTrue("拥堵里程不应为负", rt.congestedMeters >= 0)
    }

    @Test
    fun durationWithin20to60_acrossGrid() {
        for (i in 1..20) {
            for (h in 0..23) {
                val rt = MockClient.driving(route("r$i"), "2025-05-12", h)
                assertTrue("durationMin=${rt.durationMin} id=r$i hour=$h", rt.durationMin in 20..60)
                assertEquals(rt.durationMin * 60L, rt.durationSec.toLong())
            }
        }
    }

    @Test
    fun threeStatesDistinguishable_greenAndRedBothAppear() {
        // 跨 20 条路线 × 24 小时，结果应同时出现「畅通」与「拥堵」（PRD：>=2 种且可区分）
        val all = (1..20).flatMap { i -> (0..23).map { h -> MockClient.driving(route("r$i"), "2025-05-12", h).worstStatus } }.toSet()
        assertTrue("应出现畅通，实际=$all", all.contains("畅通"))
        assertTrue("应出现拥堵，实际=$all", all.contains("拥堵"))
        assertTrue("应至少两种状态，实际=$all", all.size >= 2)
    }

    @Test
    fun worstStatus_equalsFirstSegment() {
        // 契约：第 0 段取整体状态，worstStatus 与整体一致
        val rt = MockClient.driving(route("r1"), "2025-05-12", 8)
        assertEquals(rt.segments[0].status, rt.worstStatus)
    }

    @Test
    fun polylineSegments_onePerSegment_withValidPoints() {
        // 未配 Key 时地图页也要有线可画：每个 traffic 分段配一条 3 点折线，状态与分段一致
        val rt = MockClient.driving(route("r1"), "2025-05-12", 8)
        assertEquals(rt.segments.size, rt.polylineSegments.size)
        assertEquals(rt.segments.map { it.status }, rt.polylineSegments.map { it.status })
        for (seg in rt.polylineSegments) {
            assertEquals(3, seg.points.size)
            for (p in seg.points) {
                assertTrue("mock 折线点必须是合法 lon,lat: $p", AmapClient.isLonLat(p))
            }
        }
    }
}
