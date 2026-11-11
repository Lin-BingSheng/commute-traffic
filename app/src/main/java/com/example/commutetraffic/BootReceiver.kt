package com.example.commutetraffic

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.example.commutetraffic.util.ScheduleUtils

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        if (action == Intent.ACTION_BOOT_COMPLETED ||
            action == Intent.ACTION_MY_PACKAGE_REPLACED ||
            action == Intent.ACTION_TIME_CHANGED ||
            action == Intent.ACTION_TIMEZONE_CHANGED
        ) {
            // 开机 / 应用更新 / 系统改时间 / 换时区后，把两个方向的闹钟重新排上。
            //
            // 为什么要管后两个：AlarmManager 用的是 RTC_WAKEUP（绝对墙钟时间）。
            // 用户手动改系统时间、或跨时区飞行后，已经排好的闹钟时刻是「旧的绝对时刻」，
            // 换算到现在的时间轴上就漂到了错误的钟点（比如提前/推后几个小时），
            // 表现为「到点没响」或「半夜响」。收到这两个广播重排一次就对齐了，
            // 这是官方推荐做法，和 BOOT_COMPLETED 完全同一套处理逻辑。
            ScheduleUtils.scheduleAll(context)
        }
    }
}
