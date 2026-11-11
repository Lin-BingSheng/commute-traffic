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
    // `finally { rescheduleAfterFire() }` 负责排下一次；如果那一刻进程被系统杀掉、finally 没跑，
    // 之后所有的闹钟就都没了，而且不报错 —— App 从此永久静默。
    // 有了备用槽位，那种情况下备用槽位会在第二天照常响一次，它走完整的 handleAlarm，
    // 并顺手把两个槽位都重排好，链条自愈。最坏只丢一次通知，不会永久断。
    private const val REQ_WORK_SPARE = 1003
    private const val REQ_HOME_SPARE = 1004
    const val ALARM_ACTION = "com.example.commutetraffic.ALARM"

    /**
     * 闹钟里随身携带的「这次本该响的时刻」（毫秒）。
     *
     * 为什么要带：某些厂商 ROM 会**提前**触发闹钟（实测 23:25 的闹钟在 23:24:39.5 就响了）。
     * 响完之后如果从"现在"往后算下一次，"今天 23:25"还在未来 → 不加一天 → 主槽位被排成
     * 20 秒后再响一次，同一天触发两次；每次都提前触发的话会反复重触发，真正的下一次永远排不出去。
     * 把应响时刻带过去、按它往后推，就跟"什么时候被叫醒"彻底无关了。
     */
    const val EXTRA_SCHEDULED_AT = "scheduled_at"

    /**
     * 补推上限：关机 / 深度休眠几天后才响时，一次只加一天可能仍落在过去，
     * 需要一直加到 now 之后。400 天足够覆盖任何真实场景，同时给循环一个硬上限。
     */
    private const val MAX_CATCH_UP_DAYS = 400

    private fun pendingIntent(
        ctx: Context,
        direction: Int,
        reqCode: Int,
        triggerAt: Long
    ): PendingIntent {
        val intent = Intent(ctx, AlarmReceiver::class.java).apply {
            action = ALARM_ACTION
            putExtra("direction", direction)
            // 应响时刻随闹钟一起走，响完按它推下一次（见 EXTRA_SCHEDULED_AT 的说明）。
            // FLAG_UPDATE_CURRENT 会把这个 extra 一起刷新，不会留着上一次的旧值。
            putExtra(EXTRA_SCHEDULED_AT, triggerAt)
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
     * 从「这次本该响的时刻」往后推，算出下一次的时刻。
     *
     * 为什么不从"现在"重算：某些厂商 ROM 会提前触发闹钟（实测 23:25 的闹钟在 23:24:39.5
     * 就响了）。那一刻若用 [nextTrigger] 从"现在"算「今天 23:25」，它还在未来 → 不加一天
     * → 主槽位被排成 20 秒后再响一次，同一天触发两次；每次都提前触发的话会反复重触发，
     * 真正的下一次永远排不出去。拿 firedAtMs 当基准，结果就与"什么时候被叫醒"无关，
     * 早触发、准点、晚触发都只影响这一次，不会影响下一次排在哪天。
     *
     * 末尾的补推循环处理「关机 / 深度休眠几天后才响」：只加一天仍可能落在过去，
     * AlarmManager 会立刻再触发 → 连发。所以一直加天直到落在 nowMs 之后。
     *
     * 用日历加法（`add(Calendar.DAY_OF_MONTH, n)`）而不是 `+ 86400000L`：跨月、跨年、
     * 夏令时都要落在"同一钟点"，硬加毫秒数在夏令时切换日会偏一小时。
     *
     * @param firedAtMs 这次本该响的时刻（毫秒）。老版本排下的闹钟没有这个 extra，会是 0L，
     *   调用方应先用 [nextTrigger] 兜底，不要直接把 0L 传进来。
     * @param plusDays 往后推几天；`<= 0` 一律按 1 处理（不允许推出"还是今天"）
     * @param nowMs 当前时刻；带默认值是为了单测能注入固定时间
     * @return 严格大于 nowMs 的下一次触发时刻
     */
    internal fun nextAfterFire(
        firedAtMs: Long,
        plusDays: Int,
        nowMs: Long = System.currentTimeMillis()
    ): Long {
        val cal = Calendar.getInstance().apply {
            timeInMillis = firedAtMs
            add(Calendar.DAY_OF_MONTH, if (plusDays > 0) plusDays else 1)
        }
        var guard = 0
        while (cal.timeInMillis <= nowMs && guard < MAX_CATCH_UP_DAYS) {
            cal.add(Calendar.DAY_OF_MONTH, 1)
            guard++
        }
        return cal.timeInMillis
    }

    /**
     * 把一个**已经算好的触发时刻**放进系统闹钟。
     *
     * 与 [scheduleSlot] 的分工：这里不碰"现在几点"，只负责放进去 + 把应响时刻带上。
     * 任何 `System.currentTimeMillis()` 都不该出现在这个函数里 —— 它一旦从"现在"重算，
     * 携带过来的应响时刻就白带了，早触发的 ROM 又会让同一天响两次。
     *
     * @param trigger 触发时刻（毫秒，绝对墙钟）
     * @param slot 槽位标签（"main" / "spare"），只用于日志区分
     */
    private fun scheduleSlotAt(
        am: AlarmManager,
        ctx: Context,
        direction: Int,
        reqCode: Int,
        trigger: Long,
        canExact: Boolean,
        slot: String
    ) {
        val pi = pendingIntent(ctx, direction, reqCode, trigger)
        if (canExact) {
            am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, trigger, pi)
        } else {
            // 没有精准闹钟权限，退而求其次（可能会有几分钟偏差）
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, trigger, pi)
        }
        // 日志里的 at h:m 从 trigger 反算：前缀 "scheduled dir=… at h:m exact=…" 是外部脚本的
        // 取证接口，格式一个字都不许变（slot=… 只允许在末尾追加）。
        val clock = Calendar.getInstance().apply { timeInMillis = trigger }
        val hour = clock.get(Calendar.HOUR_OF_DAY)
        val minute = clock.get(Calendar.MINUTE)
        Log.i(TAG, "scheduled dir=$direction at $hour:$minute exact=$canExact slot=$slot")
    }

    /**
     * 排一个槽位（主 / 备用共用同一套精准降级判断）：从"钟点 + 天数偏移"算出时刻再交给
     * [scheduleSlotAt]。
     *
     * 两个槽位必须有**各自独立**的 requestCode：同一个 requestCode 会让后一次
     * `PendingIntent.getBroadcast` 覆盖前一次，等于只排了一个闹钟，兜底就白做了。
     * 反过来，每次 `schedule()` 用同一个 requestCode 覆盖自己那个槽位，
     * 所以稳态下不会堆出越来越多的闹钟。
     *
     * 这个函数的 9 个形参及其顺序被静态守卫按实参位置钉着（plusDays 在第 7 位、
     * slot 标签在第 9 位），不要为了少传参数去改签名。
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
        scheduleSlotAt(am, ctx, direction, reqCode, nextTrigger(hour, minute, plusDays), canExact, slot)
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
        // 所以正常情况下不会多响一次；主槽位响完 rescheduleAfterFire() 会把它一起重排掉。
        scheduleSlot(am, ctx, direction, spareReq, hour, minute, 1, canExact, "spare")
    }

    fun reschedule(ctx: Context, direction: Int) {
        if (direction == DIR_WORK) {
            val (h, m) = Prefs.getWorkTime(ctx); schedule(ctx, DIR_WORK, h, m)
        } else {
            val (h, m) = Prefs.getHomeTime(ctx); schedule(ctx, DIR_HOME, h, m)
        }
    }

    /**
     * 响过之后把两个槽位重新排好（[com.example.commutetraffic.AlarmReceiver] 的 finally 调它）。
     *
     * 与 [reschedule] 只差一点：主槽位的时刻不是从"现在"算，而是从**这次本该响的时刻**
     * （`firedAtMs`）往后推一天。早触发的 ROM 因此不会把主槽位排成"20 秒后再响一次"，
     * 同一天只会响一次。
     *
     * 先比一下钟点不是多余的小心：用户可能在这中间把提醒时间改了（23:25 → 07:30）。
     * 那种情况必须从"现在"重算，否则下一次会被排到"明天 07:30"，把今天 07:30 白丢一天。
     *
     * @param firedAtMs 这次本该响的时刻。老版本排下的闹钟没有这个 extra，传进来是 0L，
     *   会走"从现在就重算"那条分支。
     */
    fun rescheduleAfterFire(ctx: Context, direction: Int, firedAtMs: Long) {
        val (hour, minute) =
            if (direction == DIR_WORK) Prefs.getWorkTime(ctx) else Prefs.getHomeTime(ctx)
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        // 与 schedule() 同一套判断：不许出现"主槽位精准、备用槽位降级"的不一致
        val canExact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || am.canScheduleExactAlarms()
        val mainReq = if (direction == DIR_WORK) REQ_WORK else REQ_HOME
        val spareReq = if (direction == DIR_WORK) REQ_WORK_SPARE else REQ_HOME_SPARE

        // 应响时刻的钟点是否还等于当前的提醒时间 —— 不等就说明用户改过时间（或 extra 缺失）
        val firedClock = Calendar.getInstance().apply { timeInMillis = firedAtMs }
        val sameClock = firedAtMs > 0L &&
            firedClock.get(Calendar.HOUR_OF_DAY) == hour &&
            firedClock.get(Calendar.MINUTE) == minute

        val mainTrigger =
            if (sameClock) nextAfterFire(firedAtMs, 1) else nextTrigger(hour, minute, 0)
        // 备用槽位永远排在主槽位之后一天（同一钟点）：常态下不会多响一次，
        // 只在主槽位没排上时兜底。这里从 mainTrigger 推，不再看 firedAtMs。
        val spareTrigger = nextAfterFire(mainTrigger, 1)

        scheduleSlotAt(am, ctx, direction, mainReq, mainTrigger, canExact, "main")
        scheduleSlotAt(am, ctx, direction, spareReq, spareTrigger, canExact, "spare")
    }

    fun scheduleAll(ctx: Context) {
        reschedule(ctx, DIR_WORK)
        reschedule(ctx, DIR_HOME)
    }
}
