package com.example.commutetraffic.util

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.appcompat.app.AppCompatActivity

/**
 * 系统设置跳转，从 MainActivity 迁出，供主页状态条与设置页共用。
 */
object SystemSettings {

    /** 跳应用通知设置页；个别 ROM 没有该页时退回应用详情页。 */
    fun openAppNotificationSettings(activity: AppCompatActivity) {
        val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, activity.packageName)
        try {
            activity.startActivity(intent)
        } catch (e: Exception) {
            // 个别 ROM 没有「应用通知」这一页；退回应用详情页，用户至少能自己找到通知开关。
            Log.w(TAG, "无法打开应用通知设置页，退回应用详情页", e)
            activity.startActivity(
                Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:${activity.packageName}")
                )
            )
        }
    }

    /**
     * 跳精准闹钟设置页（API>=31）。低版本无此概念，调用方不应在 API<31 时调用本方法。
     */
    fun openExactAlarmSettings(activity: AppCompatActivity) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        try {
            activity.startActivity(
                Intent(
                    Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                    Uri.parse("package:${activity.packageName}")
                )
            )
        } catch (e: Exception) {
            // 个别 ROM 没有这个设置页，跳转失败不能崩溃
            Log.w(TAG, "无法打开精准闹钟设置页", e)
        }
    }

    private const val TAG = "SystemSettings"
}
