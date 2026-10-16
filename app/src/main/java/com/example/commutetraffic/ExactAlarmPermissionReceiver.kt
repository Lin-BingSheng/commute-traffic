package com.example.commutetraffic

import android.app.AlarmManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import com.example.commutetraffic.util.Prefs
import com.example.commutetraffic.util.ScheduleUtils

/**
 * 监听系统广播「精准闹钟权限状态变化」：即使用户没回到 App，权限刚被授予时也能
 * 立刻把之前降级排的非精准闹钟重排成精准闹钟，形成闭环。
 */
class ExactAlarmPermissionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        // 该广播仅在 Android 12(31)+ 存在，低版本直接忽略
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        if (intent.action != AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED) return

        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val granted = am.canScheduleExactAlarms()
        Prefs.setExactAlarmGranted(context, granted)
        // 权限刚被授予，重排两个方向，把降级闹钟覆盖为精准闹钟
        if (granted) ScheduleUtils.scheduleAll(context)
    }
}
