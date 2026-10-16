package com.example.commutetraffic

import android.Manifest
import android.app.AlarmManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.Log
import android.widget.TimePicker
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.example.commutetraffic.data.RouteStore
import com.example.commutetraffic.databinding.ActivityMainBinding
import com.example.commutetraffic.databinding.ItemRouteBinding
import com.example.commutetraffic.model.DIR_HOME
import com.example.commutetraffic.model.DIR_WORK
import com.example.commutetraffic.model.Route
import com.example.commutetraffic.util.Prefs
import com.example.commutetraffic.util.ScheduleUtils

class MainActivity : AppCompatActivity() {
    private lateinit var binding: ActivityMainBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.btnSettings.setOnClickListener { openSettings() }
        binding.addWork.setOnClickListener { openEdit(DIR_WORK) }
        binding.addHome.setOnClickListener { openEdit(DIR_HOME) }
        binding.lookWork.setOnClickListener { RouteDetailActivity.start(this, DIR_WORK) }
        binding.lookHome.setOnClickListener { RouteDetailActivity.start(this, DIR_HOME) }

        requestNotifyPermission()
        // 精准闹钟在 Android 13+ 默认是拒绝的，未授权时引导用户去系统设置打开（只提示一次）
        maybeRequestExactAlarm()
        // 进入就排好两个方向的闹钟（已排过也无妨，会覆盖）
        ScheduleUtils.scheduleAll(this)
    }

    override fun onResume() {
        super.onResume()
        refreshLists()
        // 从设置页回来后复检：若权限刚被授予，把之前降级排的非精准闹钟覆盖成精准
        syncExactAlarmState()
    }

    private fun refreshLists() {
        val routes = RouteStore.load(this)
        fillContainer(binding.workContainer, routes.filter { it.direction == DIR_WORK })
        fillContainer(binding.homeContainer, routes.filter { it.direction == DIR_HOME })
    }

    private fun fillContainer(container: android.widget.LinearLayout, list: List<Route>) {
        container.removeAllViews()
        if (list.isEmpty()) {
            val tv = android.widget.TextView(this).apply {
                text = getString(R.string.empty_routes)
                setPadding(0, 8, 0, 8)
            }
            container.addView(tv)
            return
        }
        for (r in list) {
            val ib = ItemRouteBinding.inflate(layoutInflater)
            ib.routeName.text = r.name
            ib.routePath.text = "${r.originText} → ${r.destText}"
            ib.root.setOnClickListener { openEdit(r.direction, r.id) }
            ib.btnDelete.setOnClickListener {
                RouteStore.remove(this, r.id)
                refreshLists()
            }
            container.addView(ib.root)
        }
    }

    private fun openEdit(direction: Int, id: String? = null) {
        val intent = android.content.Intent(this, RouteEditActivity::class.java)
        intent.putExtra("direction", direction)
        id?.let { intent.putExtra("route_id", it) }
        startActivity(intent)
    }

    private fun requestNotifyPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                ActivityCompat.requestPermissions(
                    this,
                    arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                    1
                )
            }
        }
    }

    private fun openSettings() {
        val (wh, wm) = Prefs.getWorkTime(this)
        val (hh, hm) = Prefs.getHomeTime(this)
        AlertDialog.Builder(this)
            .setTitle("通勤时间")
            .setMessage("上班：${fmt(wh, wm)}\n下班：${fmt(hh, hm)}\n\n分别点下面的按钮设置时间")
            .setPositiveButton("设置上班") { _, _ ->
                pickTime(wh, wm) { h, m ->
                    Prefs.setWorkTime(this, h, m)
                    ScheduleUtils.reschedule(this, DIR_WORK)
                    openSettings()
                }
            }
            .setNegativeButton("设置下班") { _, _ ->
                pickTime(hh, hm) { h, m ->
                    Prefs.setHomeTime(this, h, m)
                    ScheduleUtils.reschedule(this, DIR_HOME)
                    openSettings()
                }
            }
            .setNeutralButton("关闭", null)
            .show()
    }

    private fun pickTime(h: Int, m: Int, cb: (Int, Int) -> Unit) {
        val dialog = android.app.TimePickerDialog(
            this,
            { _: TimePicker, hh, mm -> cb(hh, mm) },
            h, m, true
        )
        dialog.show()
    }

    private fun fmt(h: Int, m: Int) = "%02d:%02d".format(h, m)

    // Android 12(31) 起才有精准闹钟概念；低版本视为始终可用，避免调用不存在的方法崩溃
    private fun exactAlarmManager(): AlarmManager =
        getSystemService(Context.ALARM_SERVICE) as AlarmManager

    // 进入时检查并（首次）引导授权；用户拒绝后不再重复弹窗
    private fun maybeRequestExactAlarm() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        val granted = exactAlarmManager().canScheduleExactAlarms()
        // 先落盘当前状态，供 onResume 对比"是否刚从拒绝变成已授权"
        Prefs.setExactAlarmGranted(this, granted)
        if (granted) return
        if (Prefs.isExactAlarmPrompted(this)) return
        // 标记已引导，避免用户明确拒绝后每次进 App 都被打扰
        Prefs.setExactAlarmPrompted(this, true)
        showExactAlarmDialog()
    }

    private fun showExactAlarmDialog() {
        AlertDialog.Builder(this)
            .setTitle(R.string.exact_alarm_dialog_title)
            .setMessage(R.string.exact_alarm_dialog_message)
            .setPositiveButton(R.string.exact_alarm_dialog_confirm) { _, _ ->
                openExactAlarmSettings()
            }
            .setNegativeButton(R.string.exact_alarm_dialog_later, null)
            .show()
    }

    private fun openExactAlarmSettings() {
        try {
            startActivity(
                Intent(
                    Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                    Uri.parse("package:$packageName")
                )
            )
        } catch (e: Exception) {
            // 个别 ROM 没有这个设置页，跳转失败不能崩溃
            Log.w(TAG, "无法打开精准闹钟设置页", e)
        }
    }

    // 权限状态闭环：检测到"上次未授权、这次已授权"就重排，把降级闹钟升级为精准闹钟
    private fun syncExactAlarmState() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        val granted = exactAlarmManager().canScheduleExactAlarms()
        val lastKnown = Prefs.isExactAlarmGranted(this)
        if (granted && !lastKnown) {
            ScheduleUtils.scheduleAll(this)
        }
        Prefs.setExactAlarmGranted(this, granted)
    }

    companion object {
        private const val TAG = "MainActivity"
    }
}
