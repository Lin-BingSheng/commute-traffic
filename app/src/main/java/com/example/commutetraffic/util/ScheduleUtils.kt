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

    // 备用槽位（冗余预约）。每个方向在系统里登记两个闹钟：
    //   主槽位 = 下一次该响的时刻，备用槽位 = 下一次 + 1 天。
    // 目的是堵住这条静默失效路径：主槽位到点后，AlarmReceiver.handleAlarm 的
    // `finally { reschedule() }` 负责排下一次；如果那一刻进程被系统杀掉、finally 没跑，
    // 之后所有的闹钟就都没了，而且不报错 —— App 从此永久静默。
    // 有了备用槽位，那种情况下备用槽位会在第二天照常响一次，它走完整的 handleAlarm，
    // 并顺手把两个槽位都重排好，链条自愈。最坏只丢一次通知，不会永久断。
    private const val REQ_WORK_SPARE = 1003
    private const val REQ_HOME_SPARE = 1004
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

    // 计算"今天或明天"该时刻的毫秒值；plusDays > 0 时再往后推若干天（给备用槽位用）
    private fun nextTrigger(hour: Int, minute: Int, plusDays: Int = 0): Long {
        val cal = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, hour)
            set(Calendar.MINUTE, minute)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
            if (timeInMillis <= System.currentTimeMillis()) add(Calendar.DAY_OF_MONTH, 1)
            if (plusDays > 0) add(Calendar.DAY_OF_MONTH, plusDays)
        }
        return cal.timeInMillis
    }

    /**
     * 排一个槽位（主 / 备用共用同一套精准降级判断）。
     *
     * 两个槽位必须有**各自独立**的 requestCode：同一个 requestCode 会让后一次
     * `PendingIntent.getBroadcast` 覆盖前一次，等于只排了一个闹钟，兜底就白做了。
     * 反过来，每次 `schedule()` 用同一个 requestCode 覆盖自己那个槽位，
     * 所以稳态下不会堆出越来越多的闹钟。
     */
    private fun scheduleSlot(
        am: AlarmManager,
        ctx: Context,
        direction: Int,
        reqCode: Int,
        hour: Int,
        minute: Int,
        plusDays: Int,
        canExact: Boolean,
        slot: String
    ) {
        val pi = pendingIntent(ctx, direction, reqCode)
        val trigger = nextTrigger(hour, minute, plusDays)
        if (canExact) {
            am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, trigger, pi)
        } else {
            // 没有精准闹钟权限，退而求其次（可能会有几分钟偏差）
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, trigger, pi)
        }
        // 前缀 "scheduled dir=… at h:m exact=…" 保持不变：外部脚本靠这一行取证。
        Log.i(TAG, "scheduled dir=$direction at $hour:$minute exact=$canExact slot=$slot")
    }

    fun schedule(ctx: Context, direction: Int, hour: Int, minute: Int) {
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        // 两个槽位走同一套判断：不许出现"主槽位精准、备用槽位降级"的不一致。
        val canExact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || am.canScheduleExactAlarms()
        val mainReq = if (direction == DIR_WORK) REQ_WORK else REQ_HOME
        val spareReq = if (direction == DIR_WORK) REQ_WORK_SPARE else REQ_HOME_SPARE
        // 主槽位：下一次该响的时刻
        scheduleSlot(am, ctx, direction, mainReq, hour, minute, 0, canExact, "main")
        // 备用槽位：下一次 + 1 天（兜底）。稳态下它永远排在主槽位之后一天，
        // 所以正常情况下不会多响一次；主槽位响完 reschedule() 会把它一起重排掉。
        scheduleSlot(am, ctx, direction, spareReq, hour, minute, 1, canExact, "spare")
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
