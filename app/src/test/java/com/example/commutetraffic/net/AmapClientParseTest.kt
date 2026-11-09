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
 * 且 `tmcs` 只挂在 `step.tmcs`（与 cost 同级）—— 已用真实响应确证（node-ref/sample/amap_v5_real.json：
 * 18 个 step 的 `tmcs` 全部在 step 下，`step.cost` 内只有 duration/tolls/toll_distance/toll_road/traffic_lights）。
 * 若有人把解析器字段名改回 v3（road / distance），或把 tmcs 改读 step.cost.tmcs，这些断言会立刻失败。
 */
class AmapClientParseTest {

    // v5 字段名 fixture；所有 step 的 tmcs 均在 step 下（与真实响应一致）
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
                  "tmcs": [ {"tmc_status":"缓行","tmc_distance":"4000"} ] },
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
        assertEquals(4, rt.segments.size) // 畅通 + 拥堵（东三环）+ 缓行（国贸桥）+ 严重拥堵（西大望路）
        assertTrue(
            "应解析出东三环（v5 road_name）: ${rt.congestedRoads}",
            rt.congestedRoads.any { it.name == "东三环" }
        )
        assertTrue("应解析出西大望路: ${rt.congestedRoads}", rt.congestedRoads.any { it.name == "西大望路" })
        assertFalse("国贸桥仅缓行，不应计入拥堵", rt.congestedRoads.any { it.name == "国贸桥" })
        // 拥堵路段的米数（CongestedRoad.meters）
        assertEquals(3000L, rt.congestedRoads.first { it.name == "东三环" }.meters.toLong())
        assertEquals(6000L, rt.congestedRoads.first { it.name == "西大望路" }.meters.toLong())
        assertEquals("严重拥堵", rt.worstStatus)
        assertFalse(rt.degraded)
        // 分段距离取自 tmc_distance（v5 字段名守卫）：若改回 v3 的 distance，这里会变 0
        assertEquals(3000L, rt.segments[1].distance.toLong())
        assertEquals(4000L, rt.segments[2].distance.toLong())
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
        assertTrue(rt.congestedRoads.any { it.name == "东三环" })
        assertEquals(3000L, rt.congestedMeters.toLong())
    }

    @Test
    fun parseAmapV5_sameRoadMultipleTmcs_accumulatesMeters() {
        // 同一路名的多个 tmc 分段必须**累加米数**（不是"见过就丢"），且保持首次出现顺序
        val route = Route("r1", "走环线", 0, "家", "公司")
        val json = """
            {"status":"1","route":{"paths":[{"distance":"12000","cost":{"duration":"1200"},
              "steps":[
                {"road_name":"东三环","tmcs":[
                  {"tmc_status":"拥堵","tmc_distance":"1000"},
                  {"tmc_status":"缓行","tmc_distance":"500"},
                  {"tmc_status":"严重拥堵","tmc_distance":"2000"}]},
                {"road_name":"四惠桥","tmcs":[{"tmc_status":"拥堵","tmc_distance":"3000"}]},
                {"road_name":"东三环","tmcs":[{"tmc_status":"拥堵","tmc_distance":"4000"}]}
              ]}]}}
        """.trimIndent()
        val rt = AmapClient.parseAmapV5(JSONObject(json), route)
        // 顺序 = 首次出现顺序；东三环 = 1000+2000+4000 = 7000
        assertEquals(listOf("东三环", "四惠桥"), rt.congestedRoads.map { it.name })
        assertEquals(7000L, rt.congestedRoads[0].meters.toLong())
        assertEquals(3000L, rt.congestedRoads[1].meters.toLong())
        // 累加结果与 congestedMeters（按分段求和）一致
        assertEquals(rt.congestedMeters.toLong(), rt.congestedRoads.sumOf { it.meters }.toLong())
    }

    @Test
    fun parseAmapV5_costTmcsIsNotRead_afterConvergence() {
        // tmcs 只认 step.tmcs（真实响应已确证单一层级）。
        // 历史上兼容第三方 Apifox schema 的 step.cost.tmcs 兜底已删除 -> 这种输入应解析出 0 段。
        val route = Route("r1", "走环线", 0, "家", "公司")
        val json = """
            {"status":"1","route":{"paths":[{"distance":"10000","cost":{"duration":"600"},
              "steps":[{"road_name":"某快速路","cost":{"tmcs":[{"tmc_status":"拥堵","tmc_distance":"2000"}]}}]}]}}
        """.trimIndent()
        val rt = AmapClient.parseAmapV5(JSONObject(json), route)
        assertEquals("step.cost.tmcs 不应再被读取", 0, rt.segments.size)
        assertEquals(0L, rt.congestedMeters.toLong())
        assertTrue(rt.congestedRoads.isEmpty())
        // 但时长/距离仍能解析出来（它们来自 path/cost，与 tmcs 层级无关）
        assertEquals(600L, rt.durationSec.toLong())
        assertEquals(10000L, rt.distanceMeters.toLong())
    }

    @Test
    fun parseAmapV5_realStepShape_parsed() {
        // 真实响应的 step 形状：instruction / orientation / step_distance / cost / tmcs
        // （取自 node-ref/sample/amap_v5_real.json 的第 1 个 step，含「未知」状态）
        val route = Route("r1", "望京→天安门", 0, "望京", "天安门")
        val json = """
            {"status":"1","info":"OK","infocode":"10000","count":"1","route":{"paths":[{
              "distance":"19595",
              "restriction":"0",
              "cost":{"duration":"4833","tolls":"0","toll_distance":"0","traffic_lights":"16"},
              "steps":[{
                "instruction":"向西北行驶39米左转",
                "orientation":"西北",
                "step_distance":"39",
                "cost":{"duration":"10","tolls":"0","toll_distance":"0","toll_road":[],"traffic_lights":"1"},
                "tmcs":[{"tmc_status":"未知","tmc_distance":"39","tmc_polyline":"116.47,39.99;116.46,39.99"}]
              }]
            }]}}
        """.trimIndent()
        val rt = AmapClient.parseAmapV5(JSONObject(json), route)
        assertNull(rt.error)
        assertEquals(4833L, rt.durationSec.toLong())
        assertEquals(19595L, rt.distanceMeters.toLong())
        assertEquals(1, rt.segments.size)
        assertEquals("未知", rt.segments[0].status)
        assertEquals(39L, rt.segments[0].distance.toLong())
        assertEquals(0L, rt.congestedMeters.toLong())
    }

    @Test
    fun parseAmapV5_polylineSegments_prefersTmcPolyline_thenFallsBackToStep() {
        // 折线优先按 tmc 粒度（实测真实响应里 tmc_polyline 与 tmc_status 成对返回，
        // 路况段与坐标天然一一对应，不需要按距离插值）：
        // - 每个 tmc 一条 PolylineSegment，状态就是它自己的 tmc_status；
        // - 某 step 的 tmc 全都缺 tmc_polyline 时，退回 step.polyline + 该 step 最堵状态；
        // - 两者都没有 -> 丢弃。
        val route = Route("r1", "走环线", 0, "家", "公司")
        val json = """
            {"status":"1","route":{"paths":[{"distance":"5000","cost":{"duration":"600"},
              "steps":[
                {"road_name":"A","polyline":"116.10,39.10;116.19,39.19",
                  "tmcs":[
                    {"tmc_status":"畅通","tmc_distance":"100","tmc_polyline":"116.100,39.100;116.101,39.101"},
                    {"tmc_status":"严重拥堵","tmc_distance":"200","tmc_polyline":"116.101,39.101;116.102,39.102"},
                    {"tmc_status":"拥堵","tmc_distance":"100","tmc_polyline":"116.102,39.102;116.103,39.103"}]},
                {"road_name":"B","polyline":"116.12,39.12;116.13,39.13",
                  "tmcs":[{"tmc_status":"缓行","tmc_distance":"100"},{"tmc_status":"拥堵","tmc_distance":"100"}]},
                {"road_name":"C","tmcs":[]}
              ]}]}}
        """.trimIndent()
        val rt = AmapClient.parseAmapV5(JSONObject(json), route)

        // A 出 3 段（tmc 粒度，各按自己的状态）+ B 出 1 段（step 兜底）
        assertEquals(4, rt.polylineSegments.size)
        assertEquals("畅通", rt.polylineSegments[0].status)
        assertEquals(listOf("116.100,39.100", "116.101,39.101"), rt.polylineSegments[0].points)
        assertEquals("严重拥堵", rt.polylineSegments[1].status)
        assertEquals("拥堵", rt.polylineSegments[2].status)
        // B 的 tmc 都没有 tmc_polyline -> 回退 step.polyline，状态取该 step 最堵（拥堵 > 缓行）
        assertEquals("拥堵", rt.polylineSegments[3].status)
        assertEquals(listOf("116.12,39.12", "116.13,39.13"), rt.polylineSegments[3].points)

        // tmc 统计不受折线粒度影响：A 3 段 + B 2 段 = 5 段
        assertEquals(5, rt.segments.size)
    }

    @Test
    fun parseAmapV5_noPaths_returnsError() {
        val route = Route("r1", "走环线", 0, "家", "公司")
        val rt = AmapClient.parseAmapV5(JSONObject("{\"status\":\"1\",\"route\":{}}"), route)
        assertEquals("无可用路线", rt.error)
    }
}
