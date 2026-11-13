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
 *  - 文件缓存：`filesDir/holiday_table.json`，读快、闹钟冷启动进程也能用。
 *  - 打包打底：缓存缺失/损坏时自动读 `res/raw/holidays_{Y}.json` 与 `holidays_{Y+1}.json`，
 *    合并 offDays/makeUpWorkdays 取并集、source="bundled"，并**立即写回文件缓存**。
 *    **打包坏的 JSON 直接丢弃、绝不写半截表**——宁可回退到联网/每天兜底，也不留一张失真的表。
 *
 * [load] 把「确保打包表落地」收敛成唯一入口：它既是唯一读表入口，也负责在缓存缺失时打底落盘。
 * 这样 AlarmReceiver（每天闹钟）、设置页黄字、[com.example.commutetraffic.net.HolidayClient]
 * 的 checkFreshness 里所有 load() 调用点，无论月初月中、是否命中联网守卫，都自动有表可用。
 *
 * 只管「存 / 取 / 打底」，不管「什么时候去联网拉」——联网是 [com.example.commutetraffic.net.HolidayClient] 的事。
 */
object HolidayStore {
    private const val CACHE_NAME = "holiday_table.json"

    /**
     * 读表唯一入口：缓存有效就直接用；缓存文件缺失/损坏则自动用打包表打底，
     * 成功即 [save] 写回文件缓存再返回；打包表也拿不到才返回 null。
     *
     * 决策与副作用分离：[loadWithFallback] 是纯逻辑（副作用以 lambda 注入，便于 JVM 单测
     * 覆盖「缓存缺失→自动打底」这条路径），本函数只负责接上真实的文件 / Resources IO。
     */
    fun load(ctx: Context): HolidayTable? = loadWithFallback(
        fromCache = { readCache(ctx) },
        fromBundled = { seedFromBundled(ctx) },
        writeCache = { save(ctx, it) }
    )

    /** 只读文件缓存；文件不存在、读失败、JSON 损坏一律归一为 null（触发打底）。 */
    private fun readCache(ctx: Context): HolidayTable? {
        return try {
            val file = File(ctx.filesDir, CACHE_NAME)
            if (!file.exists()) null else parseTable(JSONObject(file.readText()))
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

/**
 * 「缓存缺失/损坏 → 自动用打包表打底并落盘」的纯决策流程（QA-G 的修复核心）。
 *
 * 抽成顶层纯函数是为了能在**没有 android Context / Resources 的 JVM 单测**里完整覆盖这条路径：
 * 本工程无 Robolectric，`unitTests.isReturnDefaultValues = true` 下 `ctx.filesDir`、`ctx.resources`
 * 都是空壳，测不了真实 IO；于是把三处副作用（读缓存 / 读打包表 / 写缓存）以 lambda 注入，
 * 决策逻辑本身零 android 依赖，可直接在 JVM 断言「读几次、写没写、返回哪张表」。
 *
 * 三条约定（与既有语义严格一致）：
 *  - 缓存是好表 → 原样返回，**绝不调用** [writeCache]（「任何失败绝不覆盖好表」）；
 *  - 缓存为 null（文件缺失或 JSON 损坏）且打包表可用 → 先 [writeCache] 落盘再返回，
 *    这样月中首装只要读一次表，filesDir 就有 `holiday_table.json`（source=bundled）；
 *  - 打包表也为 null（打包 raw 缺失 / 坏 JSON 已被 `seedFromBundled` 丢弃）→ 返回 null、
 *    不写任何缓存（「打包坏 JSON 直接丢弃」），交给上层按「每天」兜底。
 *
 * [fromBundled] 惰性：只有缓存确实缺失时才会去读打包资源，避免每天闹钟都白读一遍 raw。
 *
 * @param fromCache 读文件缓存；缺失/损坏返回 null。
 * @param fromBundled 读打包 raw 打底；全坏/全缺返回 null。
 * @param writeCache 把表写回文件缓存（覆盖写）。
 * @return 本次读表最终应交给调用方的表；两者都拿不到时为 null。
 */
fun loadWithFallback(
    fromCache: () -> HolidayTable?,
    fromBundled: () -> HolidayTable?,
    writeCache: (HolidayTable) -> Unit
): HolidayTable? {
    val cached = fromCache()
    if (cached != null) return cached

    val bundled = fromBundled() ?: return null
    writeCache(bundled)
    return bundled
}
