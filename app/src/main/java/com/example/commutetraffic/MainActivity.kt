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
import android.view.View
import android.widget.EditText
import android.widget.TextView
import android.widget.TimePicker
import android.widget.Toast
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
import com.example.commutetraffic.net.AmapClient
import com.example.commutetraffic.util.AmapSdk
import com.example.commutetraffic.util.Prefs
import com.example.commutetraffic.util.RouteMirror
import com.example.commutetraffic.util.ScheduleUtils
import com.example.commutetraffic.util.TrafficUtils

class MainActivity : AppCompatActivity() {
    private lateinit var binding: ActivityMainBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.btnSettings.setOnClickListener { openSettings() }
        binding.tvKeyStatus.setOnClickListener { openAmapKeyDialog() }
        binding.addWork.setOnClickListener { openEdit(DIR_WORK) }
        binding.addHome.setOnClickListener { openEdit(DIR_HOME) }
        binding.mirrorFromWork.setOnClickListener { mirrorWorkToHome() }
        binding.lookWork.setOnClickListener { RouteDetailActivity.start(this, DIR_WORK) }
        binding.lookHome.setOnClickListener { RouteDetailActivity.start(this, DIR_HOME) }

        requestNotifyPermission()
        // 首次启动先问地图隐私（高德 SDK 的硬性要求）。它自己是一个对话框，
        // 如果在同一次 onCreate 里再弹「精准闹钟」的，两个框会叠在一起 —— 所以让位一次，
        // 精准闹钟的引导下次启动再弹（它不影响本次排程，只是延后提示）。
        val privacyDialogShown = maybeShowPrivacyDialog()
        if (!privacyDialogShown) maybeRequestExactAlarm()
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
        refreshKeyStatus()
        val routes = RouteStore.load(this)
        val workRoutes = routes.filter { it.direction == DIR_WORK }
        fillContainer(binding.workContainer, workRoutes)
        fillContainer(binding.homeContainer, routes.filter { it.direction == DIR_HOME })
        // 上班侧一条都没有时，「反向复制」没有输入，露出来只会让人困惑
        binding.mirrorFromWork.visibility = if (workRoutes.isEmpty()) View.GONE else View.VISIBLE
    }

    /**
     * 从上班路线一键生成下班路线（快照复制，点一次生成一次）。
     *
     * 已被下班侧覆盖的会跳过：判重键是坐标（无坐标时退回文字），见 RouteMirror.mirror。
     * 写入用一次 save 而不是循环 add —— add 每次都要重新 load + save 全量列表，
     * 批量时既慢又多写好几遍 SharedPreferences。
     */
    private fun mirrorWorkToHome() {
        val routes = RouteStore.load(this)
        val workRoutes = routes.filter { it.direction == DIR_WORK }
        val homeRoutes = routes.filter { it.direction == DIR_HOME }

        // RouteStore.nextId() = "r_" + 毫秒，同批调用会撞出同一个 id（之后 update/remove 会命中错条目）。
        // 这里用「时间戳 + 批内序号」，既保持可读的 r_ 前缀，又保证同批唯一。
        val stamp = System.currentTimeMillis()
        var seq = 0
        val added = RouteMirror.mirror(workRoutes, homeRoutes, DIR_HOME) { "r_${stamp}_${seq++}" }

        if (added.isEmpty()) {
            Toast.makeText(this, R.string.mirror_none, Toast.LENGTH_SHORT).show()
            return
        }
        // 一次性写入：routes 是 load 出来的新列表，refreshLists 之前不会再被复用
        RouteStore.save(this, routes + added)
        Toast.makeText(this, getString(R.string.mirror_done, added.size), Toast.LENGTH_SHORT).show()
        refreshLists()
    }

    /**
     * 主页 Key 状态：
     * - 未配置 -> 醒目红色提示「当前显示的是模拟数据」，点击可直接进入填写
     * - 已配置 -> 低调灰色显示掩码后的 Key（前 4 后 4，绝不显示完整 Key）
     */
    private fun refreshKeyStatus() {
        val key = AmapClient.resolveKey(this)
        binding.tvKeyStatus.visibility = View.VISIBLE
        if (key.isBlank()) {
            binding.tvKeyStatus.text = getString(R.string.no_key)
            // 文字用 *_text 深色，不要用 status_jam 的亮红（浅底上对比度不足）
            binding.tvKeyStatus.setTextColor(ContextCompat.getColor(this, R.color.status_jam_text))
        } else {
            binding.tvKeyStatus.text = getString(R.string.key_status_configured, TrafficUtils.maskKey(key))
            binding.tvKeyStatus.setTextColor(ContextCompat.getColor(this, R.color.status_unknown_text))
        }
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

    /**
     * 设置入口。AlertDialog 最多只有 正/负/中 三个按钮，而这里需要 4 个入口
     * （上班时间 / 下班时间 / 高德 Key / 地图 Key），故改用列表选择（setItems）+「关闭」负按钮。
     */
    private fun openSettings() {
        val (wh, wm) = Prefs.getWorkTime(this)
        val (hh, hm) = Prefs.getHomeTime(this)
        val items = arrayOf(
            getString(R.string.settings_work_time, fmt(wh, wm)),
            getString(R.string.settings_home_time, fmt(hh, hm)),
            getString(R.string.settings_amap_key),
            getString(R.string.settings_map_key)
        )
        AlertDialog.Builder(this)
            .setTitle(R.string.settings_title)
            .setItems(items) { _, which ->
                when (which) {
                    0 -> pickTime(wh, wm) { h, m ->
                        Prefs.setWorkTime(this, h, m)
                        ScheduleUtils.reschedule(this, DIR_WORK)
                        openSettings()
                    }
                    1 -> pickTime(hh, hm) { h, m ->
                        Prefs.setHomeTime(this, h, m)
                        ScheduleUtils.reschedule(this, DIR_HOME)
                        openSettings()
                    }
                    2 -> openAmapKeyDialog()
                    3 -> openMapKeyDialog()
                }
            }
            .setNegativeButton(R.string.settings_close, null)
            .show()
    }

    /**
     * 高德 Key 填写弹窗：
     * - 「当前」显示的是**生效值**（`AmapClient.resolveKey`：App 内填的优先，否则用编译期注入的），
     *   与主页状态条口径一致；两者不同源时会显式标注「来自编译期注入，清空后仍会使用它」，
     *   避免用户清空后主页仍显示已配置而产生困惑。
     * - 输入框留空保存 = 不改动；「清空」只清 App 内那份，回到编译期注入值或模拟数据。
     */
    private fun openAmapKeyDialog() {
        val view = layoutInflater.inflate(R.layout.dialog_amap_key, null)
        val tvCurrent = view.findViewById<TextView>(R.id.tvCurrentKey)
        val etKey = view.findViewById<EditText>(R.id.etKey)

        val appKey = Prefs.getAmapKey(this)
        val effectiveKey = AmapClient.resolveKey(this)
        tvCurrent.text = when {
            appKey.isNotBlank() ->
                getString(R.string.amap_key_current, TrafficUtils.maskKey(appKey))
            effectiveKey.isNotBlank() ->
                getString(R.string.amap_key_current_injected, TrafficUtils.maskKey(effectiveKey))
            else -> getString(R.string.amap_key_current_none)
        }

        AlertDialog.Builder(this)
            .setTitle(R.string.amap_key_title)
            .setView(view)
            .setPositiveButton(R.string.amap_key_save) { _, _ ->
                val typed = etKey.text.toString().trim()
                if (typed.isEmpty()) {
                    Toast.makeText(this, R.string.amap_key_unchanged, Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                Prefs.setAmapKey(this, typed)
                Toast.makeText(
                    this,
                    getString(R.string.amap_key_saved, TrafficUtils.maskKey(typed)),
                    Toast.LENGTH_LONG
                ).show()
                refreshKeyStatus()
            }
            .setNeutralButton(R.string.amap_key_clear) { _, _ ->
                Prefs.setAmapKey(this, "")
                // 清空后仍然生效的 Key 可能来自编译期注入，此时不能说「已改为模拟数据」
                val remaining = AmapClient.resolveKey(this)
                val msg = if (remaining.isNotBlank())
                    getString(R.string.amap_key_cleared_fallback, TrafficUtils.maskKey(remaining))
                else
                    getString(R.string.amap_key_cleared)
                Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                refreshKeyStatus()
            }
            .setNegativeButton(R.string.btn_cancel, null)
            .show()
    }

    /**
     * 地图 Key（Android 平台）填写弹窗。
     *
     * 与 [openAmapKeyDialog] 分开的原因不是洁癖：这两个 Key 的「服务平台」不同
     * （Web 服务 / Android 平台），填错了搜索能用一个地图全黑，说明文字必须各写一套。
     * 这里没有「编译期注入」的兜底值，所以掩码只显示 App 内这一份。
     */
    private fun openMapKeyDialog() {
        val view = layoutInflater.inflate(R.layout.dialog_map_key, null)
        val tvCurrent = view.findViewById<TextView>(R.id.tvMapKeyCurrent)
        val tvHelp = view.findViewById<TextView>(R.id.tvMapKeyHelp)
        val etKey = view.findViewById<EditText>(R.id.etMapKey)

        // 把真实包名填进说明：绑定 Key 时必须原样抄到高德控制台，让用户自己去「设置 → 关于」里找太折腾
        tvHelp.text = getString(R.string.map_key_help, packageName)

        val current = Prefs.getAmapAndroidKey(this)
        tvCurrent.text = if (current.isNotBlank())
            getString(R.string.map_key_current, TrafficUtils.maskKey(current))
        else
            getString(R.string.map_key_current_none)

        AlertDialog.Builder(this)
            .setTitle(R.string.map_key_title)
            .setView(view)
            .setPositiveButton(R.string.map_key_save) { _, _ ->
                val typed = etKey.text.toString().trim()
                if (typed.isEmpty()) {
                    Toast.makeText(this, R.string.map_key_unchanged, Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                Prefs.setAmapAndroidKey(this, typed)
                Toast.makeText(
                    this,
                    getString(R.string.map_key_saved, TrafficUtils.maskKey(typed)),
                    Toast.LENGTH_LONG
                ).show()
            }
            .setNeutralButton(R.string.map_key_clear) { _, _ ->
                Prefs.setAmapAndroidKey(this, "")
                Toast.makeText(this, R.string.map_key_cleared, Toast.LENGTH_LONG).show()
            }
            .setNegativeButton(R.string.btn_cancel, null)
            .show()
    }

    /**
     * 首次启动的高德隐私同意。只弹一次（拒绝也不再打扰，用户可以在选点页重新同意）。
     *
     * 「不同意」的后果只有一条：地图选点不可用；POI 搜索 / 路线规划 / 通知全部照常
     * —— 因为那些走的是 App 自己的 HTTP 请求与本地算法，不经过高德的 SDK。
     *
     * @return 本次是否真的弹了（用于让「精准闹钟」对话框错开，避免两框叠加）
     */
    private fun maybeShowPrivacyDialog(): Boolean {
        if (Prefs.isPrivacyPrompted(this)) return false
        Prefs.setPrivacyPrompted(this, true)
        AlertDialog.Builder(this)
            .setTitle(R.string.privacy_title)
            .setMessage(R.string.privacy_message)
            .setPositiveButton(R.string.privacy_agree) { _, _ ->
                // 落盘 + 立刻把同意状态同步给 SDK（此时还没创建任何地图对象，顺序是安全的）
                AmapSdk.agreePrivacy(this)
            }
            .setNegativeButton(R.string.privacy_disagree) { _, _ ->
                Prefs.setPrivacyAgreed(this, false)
            }
            // 合规弹窗必须明确选一个，不允许点外部/返回键绕过
            .setCancelable(false)
            .show()
        return true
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
