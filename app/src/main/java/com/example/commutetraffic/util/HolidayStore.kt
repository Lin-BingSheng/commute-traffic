package com.example.commutetraffic.util

import android.content.Context
import com.example.commutetraffic.R
import com.example.commutetraffic.model.HolidayTable
import com.example.commutetraffic.net.HolidayClient
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.LocalDate

/**
 * 放假表的持久层：
 *  - 打包打底：首次若缓存缺失，读 `res/raw/holidays_{Y}.json` 与 `holidays_{Y+1}.json`，
 *    合并 offDays/makeUpWorkdays 取并集，coveredThrough=(Y+1)-12-31，source="bundled"。
 *    **打包坏的 JSON 直接丢弃、不写缓存**——宁可回退到联网兜底，也不留一张半截的表让后面判断失真。
 *  - 文件缓存：`filesDir/holiday_table.json`，读快、闹钟冷启动进程也能用。
 *
 * 只管「存 / 取 / 打底」，不管「什么时候去联网拉」——联网是 [com.example.commutetraffic.net.HolidayClient] 的事。
 */
object HolidayStore {
    private const val CACHE_NAME = "holiday_table.json"

    /** 读文件缓存；没有或坏了返回 null。 */
    fun load(ctx: Context): HolidayTable? {
        return try {
            val file = File(ctx.filesDir, CACHE_NAME)
            if (!file.exists()) return null
            parseTable(JSONObject(file.readText()))
        } catch (e: Exception) {
            null
        }
    }

    /** 写文件缓存（覆盖写）。写失败不是致命错误：下次 checkFreshness 会再拉，只是多走一遍网络。 */
    fun save(ctx: Context, table: HolidayTable) {
        try {
            File(ctx.filesDir, CACHE_NAME).writeText(toJson(table).toString())
        } catch (e: Exception) {
            // 写缓存失败：吞掉，下次 checkFreshness 会重试；不影响本次闹钟。
        }
    }

    /**
     * 首次从打包的 raw 打底：读当年与次年两份 JSON 合并。
     * 某一份缺失/损坏就跳过它（只缺次年时，覆盖到当年年底即可，coveredThrough=Y-12-31）。
     * 两份都拿不到返回 null（交给联网兜底）。
     */
    fun seedFromBundled(ctx: Context): HolidayTable? {
        return try {
            val y = LocalDate.now().year
            val a = readRawYear(ctx, y)
            val b = readRawYear(ctx, y + 1)
            when {
                a == null && b == null -> null
                a == null -> b!!.copy(source = "bundled")
                b == null -> a.copy(source = "bundled")
                else -> HolidayClient.merge(a, b).copy(source = "bundled")
            }
        } catch (e: Exception) {
            null
        }
    }

    /** 读打包的原始年份表（res/raw/holidays_{year}.json），坏了/没有返回 null。 */
    private fun readRawYear(ctx: Context, year: Int): HolidayTable? {
        val resId = rawResId(ctx, year) ?: return null
        return try {
            val text = ctx.resources.openRawResource(resId).bufferedReader().use { it.readText() }
            // 打包文件是 holiday-cn 格式，复用一个严格解析（顺带校验），校验不过直接丢弃。
            HolidayClient.parseHolidayCn(JSONObject(text), year)?.copy(source = "bundled")
        } catch (e: Exception) {
            null
        }
    }

    /**
     * 按年份反查 `R.raw.holidays_{year}` 的资源 id。
     * 用反射而不是写死的 when：年份是流动的（今年 Y、明年 Y+1），写死会漏掉新打包的年份文件，
     * 而反射拿不到（NoSuchField）就返回 null、安全跳过——次年 JSON 没打包时正是这个路径。
     */
    private fun rawResId(ctx: Context, year: Int): Int? {
        return try {
            val f = R.raw::class.java.getField("holidays_$year")
            f.getInt(null)
        } catch (e: Exception) {
            null
        }
    }

    // ---- JSON 序列化（缓存文件用） ----

    private fun toJson(t: HolidayTable): JSONObject = JSONObject().apply {
        put("coveredThrough", t.coveredThrough)
        put("offDays", JSONArray(t.offDays.toList()))
        put("makeUpWorkdays", JSONArray(t.makeUpWorkdays.toList()))
        put("source", t.source)
        put("updatedAt", t.updatedAt)
    }

    private fun parseTable(json: JSONObject): HolidayTable? = try {
        HolidayTable(
            coveredThrough = json.getString("coveredThrough"),
            offDays = jsonArrayToSet(json.optJSONArray("offDays")),
            makeUpWorkdays = jsonArrayToSet(json.optJSONArray("makeUpWorkdays")),
            source = json.optString("source", "unknown"),
            updatedAt = json.optLong("updatedAt", 0L)
        )
    } catch (e: Exception) {
        null
    }

    private fun jsonArrayToSet(arr: JSONArray?): Set<String> {
        if (arr == null) return emptySet()
        val s = mutableSetOf<String>()
        for (i in 0 until arr.length()) s.add(arr.getString(i))
        return s
    }
}
