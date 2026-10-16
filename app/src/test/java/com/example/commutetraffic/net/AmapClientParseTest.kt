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
 *
 * 关键：fixture 使用 **高德 v5 字段名**（road_name / step_distance / tmc_distance / tmc_status），
 * 并覆盖 tmcs 两层兜底（step.tmcs 与 step.cost.tmcs）。
 * 若有人把解析器字段名改回 v3（road / distance），这些断言会立刻失败 —— 即"字段名守卫"。
 */
class AmapClientParseTest {

    // v5 字段名 fixture；第 2 个 step 的 tmcs 故意挂在 step.cost.tmcs 之下（两层兜底）
    private val sampleV5 = """
        {
          "status": "1",
          "route": {
            "paths": [{
              "distance": "21000",
              "cost": { "duration": "1800" },
              "steps": [
                { "road_name": "东三环", "step_distance": "8000",
                  "tmcs": [ {"tmc_status":"畅通","tmc_distance":"5000"}, {"tmc_status":"拥堵","tmc_distance":"3000"} ] },
                { "road_name": "国贸桥", "step_distance": "4000",
                  "cost": { "tmcs": [ {"tmc_status":"缓行","tmc_distance":"4000"} ] } },
                { "road_name": "西大望路", "step_distance": "9000",
                  "tmcs": [ {"tmc_status":"严重拥堵","tmc_distance":"6000"} ] }
              ]
            }]
          }
        }
    """.trimIndent()

    @Test
    fun parseAmapV5_extractsAllFields_v5Names() {
        val route = Route("r1", "走环线", 0, "家", "公司")
        val rt = AmapClient.parseAmapV5(JSONObject(sampleV5), route)
        assertNull(rt.error)
        assertEquals(1800L, rt.durationSec.toLong())
        assertEquals(21000L, rt.distanceMeters.toLong())
        assertEquals(4, rt.segments.size) // 畅通 + 拥堵（东三环）+ 缓行（cost.tmcs 兜底）+ 严重拥堵（西大望路）
        assertTrue("应解析出东三环（v5 road_name）: ${rt.congestedRoads}", rt.congestedRoads.contains("东三环"))
        assertTrue("应解析出西大望路: ${rt.congestedRoads}", rt.congestedRoads.contains("西大望路"))
        assertFalse("国贸桥仅缓行，不应计入拥堵", rt.congestedRoads.contains("国贸桥"))
        assertEquals("严重拥堵", rt.worstStatus)
        assertFalse(rt.degraded)
        // 分段距离取自 tmc_distance（v5 字段名守卫）：若改回 v3 的 distance，这里会变 0
        assertEquals(3000L, rt.segments[1].distance.toLong())
        assertEquals(4000L, rt.segments[2].distance.toLong()) // 来自 step.cost.tmcs 兜底
        assertEquals(6000L, rt.segments[3].distance.toLong())
        // 拥堵里程求和：3000（东三环）+ 6000（西大望路）= 9000
        assertEquals(9000L, rt.congestedMeters.toLong())
    }

    @Test
    fun parseAmapV5_legacyV3Names_stillParsedByFallback() {
        // 防御式兼容：v5 字段名缺失时回退读 v3 的 road / distance，仍能解析
        val route = Route("r1", "走环线", 0, "家", "公司")
        val v3Json = """
            {"status":"1","route":{"paths":[{"distance":"21000","cost":{"duration":"1800"},
              "steps":[{"road":"东三环","tmcs":[{"tmc_status":"拥堵","distance":"3000"}]}]}]}}
        """.trimIndent()
        val rt = AmapClient.parseAmapV5(JSONObject(v3Json), route)
        assertEquals(1, rt.segments.size)
        assertEquals(3000L, rt.segments[0].distance.toLong())
        assertTrue(rt.congestedRoads.contains("东三环"))
        assertEquals(3000L, rt.congestedMeters.toLong())
    }

    @Test
    fun parseAmapV5_costTmcsFallback() {
        // tmcs 挂在 step.cost.tmcs 之下（Apifox v5 schema 写法）也能解析
        val route = Route("r1", "走环线", 0, "家", "公司")
        val json = """
            {"status":"1","route":{"paths":[{"distance":"10000","cost":{"duration":"600"},
              "steps":[{"road_name":"某快速路","cost":{"tmcs":[{"tmc_status":"拥堵","tmc_distance":"2000"}]}}]}]}}
        """.trimIndent()
        val rt = AmapClient.parseAmapV5(JSONObject(json), route)
        assertEquals(1, rt.segments.size)
        assertEquals(2000L, rt.segments[0].distance.toLong())
        assertEquals(2000L, rt.congestedMeters.toLong())
        assertTrue(rt.congestedRoads.contains("某快速路"))
    }

    @Test
    fun parseAmapV5_noPaths_returnsError() {
        val route = Route("r1", "走环线", 0, "家", "公司")
        val rt = AmapClient.parseAmapV5(JSONObject("{\"status\":\"1\",\"route\":{}}"), route)
        assertEquals("无可用路线", rt.error)
    }
}
