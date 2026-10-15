package com.example.commutetraffic

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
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
        // 进入就排好两个方向的闹钟（已排过也无妨，会覆盖）
        ScheduleUtils.scheduleAll(this)
    }

    override fun onResume() {
        super.onResume()
        refreshLists()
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
}
