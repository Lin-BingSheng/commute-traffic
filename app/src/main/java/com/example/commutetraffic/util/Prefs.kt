package com.example.commutetraffic.util

import android.content.Context
import android.content.SharedPreferences

object Prefs {
    private const val NAME = "commute_prefs"
    private const val WORK_H = "work_hour"
    private const val WORK_M = "work_min"
    private const val HOME_H = "home_hour"
    private const val HOME_M = "home_min"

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
}
