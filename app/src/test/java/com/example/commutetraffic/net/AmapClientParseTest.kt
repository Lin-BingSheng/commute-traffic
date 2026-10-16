package com.example.commutetraffic.net

import com.example.commutetraffic.model.Route
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * AmapClient.parseAmapV5 单元测试（JVM + 真实 org.json）。
 * 依赖 build.gradle.kts 里的 testImplementation("org.json:json:...") 覆盖 android.jar 的 org.json stub。
 */
class AmapClientParseTest {

    private val sampleJson = """
        {
          "status": "1",
          "route": {
            "paths": [{
              "distance": "21000",
              "cost": { "duration": "1800" },
              "steps": [
                { "road": "东三环", "tmcs": [ {"tmc_status":"畅通","distance":"5000"}, {"tmc_status":"拥堵","distance":"3000"} ] },
                { "road": "国贸桥", "tmcs": [ {"tmc_status":"缓行","distance":"4000"} ] },
                { "road": "西大望路", "tmcs": [ {"status":"严重拥堵","distance":"6000"} ] }
              ]
            }]
          }
        }
    """.trimIndent()

    @Test
    fun parseAmapV5_extractsAllFields() {
        val route = Route("r1", "走环线", 0, "家", "公司")
        val rt = AmapClient.parseAmapV5(JSONObject(sampleJson), route)
        assertNull(rt.error)
        assertEquals(1800L, rt.durationSec.toLong())
        assertEquals(21000L, rt.distanceMeters.toLong())
        assertTrue(rt.segments.isNotEmpty())
        assertTrue("拥堵路段应含东三环: ${rt.congestedRoads}", rt.congestedRoads.contains("东三环"))
        assertTrue("拥堵路段应含西大望路: ${rt.congestedRoads}", rt.congestedRoads.contains("西大望路"))
        assertEquals("严重拥堵", rt.worstStatus)
        assertFalse(rt.degraded)
    }

    @Test
    fun parseAmapV5_noPaths_returnsError() {
        val route = Route("r1", "走环线", 0, "家", "公司")
        val rt = AmapClient.parseAmapV5(JSONObject("{\"status\":\"1\",\"route\":{}}"), route)
        assertEquals("无可用路线", rt.error)
    }
}
