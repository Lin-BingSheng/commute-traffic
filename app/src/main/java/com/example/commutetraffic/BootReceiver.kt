package com.example.commutetraffic

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.example.commutetraffic.util.ScheduleUtils

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        if (action == Intent.ACTION_BOOT_COMPLETED || action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            // 开机 / 应用更新后，把两个方向的闹钟重新排上
            ScheduleUtils.scheduleAll(context)
        }
    }
}
