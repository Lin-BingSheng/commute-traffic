package com.example.commutetraffic

import android.app.AlarmManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.example.commutetraffic.model.DIR_HOME
import com.example.commutetraffic.model.DIR_WORK
import com.example.commutetraffic.model.RemindMode
import com.example.commutetraffic.net.AmapClient
import com.example.commutetraffic.util.NotificationHelper
import com.example.commutetraffic.util.Prefs
import com.example.commutetraffic.util.ScheduleUtils
import com.example.commutetraffic.util.SettingsDialogs
import com.example.commutetraffic.util.SystemSettings
import com.example.commutetraffic.util.TrafficUtils
import java.util.Locale

/**
 * 设置主页：把原先平铺的 AlertDialog 列表改造成带分组的设置页
 * （ScrollView + 分组卡片 + 复用现有弹窗 / TimePickerDialog）。不引入 AndroidX Preference。
 *
 * 四个分组：提醒设置 / 高德 Key / 通知与权限 / 关于。
 * 每个设置项右侧 summary 显示当前值/状态；提醒日下钻到 [ReminderDayActivity]、
 * 隐私说明下钻到 [AboutActivity]、时间/Key 弹对应弹窗、通知/精确闹钟显示状态并跳系统设置。
 */
class SettingsActivity : AppCompatActivity() {

    // 需要在 onResume / 弹窗关闭后刷新的视图引用
    private var modeSummary: TextView? = null
    private var workTimeSummary: TextView? = null
    private var homeTimeSummary: TextView? = null
    private var amapKeySummary: TextView? = null
    private var mapKeySummary: TextView? = null
    private var notifEnd: TextView? = null
    private var exactAlarmEnd: TextView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)

        findViewById<View>(R.id.btnBack).setOnClickListener { finish() }

        buildReminderGroup()
        buildKeysGroup()
        buildNotifGroup()
        buildAboutGroup()
    }

    override fun onResume() {
        super.onResume()
        refreshSummaries()
    }

    /** 提醒设置：提醒日（下钻）/ 上班时间 / 下班时间。 */
    private fun buildReminderGroup() {
        val container = findViewById<android.view.ViewGroup>(R.id.containerReminder)
        // 提醒日：下钻到 ReminderDayActivity，summary 显示当前模式
        val remind = addItem(container, R.string.settings_remind_mode, showArrow = true) {
            startActivity(Intent(this, ReminderDayActivity::class.java))
        }
        modeSummary = remind.findViewById(R.id.tvItemSummary)

        // 上班时间：TimePickerDialog，保存后 reschedule(DIR_WORK)
        val work = addItem(container, R.string.settings_work_time_label, showArrow = true) {
            val (h, m) = Prefs.getWorkTime(this)
            SettingsDialogs.pickTime(this, h, m) { nh, nm ->
                Prefs.setWorkTime(this, nh, nm)
                ScheduleUtils.reschedule(this, DIR_WORK)
                refreshSummaries()
            }
        }
        workTimeSummary = work.findViewById(R.id.tvItemSummary)

        // 下班时间：TimePickerDialog，保存后 reschedule(DIR_HOME)
        val home = addItem(container, R.string.settings_home_time_label, showArrow = true) {
            val (h, m) = Prefs.getHomeTime(this)
            SettingsDialogs.pickTime(this, h, m) { nh, nm ->
                Prefs.setHomeTime(this, nh, nm)
                ScheduleUtils.reschedule(this, DIR_HOME)
                refreshSummaries()
            }
        }
        homeTimeSummary = home.findViewById(R.id.tvItemSummary)

        hideLastDivider(container)
    }

    /** 高德 Key：Web 服务 Key / Android 平台 Key，各自弹对应弹窗。 */
    private fun buildKeysGroup() {
        val container = findViewById<android.view.ViewGroup>(R.id.containerKeys)
        val amap = addItem(container, R.string.settings_amap_key, showArrow = true) {
            SettingsDialogs.showAmapKeyDialog(this) { refreshSummaries() }
        }
        amapKeySummary = amap.findViewById(R.id.tvItemSummary)

        val mapKey = addItem(container, R.string.settings_map_key, showArrow = true) {
            SettingsDialogs.showMapKeyDialog(this) { refreshSummaries() }
        }
        mapKeySummary = mapKey.findViewById(R.id.tvItemSummary)

        // 申请 Key 引导：只讲步骤与复制包名/SHA1，不代申请
        addItem(container, R.string.settings_key_guide, showArrow = true) {
            SettingsDialogs.showKeyGuideDialog(this)
        }

        hideLastDivider(container)
    }

    /** 通知与权限：通知权限 / 精确闹钟权限，显示状态并跳系统设置。 */
    private fun buildNotifGroup() {
        val container = findViewById<android.view.ViewGroup>(R.id.containerNotif)
        // 通知权限：始终可点（权限入口），未授权时跳系统通知设置
        val notif = addItem(container, R.string.settings_notif_permission, showArrow = false) {
            SystemSettings.openAppNotificationSettings(this)
        }
        notifEnd = notif.findViewById(R.id.tvItemEnd)

        // 精确闹钟权限：API>=31 才可点并跳设置；低版本显示「已开启」且不提供跳转
        val canUseExactApi = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
        val exact = addItem(
            container,
            R.string.settings_exact_alarm_permission,
            showArrow = false,
            clickable = canUseExactApi
        ) {
            SystemSettings.openExactAlarmSettings(this)
        }
        exactAlarmEnd = exact.findViewById(R.id.tvItemEnd)

        hideLastDivider(container)
    }

    /** 关于：隐私说明（下钻）/ 版本号（静态展示）。 */
    private fun buildAboutGroup() {
        val container = findViewById<android.view.ViewGroup>(R.id.containerAbout)
        addItem(container, R.string.settings_about_privacy, showArrow = true) {
            startActivity(Intent(this, AboutActivity::class.java))
        }
        // 版本号：静态展示，不可点
        val version = addItem(container, R.string.settings_about_version, showArrow = false, clickable = false)
        version.findViewById<TextView>(R.id.tvItemEnd).apply {
            text = BuildConfig.VERSION_NAME
            visibility = View.VISIBLE
        }

        hideLastDivider(container)
    }

    /**
     * 往容器里加一行设置项（复用 item_setting.xml）。
     * [showArrow]=true 显示右侧箭头（可下钻/可弹窗），[showArrow]=false 显示右侧状态文字；
     * [clickable]=false 时去掉点击态与箭头（如版本号）。
     */
    private fun addItem(
        container: android.view.ViewGroup,
        titleRes: Int,
        showArrow: Boolean,
        clickable: Boolean = true,
        onClick: (() -> Unit)? = null
    ): View {
        val v = LayoutInflater.from(this).inflate(R.layout.item_setting, container, false)
        val row = v.findViewById<View>(R.id.itemRow)
        v.findViewById<TextView>(R.id.tvItemTitle).setText(titleRes)

        val arrow = v.findViewById<ImageView>(R.id.ivItemArrow)
        val end = v.findViewById<TextView>(R.id.tvItemEnd)
        if (showArrow) {
            arrow.visibility = View.VISIBLE
            end.visibility = View.GONE
        } else {
            arrow.visibility = View.GONE
            end.visibility = View.VISIBLE
        }

        if (clickable && onClick != null) {
            row.setOnClickListener { onClick() }
            row.isClickable = true
            row.isFocusable = true
        } else {
            row.isClickable = false
            row.isFocusable = false
            row.background = null
        }
        container.addView(v)
        return v
    }

    /** 每个分组只有最后一行不需要底部分隔线。 */
    private fun hideLastDivider(container: android.view.ViewGroup) {
        val last = container.getChildAt(container.childCount - 1) ?: return
        last.findViewById<View>(R.id.itemDivider)?.visibility = View.GONE
    }

    /** 刷新所有带状态的设置项（onResume 与弹窗关闭后都会调用）。 */
    private fun refreshSummaries() {
        // 提醒日模式
        val mode = runCatching { RemindMode.valueOf(Prefs.getRemindMode(this)) }
            .getOrDefault(RemindMode.STATUTORY_WORKDAY)
        val modeRes = when (mode) {
            RemindMode.STATUTORY_WORKDAY -> R.string.remind_mode_statutory
            RemindMode.CUSTOM_WEEKDAYS -> R.string.remind_mode_custom
            RemindMode.EVERY_DAY -> R.string.remind_mode_every
        }
        modeSummary?.setText(modeRes)

        // 上/下班时间
        val (wh, wm) = Prefs.getWorkTime(this)
        workTimeSummary?.text = fmt(wh, wm)
        val (hh, hm) = Prefs.getHomeTime(this)
        homeTimeSummary?.text = fmt(hh, hm)

        // 高德 Web 服务 Key（生效值，掩码）
        val amapEffective = AmapClient.resolveKey(this)
        amapKeySummary?.text = if (amapEffective.isNotBlank())
            getString(R.string.key_status_configured, TrafficUtils.maskKey(amapEffective))
        else
            getString(R.string.amap_key_current_none)

        // 高德 Android 平台 Key
        val mapKey = Prefs.getAmapAndroidKey(this)
        mapKeySummary?.text = if (mapKey.isNotBlank())
            getString(R.string.map_key_current, TrafficUtils.maskKey(mapKey))
        else
            getString(R.string.map_key_current_none)

        // 通知权限
        val notifGranted = NotificationHelper.canPostNotifications(this)
        notifEnd?.setText(if (notifGranted) R.string.status_granted else R.string.status_not_granted)

        // 精确闹钟权限
        val exactGranted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
            (getSystemService(Context.ALARM_SERVICE) as AlarmManager).canScheduleExactAlarms()
        else true
        exactAlarmEnd?.setText(if (exactGranted) R.string.status_enabled else R.string.status_disabled)
    }

    /** HH:mm（24 小时制，与主页/通知里的写法保持一致）。 */
    private fun fmt(h: Int, m: Int): String = "%02d:%02d".format(Locale.getDefault(), h, m)
}
