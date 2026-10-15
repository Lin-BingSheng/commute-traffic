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
import com.example.commutetraffic.model.DIR_HOME
import com.example.commutetraffic.model.DIR_WORK
import com.example.commutetraffic.model.RouteTraffic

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
        val title = if (direction == DIR_WORK)
            "🚗 ${ctx.getString(R.string.dir_work)}路况"
        else
            "🚗 ${ctx.getString(R.string.dir_home)}路况"

        val lines = results.map { rt ->
            if (rt.error != null) {
                "⚠️ ${rt.route.name}：获取失败"
            } else {
                val extra = if (rt.extraMin > 0) "（多${rt.extraMin}分）" else ""
                "${TrafficUtils.emoji(rt.worstStatus)} ${rt.route.name} ${rt.durationMin}分·${TrafficUtils.label(rt.worstStatus)}$extra"
            }
        }
        val recommended = TrafficUtils.pickRecommended(results)
        val footer = if (recommended != null)
            "👉 ${ctx.getString(R.string.recommend_prefix)}${recommended.route.name}"
        else ""

        val big = (lines + if (footer.isNotEmpty()) listOf(footer) else emptyList()).joinToString("\n")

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
            .setContentText(lines.firstOrNull() ?: footer)
            .setStyle(NotificationCompat.BigTextStyle().bigText(big))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(pi)
            .setAutoCancel(true)

        val mgr = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        mgr.notify(NOTIF_ID_BASE + direction, builder.build())
    }
}
