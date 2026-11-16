package com.example.commutetraffic.util

import android.content.Context
import android.content.SharedPreferences
import com.example.commutetraffic.model.RoutePoint

object Prefs {
    private const val NAME = "commute_prefs"
    private const val WORK_H = "work_hour"
    private const val WORK_M = "work_min"
    private const val HOME_H = "home_hour"
    private const val HOME_M = "home_min"
    private const val EXACT_ALARM_GRANTED = "exact_alarm_granted"
    private const val EXACT_ALARM_PROMPTED = "exact_alarm_prompted"
    // 通知权限只主动问一次；之后交给主页常驻状态条（不能每次启动都弹系统权限框）
    private const val NOTIFY_PERMISSION_PROMPTED = "notify_permission_prompted"
    // 高德 Web 服务 Key：App 内运行时填写并持久化（闹钟冷启动进程也能读到）
    private const val AMAP_WEB_KEY = "amap_web_key"
    // 高德 Android 平台 Key：只给地图 SDK（MapView）用，与上面的 Web 服务 Key 是两套东西
    private const val AMAP_ANDROID_KEY = "amap_android_key"
    // 是否同意高德隐私政策（决定地图/定位相关功能可用性）
    private const val PRIVACY_AGREED = "privacy_agreed"
    // 是否已经问过一次（拒绝后不再每次启动都弹，避免骚扰；用户可从地图选点页重新同意）
    private const val PRIVACY_PROMPTED = "privacy_prompted"
    // 常用地点：JSON 数组，按 location 去重、最新在前、上限 8（编解码见 PlacePrefsCodec）
    private const val FAV_PLACES = "fav_places"
    // 默认起终点：{"work":{origin,dest},"home":{origin,dest}|null}（编解码见 PlacePrefsCodec）
    private const val DEFAULT_ENDPOINTS = "default_endpoints"
    // 提醒日模式：枚举名字符串，默认法定工作日（"STATUTORY_WORKDAY"）。
    private const val REMIND_MODE = "remind_mode"
    // 自选星期模式的位掩码：第 (dayOfWeek.value-1) 位 = 1 表示那天响，默认周一到周五 = 31。
    private const val WEEKDAYS_MASK = "weekdays_mask"
    // 设置页「放假表过期」黄字提示是否已经给用户看过（避免每次进设置都闪一下）。
    private const val HOLIDAY_EXPIRED_SHOWN = "holiday_expired_shown"
    // 放假表「本自然月是否已校验过」：月初幂等守卫用，格式 "YYYY-MM"。
    private const val LAST_CHECKED_MONTH = "last_checked_month"

    private fun sp(ctx: Context): SharedPreferences =
        ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE)

    fun getWorkTime(ctx: Context): Pair<Int, Int> =
        sp(ctx).let { Pair(it.getInt(WORK_H, 8), it.getInt(WORK_M, 0)) }

    fun setWorkTime(ctx: Context, h: Int, m: Int) =
        sp(ctx).edit().putInt(WORK_H, h).putInt(WORK_M, m).apply()

    fun getHomeTime(ctx: Context): Pair<Int, Int> =
        sp(ctx).let { Pair(it.getInt(HOME_H, 18), it.getInt(HOME_M, 0)) }

    fun setHomeTime(ctx: Context, h: Int, m: Int) =
        sp(ctx).edit().putInt(HOME_H, h).putInt(HOME_M, m).apply()

    // 记录上次见到的精准闹钟权限状态，用于 onResume 检测"刚从拒绝变成已授权"
    fun isExactAlarmGranted(ctx: Context): Boolean =
        sp(ctx).getBoolean(EXACT_ALARM_GRANTED, false)

    fun setExactAlarmGranted(ctx: Context, granted: Boolean) =
        sp(ctx).edit().putBoolean(EXACT_ALARM_GRANTED, granted).apply()

    // 是否已经引导过一次：用户拒绝后不再反复弹窗打扰
    fun isExactAlarmPrompted(ctx: Context): Boolean =
        sp(ctx).getBoolean(EXACT_ALARM_PROMPTED, false)

    fun setExactAlarmPrompted(ctx: Context, prompted: Boolean) =
        sp(ctx).edit().putBoolean(EXACT_ALARM_PROMPTED, prompted).apply()

    /** 是否已经主动问过一次通知权限。问过就不再弹框，改由主页状态条常驻提示。 */
    fun isNotifyPermissionPrompted(ctx: Context): Boolean =
        sp(ctx).getBoolean(NOTIFY_PERMISSION_PROMPTED, false)

    fun setNotifyPermissionPrompted(ctx: Context, prompted: Boolean) =
        sp(ctx).edit().putBoolean(NOTIFY_PERMISSION_PROMPTED, prompted).apply()

    /**
     * 用户在 App 内填写的高德 Web 服务 Key（未配置时返回空串，绝不返回 null）。
     * 存 SharedPreferences 而非内存单例：闹钟唤醒时进程可能是全新的，必须能持久化读到。
     */
    fun getAmapKey(ctx: Context): String =
        sp(ctx).getString(AMAP_WEB_KEY, "") ?: ""

    /** 保存 Key；会自动去掉首尾空白，传空串即清空（下次走 mock 模拟数据）。 */
    fun setAmapKey(ctx: Context, key: String) =
        sp(ctx).edit().putString(AMAP_WEB_KEY, key.trim()).apply()

    /**
     * 高德 **Android 平台** Key（地图 SDK 用），未配置返回空串。
     *
     * 与 [getAmapKey] 是两个不同服务平台的 Key，不能混用：
     * - [getAmapKey] 是「Web 服务」Key，走 HTTP 接口（POI 搜索 / 逆地理 / 路线规划）；
     * - 本方法是「Android 平台」Key，绑定 Package name + SHA1，只给 MapView 渲染地图用。
     */
    fun getAmapAndroidKey(ctx: Context): String =
        sp(ctx).getString(AMAP_ANDROID_KEY, "") ?: ""

    fun setAmapAndroidKey(ctx: Context, key: String) =
        sp(ctx).edit().putString(AMAP_ANDROID_KEY, key.trim()).apply()

    /**
     * 是否已同意高德隐私政策。
     *
     * 默认 false：高德 SDK 要求「先声明同意、再初始化」，未同意时绝不允许构造 MapView
     * （否则地图不显示甚至直接崩）。未同意不影响 POI 搜索 / 路线规划 / 通知等其余功能。
     */
    fun isPrivacyAgreed(ctx: Context): Boolean =
        sp(ctx).getBoolean(PRIVACY_AGREED, false)

    fun setPrivacyAgreed(ctx: Context, agreed: Boolean) =
        sp(ctx).edit().putBoolean(PRIVACY_AGREED, agreed).apply()

    /**
     * 常用地点：坏 JSON / 空串一律返回空列表，不让一条坏记录把行程单页打不开。
     */
    fun getFavPlaces(ctx: Context): List<RoutePoint> =
        PlacePrefsCodec.decodeFav(sp(ctx).getString(FAV_PLACES, "") ?: "")

    /** 保存常用地点（调用方已按 location 去重、限 8）。 */
    fun setFavPlaces(ctx: Context, places: List<RoutePoint>) =
        sp(ctx).edit().putString(FAV_PLACES, PlacePrefsCodec.encodeFav(places)).apply()

    /**
     * 默认起终点（按方向）。只在编辑页勾选框 + 保存成功后写入；键不存在 / 坏 JSON 一律当「未设置」。
     */
    fun getDefaultEndpoints(ctx: Context): Map<Int, DefaultEndpoints> =
        PlacePrefsCodec.decodeDefaults(sp(ctx).getString(DEFAULT_ENDPOINTS, "") ?: "")

    fun setDefaultEndpoints(ctx: Context, defaults: Map<Int, DefaultEndpoints>) =
        sp(ctx).edit().putString(DEFAULT_ENDPOINTS, PlacePrefsCodec.encodeDefaults(defaults)).apply()

    /** 是否已经弹过一次隐私对话框：用户拒绝后不再每次启动都打扰（可在选点页重新同意）。 */
    fun isPrivacyPrompted(ctx: Context): Boolean =
        sp(ctx).getBoolean(PRIVACY_PROMPTED, false)

    fun setPrivacyPrompted(ctx: Context, prompted: Boolean) =
        sp(ctx).edit().putBoolean(PRIVACY_PROMPTED, prompted).apply()

    // ---- 提醒日模式 ----

    /**
     * 当前提醒日模式（枚举名字符串）。默认法定工作日：新装 / 升级上来都没这个键，必须落到法定工作日，
     * 而**不能**落到「每天」——「每天」会在放假当天也响，等于退回到「不区分节假日」。
     */
    fun getRemindMode(ctx: Context): String =
        sp(ctx).getString(REMIND_MODE, "STATUTORY_WORKDAY") ?: "STATUTORY_WORKDAY"

    fun setRemindMode(ctx: Context, mode: String) =
        sp(ctx).edit().putString(REMIND_MODE, mode).apply()

    /** 自选星期模式的位掩码；默认周一到周五（0b011111 = 31）。 */
    fun getWeekdaysMask(ctx: Context): Int = sp(ctx).getInt(WEEKDAYS_MASK, 31)

    fun setWeekdaysMask(ctx: Context, mask: Int) =
        sp(ctx).edit().putInt(WEEKDAYS_MASK, mask).apply()

    /** 设置页「放假表过期」黄字提示是否已展示过（展示过就不再每次重弹，减少打扰）。 */
    fun isHolidayExpiredShown(ctx: Context): Boolean =
        sp(ctx).getBoolean(HOLIDAY_EXPIRED_SHOWN, false)

    fun setHolidayExpiredShown(ctx: Context, shown: Boolean) =
        sp(ctx).edit().putBoolean(HOLIDAY_EXPIRED_SHOWN, shown).apply()

    /** 放假表「本自然月是否已校验过」，格式 "YYYY-MM"；空串表示还没校验过。 */
    fun getLastCheckedMonth(ctx: Context): String =
        sp(ctx).getString(LAST_CHECKED_MONTH, "") ?: ""

    fun setLastCheckedMonth(ctx: Context, ym: String) =
        sp(ctx).edit().putString(LAST_CHECKED_MONTH, ym).apply()
}
