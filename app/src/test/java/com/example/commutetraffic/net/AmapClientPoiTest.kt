package com.example.commutetraffic.net

import com.example.commutetraffic.model.PoiItem
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * AmapClient 的 POI 相关纯函数单测（JVM + 真实 org.json，不发任何网络请求）。
 *
 * 覆盖 `parsePoiSearch` / `poiSubtitle` / `cleanAmapText` / `isLonLat` / `staticMapUrl`，
 * 与 `node-ref/test.js` 的 POI 断言、`node-ref/sample/amap_poi_zhongguancun.json` 的 fixture
 * 保持同一套输入输出（两侧逐字镜像，见 node-ref/contract.md §12）。
 *
 * fixture 说明：按高德 `v3/place/text` 官方字段构造（id/name/type/address/location/cityname/adname），
 * 其中「空值字段返回 `[]`」是高德的实际行为（`"address":"[]"`），也是 [AmapClient.cleanAmapText]
 * 存在的原因 —— 若有人删掉清洗逻辑，`parsePoiSearch_emptyFieldsAreNormalized` 会立刻失败。
 */
class AmapClientPoiTest {

    /** 中关村：高德 v3/place/text 真实字段形状（`address` 为空时高德返回 []） */
    private val zhongguancun = """
        {
          "status": "1",
          "count": "2",
          "info": "OK",
          "infocode": "10000",
          "suggestion": { "keywords": [], "cities": [] },
          "pois": [
            {
              "id": "B000A83V1D",
              "name": "中关村",
              "type": "地名地址信息;热点地名;热点地名",
              "typecode": "190700",
              "address": "[]",
              "location": "116.321669,39.985266",
              "tel": "[]",
              "pname": "北京市",
              "cityname": "北京市",
              "adname": "海淀区"
            },
            {
              "id": "B000A83V1E",
              "name": "中关村大街",
              "type": "地名地址信息;普通地名;城市道路",
              "typecode": "190300",
              "address": "中关村大街",
              "location": "116.316889,39.983631",
              "pname": "北京市",
              "cityname": "北京市",
              "adname": "海淀区"
            }
          ]
        }
    """.trimIndent()

    @Test
    fun parsePoiSearch_realShape_parsesAllFields() {
        val list = AmapClient.parsePoiSearch(JSONObject(zhongguancun))
        assertEquals(2, list.size)

        val first = list[0]
        assertEquals("中关村", first.name)
        // 关键断言：北京海淀，不是宁夏中卫（这就是换掉 geocode/geo 的原因）
        assertEquals("116.321669,39.985266", first.location)
        assertEquals("北京市", first.cityName)
        assertEquals("海淀区", first.district)
        assertEquals("地名地址信息;热点地名;热点地名", first.type)
        assertEquals("地址为空时高德回 []，必须归一为空串", "", first.address)

        assertEquals("中关村大街", list[1].name)
        assertEquals("中关村大街", list[1].address)
    }

    @Test
    fun parsePoiSearch_statusNotOne_returnsEmpty() {
        // QPS 超限的真实返回形状：status=0 + infocode=10021
        val qps = """
            {"status":"0","info":"CUQPS_HAS_EXCEEDED_THE_LIMIT","infocode":"10021"}
        """.trimIndent()
        assertTrue(AmapClient.parsePoiSearch(JSONObject(qps)).isEmpty())

        // 其它失败（Key 无效）
        val badKey = """
            {"status":"0","info":"INVALID_USER_KEY","infocode":"10001"}
        """.trimIndent()
        assertTrue(AmapClient.parsePoiSearch(JSONObject(badKey)).isEmpty())
    }

    @Test
    fun parsePoiSearch_emptyResult_returnsEmpty() {
        // 高德无结果：status 仍为 "1"，pois 为空数组
        val empty = """{"status":"1","count":"0","info":"OK","infocode":"10000","pois":[]}"""
        assertTrue(AmapClient.parsePoiSearch(JSONObject(empty)).isEmpty())

        // 防御：个别网关用 {} 表示空数组
        val emptyObject = """{"status":"1","count":"0","pois":{}}"""
        assertTrue(AmapClient.parsePoiSearch(JSONObject(emptyObject)).isEmpty())

        // 防御：完全缺字段
        assertTrue(AmapClient.parsePoiSearch(JSONObject("{}")).isEmpty())
    }

    @Test
    fun parsePoiSearch_skipsItemsWithoutUsableCoordinate() {
        // 判据：拿不到合法坐标的条目一律丢弃，否则「选中了却没坐标」= 回到旧 bug
        val json = """
            {"status":"1","pois":[
              {"name":"无坐标","location":"[]"},
              {"name":"少一半","location":"116.32"},
              {"name":"非数字","location":"abc,def"},
              {"name":"经度越界","location":"200.0,39.9"},
              {"location":"116.32,39.98"},
              {"name":"正常点","location":"116.32,39.98"}
            ]}
        """.trimIndent()
        val list = AmapClient.parsePoiSearch(JSONObject(json))
        assertEquals("只有 1 条可用：$list", 1, list.size)
        assertEquals("正常点", list[0].name)
        assertEquals("116.32,39.98", list[0].location)
    }

    @Test
    fun parsePoiSearch_missingOptionalFields_defaultToEmptyString() {
        val json = """{"status":"1","pois":[{"name":"只有名字和坐标","location":"116.32,39.98"}]}"""
        val list = AmapClient.parsePoiSearch(JSONObject(json))
        assertEquals(1, list.size)
        assertEquals("", list[0].address)
        assertEquals("", list[0].cityName)
        assertEquals("", list[0].district)
        assertEquals("", list[0].type)
    }

    @Test
    fun poiSubtitle_formatsCityDistrictAndTypeHead() {
        val full = PoiItem("望京SOHO T2B座", "116.48,39.99", "望京街10号", "北京市", "朝阳区", "商务住宅;写字楼")
        assertEquals("北京市朝阳区 · 商务住宅", AmapClient.poiSubtitle(full))

        // 无 type -> 只显示地区
        val noType = PoiItem("中关村", "116.32,39.98", "", "北京市", "海淀区", "")
        assertEquals("北京市海淀区", AmapClient.poiSubtitle(noType))

        // 市区都空 -> 退化用 address
        val onlyAddress = PoiItem("某地", "116.32,39.98", "阜通西大街491号", "", "", "商务住宅")
        assertEquals("阜通西大街491号 · 商务住宅", AmapClient.poiSubtitle(onlyAddress))

        // 全空 -> 空串（UI 据此隐藏第二行）
        val blank = PoiItem("某地", "116.32,39.98", "", "", "", "")
        assertEquals("", AmapClient.poiSubtitle(blank))

        // 只有 type
        val onlyType = PoiItem("某地", "116.32,39.98", "", "", "", "餐饮服务;中餐厅")
        assertEquals("餐饮服务", AmapClient.poiSubtitle(onlyType))
    }

    @Test
    fun cleanAmapText_normalizesEmptyArrayLiteral() {
        assertEquals("空数组字面量应归一为空串", "", AmapClient.cleanAmapText("[]"))
        assertEquals("", AmapClient.cleanAmapText(null))
        assertEquals("", AmapClient.cleanAmapText("   "))
        assertEquals("北京市海淀区", AmapClient.cleanAmapText("  北京市海淀区 "))
        assertEquals("中关村大街", AmapClient.cleanAmapText("中关村大街"))
    }

    @Test
    fun isLonLat_acceptsOnlyValidCoordinatePairs() {
        assertTrue(AmapClient.isLonLat("116.321669,39.985266"))
        assertTrue("允许前导/尾随空白（trim）", AmapClient.isLonLat(" 116.32 , 39.98 "))
        assertFalse("空数组字面量", AmapClient.isLonLat("[]"))
        assertFalse("空串", AmapClient.isLonLat(""))
        assertFalse("只有一个数", AmapClient.isLonLat("116.32"))
        assertFalse("三个数", AmapClient.isLonLat("116.32,39.98,1"))
        assertFalse("非数字", AmapClient.isLonLat("abc,def"))
        assertFalse("经度越界", AmapClient.isLonLat("200.0,39.9"))
        assertFalse("纬度越界", AmapClient.isLonLat("116.3,95.0"))
        assertFalse("负经纬度（本产品只在中国境内使用）", AmapClient.isLonLat("-116.3,39.9"))
    }

    @Test
    fun staticMapUrl_buildsExpectedUrl_andRejectsBadInput() {
        val url = AmapClient.staticMapUrl("116.321669,39.985266", "fake_key_for_test")
        assertTrue("应含 key：$url", url.contains("key=fake_key_for_test"))
        assertTrue("应含 location：$url", url.contains("location=116.321669%2C39.985266"))
        assertTrue("zoom 固定 16：$url", url.contains("zoom=16"))
        assertTrue("size 为 400*300：$url", url.contains("size=400*300"))
        assertTrue("markers 原样不编码：$url", url.contains("markers=mid,,A:116.321669,39.985266"))
        assertTrue("必须是 staticmap 接口：$url", url.startsWith("https://restapi.amap.com/v3/staticmap?"))

        // Key 为空 / 坐标非法 -> 空串（调用方据此跳过加载，不会拼出坏 URL）
        assertEquals("", AmapClient.staticMapUrl("116.32,39.98", ""))
        assertEquals("", AmapClient.staticMapUrl("[]", "k"))
        assertEquals("", AmapClient.staticMapUrl("", "k"))
    }
}
