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
            .setSubText(content.subText)
            .setContentText(content.contentText)
            .setStyle(NotificationCompat.BigTextStyle().bigText(bigText))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(pi)
            .setAutoCancel(true)

        val mgr = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        mgr.notify(NOTIF_ID_BASE + direction, builder.build())
    }
}
