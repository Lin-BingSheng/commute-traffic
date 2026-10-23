package com.example.commutetraffic.net

import com.example.commutetraffic.model.Route
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * AmapClient.driving 的「未配 Key → mock」分支测试（纯 Key 驱动，不依赖 Context）。
 *
 * 约定（本次修复的缺陷）：未配 Key 走 mock 时 **degraded 必须为 true** —— 数据是假的，
 * 必须让 UI/通知能带上「当前为模拟数据」提示，不能再像旧实现那样静默返回 degraded=false。
 *
 * 真实网络分支不在 JVM 单测范围内（无 mock server），由 node-ref 侧的真实响应样例交叉验证。
 */
class AmapClientDrivingTest {

    private fun route() = Route("r1", "走环线", 0, "家", "公司")

    @Test
    fun emptyKey_goesMock_andMarkedDegraded() {
        val rt = AmapClient.driving(route(), "")
        assertNull(rt.error)
        assertTrue("未配 Key 走 mock 时必须置 degraded=true", rt.degraded)
        assertTrue("mock 应有正耗时: ${rt.durationSec}", rt.durationSec > 0)
        assertTrue("mock 应有分段", rt.segments.isNotEmpty())
    }

    @Test
    fun blankKey_alsoGoesMock_andMarkedDegraded() {
        val rt = AmapClient.driving(route(), "   ")
        assertTrue("全空白 Key 等同未配置，必须置 degraded=true", rt.degraded)
        assertTrue(rt.durationSec > 0)
    }
}
