package com.example.commutetraffic.util

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import com.example.commutetraffic.R
import com.example.commutetraffic.RouteDetailActivity
import com.example.commutetraffic.model.RouteTraffic
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object NotificationHelper {
    const val CHANNEL_ID = "commute_traffic"
    const val NOTIF_ID_BASE = 2000

    fun ensureChannel(ctx: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val mgr = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (mgr.getNotificationChannel(CHANNEL_ID) == null) {
                val ch = NotificationChannel(
                    CHANNEL_ID,
                    ctx.getString(R.string.notif_channel_name),
                    NotificationManager.IMPORTANCE_HIGH
                )
                ch.description = ctx.getString(R.string.notif_channel_desc)
                mgr.createNotificationChannel(ch)
            }
        }
    }

    fun notifyDirection(ctx: Context, direction: Int, results: List<RouteTraffic>) {
        ensureChannel(ctx)

        // 查询时间在展示层生成后传入纯函数（保证纯函数可测、可镜像）
        val timeLabel = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())
        // 四槽位文案由纯函数生成（与详情页/Node 一致）
        val content = TrafficUtils.buildNotificationContent(direction, results, timeLabel)

        // 降级（真实失败回退 mock）：标题前缀 ⚠️ + 展开态末行追加提示，不挡结论
        val anyDegraded = results.any { it.degraded }
        val title = if (anyDegraded) "⚠️${content.title}" else content.title
        val bigText =
            if (anyDegraded) content.bigText + "\n" + ctx.getString(R.string.degraded_hint)
            else content.bigText

        val intent = Intent(ctx, RouteDetailActivity::class.java).apply {
            putExtra("direction", direction)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pi = PendingIntent.getActivity(
            ctx, direction, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or
                (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0)
        )

        val builder = NotificationCompat.Builder(ctx, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            // 有意**不调 setSubText**：Android 12+ 会把 subText 与 title 挤在同一行、再叠加系统时间标签，
            // title 的可用宽度被切掉一大半 —— 上一版「🔴 23分 · 银河SOHO线」就是这样被截成
            // 「🔴 23分 · ...」，用户完全不知道是哪条路线。停用 subText 把整条宽度让给 title
            //（title 已改为「路线名优先」）。代价：通知头部不再显示「上班路况 · 15:08」，
            // 方向看路线名即可，时间由系统自身的通知时间兜底。见 TrafficUtils.buildNotificationContent。
            .setContentText(content.contentText)
            .setStyle(NotificationCompat.BigTextStyle().bigText(bigText))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(pi)
            .setAutoCancel(true)

        val mgr = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        mgr.notify(NOTIF_ID_BASE + direction, builder.build())
    }

    /**
     * 撤掉某个方向已经挂在通知栏里的那条通知。
     *
     * 为什么需要：用户把某个方向的候选路线删光以后，通知栏里可能还留着昨天到点推的那条。
     * 那条点进去是详情页，而详情页此刻只会说「这个方向还没有候选路线，先去主页添加」——
     * 等于一条挂在通知栏上的空页入口，而且它自己不会消失（不会自动过期，用户不点就一直在）。
     * 所以「0 条候选路线」那条路径上要主动撤一次。
     *
     * 不调 ensureChannel：撤通知跟渠道无关。为了撤一条旧通知去建一个渠道，
     * 只会在系统设置里平白多出一个空渠道，用户还以为是垃圾推送开了口子。
     */
    fun cancelDirection(ctx: Context, direction: Int) {
        val mgr = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        mgr.cancel(NOTIF_ID_BASE + direction)
    }
}
