package com.example.commutetraffic

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import com.example.commutetraffic.data.RouteStore
import com.example.commutetraffic.model.DIR_WORK
import com.example.commutetraffic.net.AmapClient
import com.example.commutetraffic.util.NotificationHelper
import com.example.commutetraffic.util.ScheduleUtils

class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val direction = intent.getIntExtra("direction", DIR_WORK)
        // 网络请求必须放子线程，结果回来再发通知
        Thread {
            val routes = RouteStore.load(context).filter { it.direction == direction }
            val results = if (routes.isEmpty()) emptyList() else AmapClient.evaluate(context, routes)
            Handler(Looper.getMainLooper()).post {
                NotificationHelper.notifyDirection(context, direction, results)
            }
            // 排好下一次（AlarmManager 的闹钟不跨天，需要每天续上）
            ScheduleUtils.reschedule(context, direction)
        }.start()
    }
}
