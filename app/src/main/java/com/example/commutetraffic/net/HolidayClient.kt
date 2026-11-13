package com.example.commutetraffic.net

import android.content.Context
import android.util.Log
import com.example.commutetraffic.model.HolidayTable
import com.example.commutetraffic.util.HolidayStore
import com.example.commutetraffic.util.Prefs
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate

/**
 * 放假安排数据源：多源回退 + 严格校验 + 月初幂等校验 + 跨年保留。
 *
 * 主源 holiday-cn（GitHub 镜像三连：raw → fastly.jsdelivr@master → cdn.jsdelivr@master），
 * 全失败再试备源 timor.tech（结构与 holiday-cn 不同，单独解析）。
 *
 * 联网走 [AmapClient.get]（10s 超时、HttpURLConnection 阻塞式），不引新依赖。
 *
 * 关键约定：
 *  - 任何一步失败都**绝不覆盖好表**：解析失败 / 校验不过 → 返回 null，调用方保留旧表；
 *  - 严格校验（HTTP 2xx 由 [AmapClient.get] 保证；year 一致、days 非空、日期 ISO、isOffDay 是布尔）；
 *  - 换表时机在「写完文件 + 切 coveredThrough」之后，先读到内存里校验通过才落盘。
 *
 * 调度：[checkFreshness] 挂在每日闹钟（[com.example.commutetraffic.AlarmReceiver]）上顺带跑，
 * 不新增后台定时。守卫：dayOfMonth ≤ 5 且本自然月还没校验过 → 才真正去查；先写
 * `last_checked_month` 防重入。
 */
object HolidayClient {
    private const val TAG = "HolidayClient"

    // 主源：holiday-cn（GitHub 镜像链）。注意用 @master 分支而非 @year 标签——
    // 这样拉到的永远是「已发布的最新年份」，不会因为写了 @2027 而拿不到 2028。
    private const val HOLIDAY_CN_RAW = "https://raw.githubusercontent.com/NateScarlet/holiday-cn/master/"
    private const val HOLIDAY_CN_FASTLY = "https://fastly.jsdelivr.net/gh/NateScarlet/holiday-cn@master/"
    private const val HOLIDAY_CN_CDN = "https://cdn.jsdelivr.net/gh/NateScarlet/holiday-cn@master/"
    // 备源：timor.tech（结构与 holiday-cn 不同，单独解析）
    private const val TIMOR_URL = "https://timor.tech/api/holiday/year/"

    /**
     * 月初幂等校验：挂在每日闹钟上顺带跑，不新增后台定时。
     *
     * 守卫（幂等核心）：
     *  - `dayOfMonth > 5` → 跳过联网（月初前几天才需要确认当年数据到位）；
     *  - 本自然月已校验过（`last_checked_month == "YYYY-MM"`）→ 跳过联网；
     *  满足以上任一就跳过联网与 `last_checked_month` 写入，但仍会在结尾读一次本地表来
     *  判定返回值（顺带让月中首装的第一次闹钟把打包表落盘，见 QA-G）。
     *  真正要联网时**先写 `last_checked_month` 再动网络/磁盘**，避免并发或异常重入当月重复拉取。
     *
     * [force] = true 时跳过上述守卫，无条件去拉一次：供设置页「更新」按钮用（用户手动触发，
     * 不该被「这个月已经查过」挡住）。
     *
     * 本函数绝不抛异常到调用方（它在 AlarmReceiver 的子线程里被调用，抛出来会断在广播窗口里）；
     * 任何异常都吞掉并打日志、返回 false，且**不影响**后面取路况、发通知的流程。
     *
     * @return 是否成功：执行结束后本地表存在且覆盖到「明年年底」[targetEnd] 视为成功；
     *   拉不到、表仍过期或解析失败视为失败。设置页「更新」按钮据此区分真成功 / 假成功（QA-H）。
     *   AlarmReceiver 的非 force 调用点忽略返回值，从 Unit 改成 Boolean 对它完全兼容。
     */
    fun checkFreshness(ctx: Context, force: Boolean = false): Boolean {
        return try {
            val now = LocalDate.now()
            val ym = String.format("%04d-%02d", now.year, now.monthValue)
            val targetEnd = LocalDate.of(now.year + 1, 12, 31)
            // 守卫（幂等核心）：dayOfMonth > 5 或本自然月已校验过 → 不联网。
            // force=true 时跳过守卫，无条件查一次（供设置页「更新」按钮）。
            val skip = !force && (now.dayOfMonth > 5 || Prefs.getLastCheckedMonth(ctx) == ym)
            if (!skip) {
                // 防重入：先把「这个月查过了」记下来（force 模式也记，避免和自动流程重复）。
                Prefs.setLastCheckedMonth(ctx, ym)

                // G 修复后 load() 自带「缓存缺失 → 打包表打底并落盘」，这里不再重复
                // `?: seedFromBundled(ctx)`，避免两处打底逻辑不一致。
                var table: HolidayTable? = HolidayStore.load(ctx)
                if (table == null) {
                    // 本地既没缓存也没打包表（极罕见，比如打包漏了 raw），直接联网拉当前年 + 次年。
                    // 这里不用 let 在闭包里改 table（Kotlin 对「闭包里改 var」会很保守地拒绝智能转换），
                    // 改成普通的 if 判断，类型清晰也不会踩 smart-cast 的坑。
                    table = fetchYear(now.year)?.let { merge(null, it) }
                    val y1 = fetchYear(now.year + 1)
                    if (y1 != null) {
                        table = if (table == null) y1 else merge(table, y1)
                    }
                } else {
                    // 已有表：若覆盖不到「明年年底」，就一路向下一年拉，直到拉不动或已覆盖够远。
                    // 例：coveredThrough=2027-12-31、当前 2026 年 → 需要拉到 2027（Y+1）才能算「覆盖到明年年底」。
                    // current 是非空局部变量：循环里只读它再整体替换，避免对可空 var 在循环里做智能转换
                    // （Kotlin 会因「var 在循环体内被重赋值」而保守地拒绝 smart-cast）。
                    // 显式声明为非空类型，避免编译器把 current 推断成可空（导致 .coveredThrough 需要 ?.）。
                    var current: HolidayTable = table
                    while (LocalDate.parse(current.coveredThrough).isBefore(targetEnd)) {
                        val nextYear = LocalDate.parse(current.coveredThrough).year + 1
                        val fetched = fetchYear(nextYear) ?: break
                        current = merge(current, fetched)
                    }
                    table = current
                }
                if (table != null) HolidayStore.save(ctx, table)
            }
            // 单一出口：以「执行结束后的本地表」为准判定成功。断网拉不到、表仍过期或解析失败
            // 都会让这里为 false，更新按钮据此弹失败文案（QA-H）。
            // 顺带一提：守卫命中时也走这一次 load()，因此月中首装的第一次闹钟就会把打包表落盘（QA-G）。
            isFreshEnough(HolidayStore.load(ctx), targetEnd)
        } catch (e: Exception) {
            // 校验失败绝不能影响本次闹钟的其余逻辑：这里吞掉异常，但必须留日志。
            Log.e(TAG, "checkFreshness failed", e)
            false
        }
    }

    /**
     * 「更新是否成功」的判定口径（QA-H）：执行结束后本地表存在，且覆盖到「明年年底」
     * [targetEnd]（与 [checkFreshness] 里驱动拉取的目标是同一个值）才算成功；
     * 表为 null、仍过期、或 coveredThrough 不是合法 ISO 日期串（解析失败）都算失败。
     *
     * 抽成不依赖 Context / 网络的纯函数，便于 JVM 单测直接覆盖「断网点更新仍弹已更新」的假成功。
     */
    fun isFreshEnough(table: HolidayTable?, targetEnd: LocalDate): Boolean {
        if (table == null) return false
        return try {
            !LocalDate.parse(table.coveredThrough).isBefore(targetEnd)
        } catch (e: Exception) {
            false
        }
    }

    /**
     * 拉取某一年的放假表：主源（holiday-cn 三镜像）全失败再试备源（timor）。
     * 严格校验：任一不满足即整年失败、返回 null，绝不拿坏数据覆盖好表。
     * 成功返回 source="network" 的表，coveredThrough 固定为 `${year}-12-31`。
     */
    internal fun fetchYear(year: Int): HolidayTable? {
        val sources = listOf(
            HOLIDAY_CN_RAW + year + ".json",
            HOLIDAY_CN_FASTLY + year + ".json",
            HOLIDAY_CN_CDN + year + ".json"
        )
        for (url in sources) {
            try {
                val json = AmapClient.get(url)
                parseHolidayCn(json, year)?.let { return it }
            } catch (e: Exception) {
                Log.w(TAG, "holiday-cn fetch failed: $url", e)
            }
        }
        // 主源全挂，试 timor
        return try {
            val json = AmapClient.get(TIMOR_URL + year)
            parseTimor(json, year)
        } catch (e: Exception) {
            Log.w(TAG, "timor fetch failed: $year", e)
            null
        }
    }

    /**
     * 解析 holiday-cn 一年的 JSON。`days` 实际是两种形态都可能出现（取决于版本）：
     *  - 数组：`{"days":[{"name":"元旦","date":"2027-01-01","isOffDay":true}, ...]}`（当前 @master 的真实形态）
     *  - 对象：`{"days":{"2027-01-01":{"name":"元旦","isOffDay":true}, ...}}`（早期形态）
     * isOffDay=true → 放假；isOffDay=false → 补班（原本是周末但要上班）。
     *
     * 注意：表里只列「特殊日」（放假 + 补班），普通工作日/普通周末不在表中。
     * 这不影响 [com.example.commutetraffic.util.RemindPolicy]——后者对普通日用「星期 + 是否放假」兜底判断。
     *
     * 校验：year 一致、days 非空、每个日期是合法 ISO、isOffDay 是显式布尔。任一不满足 → 返回 null。
     * 标为 `internal`：打包打底（HolidayStore.seedFromBundled）解析 raw 时也复用，避免两套解析逻辑。
     */
    internal fun parseHolidayCn(json: JSONObject, year: Int): HolidayTable? {
        return try {
            if (json.optInt("year", -1) != year) return null
            val days = json.opt("days")
            if (days == null) return null
            val off = mutableSetOf<String>()
            val makeUp = mutableSetOf<String>()
            when (days) {
                is JSONArray -> {
                    if (days.length() == 0) return null
                    for (i in 0 until days.length()) {
                        val d = days.optJSONObject(i) ?: return null
                        val dateStr = d.optString("date", "")
                        if (!isIsoDate(dateStr)) return null
                        val raw = d.opt("isOffDay")
                        if (raw !is Boolean) return null
                        if (raw) off.add(dateStr) else makeUp.add(dateStr)
                    }
                }
                is JSONObject -> {
                    if (days.length() == 0) return null
                    val it = days.keys()
                    while (it.hasNext()) {
                        val dateStr = it.next()
                        if (!isIsoDate(dateStr)) return null
                        val d = days.optJSONObject(dateStr) ?: return null
                        val raw = d.opt("isOffDay")
                        if (raw !is Boolean) return null
                        if (raw) off.add(dateStr) else makeUp.add(dateStr)
                    }
                }
                else -> return null
            }
            HolidayTable(
                coveredThrough = "$year-12-31",
                offDays = off,
                makeUpWorkdays = makeUp,
                source = "network",
                updatedAt = System.currentTimeMillis()
            )
        } catch (e: Exception) {
            Log.w(TAG, "parseHolidayCn failed: $year", e)
            null
        }
    }

    /**
     * 解析 timor.tech 一年的 JSON：
     *   `{"code":0,"year":"2027","holiday":{"01-01":{"holiday":true,"name":"元旦",...}, ...}}`
     * 结构与 holiday-cn 不同：键是 "MM-DD"，holiday=true → 放假，holiday=false 且 name 含"补班" → 补班。
     */
    private fun parseTimor(json: JSONObject, year: Int): HolidayTable? {
        return try {
            if (json.optInt("code", -1) != 0) return null
            val holiday = json.optJSONObject("holiday") ?: return null
            if (holiday.length() == 0) return null
            val off = mutableSetOf<String>()
            val makeUp = mutableSetOf<String>()
            val it = holiday.keys()
            while (it.hasNext()) {
                val mmdd = it.next()
                val day = holiday.optJSONObject(mmdd) ?: return null
                val full = "$year-$mmdd" // mmdd 形如 "01-01"
                if (!isIsoDate(full)) return null
                val raw = day.opt("holiday")
                if (raw !is Boolean) return null
                val name = day.optString("name", "")
                if (raw) off.add(full)
                else if (name.contains("补班")) makeUp.add(full)
                // 既非放假也非补班（个别「调休」占位）直接忽略，不进任何集合
            }
            HolidayTable(
                coveredThrough = "$year-12-31",
                offDays = off,
                makeUpWorkdays = makeUp,
                source = "network",
                updatedAt = System.currentTimeMillis()
            )
        } catch (e: Exception) {
            Log.w(TAG, "parseTimor failed: $year", e)
            null
        }
    }

    /** 合并两张表：放假日/补班日取并集，覆盖到更晚的那一天，source 标记为 merged。 */
    internal fun merge(a: HolidayTable?, b: HolidayTable): HolidayTable {
        if (a == null) return b
        val off = a.offDays.toMutableSet().apply { addAll(b.offDays) }
        val makeUp = a.makeUpWorkdays.toMutableSet().apply { addAll(b.makeUpWorkdays) }
        val covered = if (a.coveredThrough >= b.coveredThrough) a.coveredThrough else b.coveredThrough
        return HolidayTable(
            coveredThrough = covered,
            offDays = off,
            makeUpWorkdays = makeUp,
            source = "merged",
            updatedAt = System.currentTimeMillis()
        )
    }

    /** 严格的 ISO 日期校验：正好 "YYYY-MM-DD"，且能解析为合法 LocalDate。 */
    private fun isIsoDate(s: String): Boolean {
        if (!Regex("^\\d{4}-\\d{2}-\\d{2}$").matches(s)) return false
        return try {
            LocalDate.parse(s)
            true
        } catch (e: Exception) {
            false
        }
    }
}
