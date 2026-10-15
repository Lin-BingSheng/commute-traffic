package com.example.commutetraffic.util

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import com.example.commutetraffic.AlarmReceiver
import com.example.commutetraffic.model.DIR_HOME
import com.example.commutetraffic.model.DIR_WORK
import java.util.Calendar

object ScheduleUtils {
    private const val TAG = "ScheduleUtils"
    private const val REQ_WORK = 1001
    private const val REQ_HOME = 1002
    const val ALARM_ACTION = "com.example.commutetraffic.ALARM"

    private fun pendingIntent(ctx: Context, direction: Int, reqCode: Int): PendingIntent {
        val intent = Intent(ctx, AlarmReceiver::class.java).apply {
            action = ALARM_ACTION
            putExtra("direction", direction)
        }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0)
        return PendingIntent.getBroadcast(ctx, reqCode, intent, flags)
    }

    // 计算"今天或明天"该时刻的毫秒值
    private fun nextTrigger(hour: Int, minute: Int): Long {
        val cal = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, hour)
            set(Calendar.MINUTE, minute)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
            if (timeInMillis <= System.currentTimeMillis()) add(Calendar.DAY_OF_MONTH, 1)
        }
        return cal.timeInMillis
    }

    fun schedule(ctx: Context, direction: Int, hour: Int, minute: Int) {
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val req = if (direction == DIR_WORK) REQ_WORK else REQ_HOME
        val pi = pendingIntent(ctx, direction, req)
        val trigger = nextTrigger(hour, minute)
        val canExact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || am.canScheduleExactAlarms()
        if (canExact) {
            am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, trigger, pi)
        } else {
            // 没有精准闹钟权限，退而求其次（可能会有几分钟偏差）
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, trigger, pi)
        }
        Log.i(TAG, "scheduled dir=$direction at $hour:$minute exact=$canExact")
    }

    fun reschedule(ctx: Context, direction: Int) {
        if (direction == DIR_WORK) {
            val (h, m) = Prefs.getWorkTime(ctx); schedule(ctx, DIR_WORK, h, m)
        } else {
            val (h, m) = Prefs.getHomeTime(ctx); schedule(ctx, DIR_HOME, h, m)
        }
    }

    fun scheduleAll(ctx: Context) {
        reschedule(ctx, DIR_WORK)
        reschedule(ctx, DIR_HOME)
    }
}
