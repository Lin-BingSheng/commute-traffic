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
}
