package com.example.commutetraffic.util

import android.content.Context
import android.content.SharedPreferences

object Prefs {
    private const val NAME = "commute_prefs"
    private const val WORK_H = "work_hour"
    private const val WORK_M = "work_min"
    private const val HOME_H = "home_hour"
    private const val HOME_M = "home_min"
    private const val EXACT_ALARM_GRANTED = "exact_alarm_granted"
    private const val EXACT_ALARM_PROMPTED = "exact_alarm_prompted"
    // 高德 Web 服务 Key：App 内运行时填写并持久化（闹钟冷启动进程也能读到）
    private const val AMAP_WEB_KEY = "amap_web_key"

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

    /**
     * 用户在 App 内填写的高德 Web 服务 Key（未配置时返回空串，绝不返回 null）。
     * 存 SharedPreferences 而非内存单例：闹钟唤醒时进程可能是全新的，必须能持久化读到。
     */
    fun getAmapKey(ctx: Context): String =
        sp(ctx).getString(AMAP_WEB_KEY, "") ?: ""

    /** 保存 Key；会自动去掉首尾空白，传空串即清空（下次走 mock 模拟数据）。 */
    fun setAmapKey(ctx: Context, key: String) =
        sp(ctx).edit().putString(AMAP_WEB_KEY, key.trim()).apply()
}
