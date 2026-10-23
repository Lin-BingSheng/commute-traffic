package com.example.commutetraffic

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.example.commutetraffic.data.RouteStore
import com.example.commutetraffic.model.DIR_WORK
import com.example.commutetraffic.net.AmapClient
import com.example.commutetraffic.util.NotificationHelper
import com.example.commutetraffic.util.ScheduleUtils

class AlarmReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val direction = intent.getIntExtra("direction", DIR_WORK)

        // 必须 goAsync()：本次广播要发网络请求、耗时数秒。
        // 若直接 return，系统认为广播已处理完，App 在后台又没有活跃组件，会立刻进入
        // cached 状态被 frozen（Android 12+ 的 cached app freezer）。此时子线程的网络
        // 请求会被一起挂起，Handler.post 永远不执行，通知静默丢失 —— 而「不打开 App、
        // 只等通知」正是本 App 的主要使用方式，正好命中冻结条件。
        val pending = goAsync()

        // 网络请求必须放子线程，结果回来再发通知
        Thread {
            try {
                val routes = RouteStore.load(context).filter { it.direction == direction }
                val results =
                    if (routes.isEmpty()) emptyList() else AmapClient.evaluate(context, routes)
                Handler(Looper.getMainLooper()).post {
                    try {
                        NotificationHelper.notifyDirection(context, direction, results)
                    } catch (e: Exception) {
                        Log.e(TAG, "notify failed", e)
                    } finally {
                        pending.finish()
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "alarm handling failed", e)
                pending.finish()
            } finally {
                // 排好下一次（AlarmManager 的闹钟不跨天，需要每天续上）。
                // 放在 finally 里：即使本次取数失败，也必须把明天的闹钟排上，
                // 否则一次异常会让此后所有天的提醒都消失。
                ScheduleUtils.reschedule(context, direction)
            }
        }.start()
    }

    private companion object {
        const val TAG = "AlarmReceiver"
    }
}
