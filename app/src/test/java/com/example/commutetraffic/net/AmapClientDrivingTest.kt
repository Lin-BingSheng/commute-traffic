package com.example.commutetraffic.net

import com.example.commutetraffic.BuildConfig
import com.example.commutetraffic.model.Route
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * AmapClient.driving 的「无 Key → mock」分支测试。
 * 仅在未配置高德 Key（mock 模式）下验证；若 local.properties 配了 Key 则自动跳过（不误判失败）。
 */
class AmapClientDrivingTest {

    @Test
    fun emptyKey_goesMock_notDegraded() {
        assumeTrue("仅在未配置高德 Key（mock 模式）下验证", BuildConfig.AMAP_WEB_KEY.isBlank())
        val route = Route("r1", "走环线", 0, "家", "公司")
        val rt = AmapClient.driving(route)
        assertNull(rt.error)
        assertFalse(rt.degraded)
        assertTrue("mock 应有正耗时: ${rt.durationSec}", rt.durationSec > 0)
        assertTrue(rt.segments.isNotEmpty())
    }
}
