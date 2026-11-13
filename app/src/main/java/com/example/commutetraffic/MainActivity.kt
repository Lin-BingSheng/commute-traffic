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
import android.text.Spannable
import android.text.SpannableStringBuilder
import android.text.style.RelativeSizeSpan
import android.util.Log
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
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
import com.example.commutetraffic.model.RemindMode
import com.example.commutetraffic.model.Route
import com.example.commutetraffic.net.AmapClient
import com.example.commutetraffic.net.HolidayClient
import com.example.commutetraffic.util.AmapSdk
import com.example.commutetraffic.util.HolidayStore
import com.example.commutetraffic.util.NotificationHelper
import com.example.commutetraffic.util.Prefs
import com.example.commutetraffic.util.RemindPolicy
import com.example.commutetraffic.util.RouteMirror
import com.example.commutetraffic.util.ScheduleUtils
import com.example.commutetraffic.util.TrafficUtils
import java.text.SimpleDateFormat
import java.time.LocalDate
import java.util.Date
import java.util.Locale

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
        // 通知权限 / 渠道 / 精准闹钟开关都可能被用户在系统设置里改掉，每次回来重查一次，
        // 用户在设置页开了权限，返回时这条提示要立刻消失（"改完确实生效了"）
        refreshNotifyState()
        // 上一次提醒落地的三个时刻（设定 / 叫醒 / 通知发出）。闹钟可能刚在后台响过，
        // 所以每次回前台都要重读，不能只在 onCreate 里读一次。
        refreshLastFire()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        // 用户刚在通知权限框里点了允许/拒绝，状态条要马上跟着变，不能等下次进页面
        refreshNotifyState()
    }

    private fun refreshLists() {
        refreshKeyStatus()
        val routes = RouteStore.load(this)
        val workRoutes = routes.filter { it.direction == DIR_WORK }
        val homeRoutes = routes.filter { it.direction == DIR_HOME }
        fillContainer(binding.workContainer, workRoutes)
        fillContainer(binding.homeContainer, homeRoutes)
        // 上班侧一条都没有时，「反向复制」没有输入，露出来只会让人困惑
        binding.mirrorFromWork.visibility = if (workRoutes.isEmpty()) View.GONE else View.VISIBLE

        // 入口按钮的显隐与标题里的数量在这里集中决定，避免两处各说各话
        // （标题说「3 条」但按钮藏着，或按钮露着但没得看）。
        //
        // 0 条候选路线时隐藏入口：此时点进去必然落到空页（detail_no_routes），
        // 而主页此刻唯一该做的动作是「+ 添加候选路线」。按钮随第一条路线出现，
        // 因果可见，可发现性不丢（第一条路线出现的同时按钮就出现）。
        binding.lookWork.visibility = if (workRoutes.isEmpty()) View.GONE else View.VISIBLE
        binding.lookHome.visibility = if (homeRoutes.isEmpty()) View.GONE else View.VISIBLE

        bindTitle(binding.tvWorkTitle, R.string.title_work, R.string.title_work_count, workRoutes.size)
        bindTitle(binding.tvHomeTitle, R.string.title_home, R.string.title_home_count, homeRoutes.size)
    }

    /**
     * 分组标题：数量只在「多于一眼可数」时才有信息量。
     *
     * - N=0：标题写「· 0 条」很怪，且此时入口按钮已隐藏，数量没有意义 -> 回落 [baseRes]；
     * - N=1：下面只有一张卡，用户自己就数完了 -> 回落 [baseRes]；
     * - N>=2：用 [countRes]（「上班路线 · 3 条」）—— 这个数量正是旁边「看路况」
     *   按钮的范围定义，不写出来，用户就不知道这个按钮管的是几条。
     *
     * 为什么「· N 条」用**放大**（[RelativeSizeSpan]）而不是加粗：
     * 标题本身已经是 bold（activity_main.xml 的 textStyle="bold"），在粗体文本上再套
     * StyleSpan(BOLD) 是**视觉空操作** —— 数字一点变化都没有，等于写了一段不起作用的代码。
     * 也不能反过来把标题降成常规字重来凸显数字：分组标题是 16sp、路线名是 15sp bold，
     * 标题一降档就变成「儿子比爸爸粗」，下面某一条路线看起来比它所属的分组还重，
     * 而分组标题是这个页面唯一的层级锚点（灰卡底色 + 字重共同划出「这一组」）。
     * 所以层级不动，只把数量放大 [COUNT_EMPHASIS_SCALE] 倍：读起来是
     * 「上班路线 · 3 条（略大）」，父级仍然更重，数字也跳出来了。
     */
    private fun bindTitle(tv: TextView, baseRes: Int, countRes: Int, count: Int) {
        if (count < 2) {
            tv.text = getString(baseRes)
            return
        }
        val base = getString(baseRes)
        val full = getString(countRes, count)
        val styled = SpannableStringBuilder(full)
        // 只在「前缀确实是标题本体」时放大后缀，避免以后改译文时把整句都放大了
        if (full.startsWith(base) && base.length < full.length) {
            styled.setSpan(
                RelativeSizeSpan(COUNT_EMPHASIS_SCALE),
                base.length,
                full.length,
                Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
            )
        }
        tv.text = styled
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
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            == PackageManager.PERMISSION_GRANTED
        ) return
        // 只主动问一次。原来这段在 onCreate 里、只要还没授权就会每次启动都弹系统权限框，
        // 用户点「不允许」或忽略之后反而变成反复打扰；而系统问过两次之后本来也不再弹了，
        // 那时 App 里就彻底没有回到设置的入口。剩下的交给主页那条常驻状态条：不打断操作、
        // 随时能点，还兼作「为什么收不到通知」的说明。
        if (Prefs.isNotifyPermissionPrompted(this)) return
        Prefs.setNotifyPermissionPrompted(this, true)
        ActivityCompat.requestPermissions(
            this,
            arrayOf(Manifest.permission.POST_NOTIFICATIONS),
            1
        )
    }

    /**
     * 把「到点到底收不收得到通知」摆到主页上。
     *
     * 为什么必须有这一条：Android 13 起通知权限被拒、渠道被关、Android 12 起「闹钟和提醒」
     * 被关，三者都不会让 App 崩，也不会报一行错 —— 闹钟照排、`AlarmReceiver` 照跑、
     * `notify()` 照调，用户就是收不到东西。原来 `requestNotifyPermission()` 每次启动都弹系统权限框、
     * 也不复查结果；`maybeRequestExactAlarm()` 是一次性引导，`exact_alarm_prompted` 一旦落盘
     * 就不再弹（它会拖这么久，跟首次启动的隐私框无关：隐私框只挡第一次启动，
     * 之后 `maybeShowPrivacyDialog()` 一进来就 return false）。用户点过一次「稍后」，
     * 或系统问过两次不再弹框之后，App 里就再没有回到设置页的入口了，这个失效会一直静默下去。
     *
     * 真机（Android 15）实测：`POST_NOTIFICATIONS granted=false` 时闹钟触发、Receiver 续排都正常，
     * 但 `dumpsys notification` 里本 App 一条记录都没有；`pm grant` 之后下一条闹钟立刻推送成功。
     * 也就是说代码链路全是好的，缺的是「让用户知道并一键改回来」。
     *
     * 只在真有问题时出现；点一下进对应的系统设置页，从设置返回（onResume）会重查并自动收起。
     * 顺序按「彻底收不到」排在「会晚到」前面，一次只说最要紧的那件事，不叠两行提示。
     * 权限恢复后的重排不依赖用户回到这个页面：`syncExactAlarmState()` 会在回来时立即重排，
     * `ExactAlarmPermissionReceiver` 收系统的权限变化广播也会重排；就算两者都没赶上下一次响，
     * `AlarmReceiver` 的 `finally` 每次都会重新调 `schedule()` 重算 `canScheduleExactAlarms()`。
     * 闹钟照排，绝不因为通知权限被关而停排（停排会造成以后开了权限也永远不响）。
     */
    private fun refreshNotifyState() {
        when {
            !NotificationHelper.canPostNotifications(this) -> showNotifyStatus(
                R.string.notify_blocked
            ) { openAppNotificationSettings() }
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                !exactAlarmManager().canScheduleExactAlarms() -> showNotifyStatus(
                R.string.notify_exact_alarm_off
            ) { openExactAlarmSettings() }
            else -> binding.notifyStatusBar.visibility = View.GONE
        }
    }

    /**
     * 文案和按钮两个热区绑同一个动作。
     *
     * 为什么按钮必须是个真按钮：上一版只有一行可点的文字，文案写「点这里去开启」，
     * 没有任何按钮外观 —— 用户看完字不知道点哪儿，是误触整行才发现能点。
     * 现在整行仍可点（热区大），但「去开启」这个 TonalButton 是给眼睛看的那个入口。
     */
    private fun showNotifyStatus(textRes: Int, action: () -> Unit) {
        binding.tvNotifyStatus.setText(textRes)
        binding.notifyStatusBar.visibility = View.VISIBLE
        binding.btnNotifyFix.setOnClickListener { action() }
        binding.notifyStatusBar.setOnClickListener { action() }
    }

    /**
     * 主页那行「上次提醒：设定 13:00 · 闹钟 13:00 · 通知 13:12」。
     *
     * 为什么要有这一行：真机反馈「实际推送比设定晚 10 分钟」，而晚只可能来自两处，
     * 修法完全不同 ——
     *  - 闹钟自己就晚了 → 系统把唤醒推后了（国产 ROM 的省电策略常见）；
     *  - 闹钟准时、只有通知晚 → 我们的进程被系统冻结，网络请求跟着挂起，
     *    等用户拿起手机解锁那一刻才解冻发出。
     * 三个时刻摆在一起，用户截个图就能定性；否则只能靠「大概晚了十几分钟」这种描述去猜。
     *
     * 偏差 ≥ 1 分钟才追加括号，且两个括号二选一、「唤醒晚了」优先：唤醒都晚了通知必然跟着晚，
     * 先说通知会把真正的起因藏起来。两段都 < 1 分钟就只显示三个时刻，不写「准时」——
     * 一行没有括号的记录本身就说明这次是准的，多写一个词只是噪音。
     */
    private fun refreshLastFire() {
        val rec = Prefs.getLastFireRecord(this)
        if (rec == null) {
            // 老版本升级上来没有这些键（或还没响过一次）：整行不显示，不留空行占位
            binding.tvLastFire.visibility = View.GONE
            return
        }
        val base = getString(
            R.string.last_fire_line,
            clockText(rec.intendedAt),
            clockText(rec.wokeAt),
            clockText(rec.notifiedAt)
        )
        val wokeLateMin = lateMinutes(rec.intendedAt, rec.wokeAt)
        val notifyLateMin = lateMinutes(rec.intendedAt, rec.notifiedAt)
        val suffix = when {
            wokeLateMin >= 1 -> getString(R.string.last_fire_woke_late, wokeLateMin)
            notifyLateMin >= 1 -> getString(R.string.last_fire_notify_late, notifyLateMin)
            else -> ""
        }
        binding.tvLastFire.text = base + suffix
        binding.tvLastFire.visibility = View.VISIBLE
    }

    /** 绝对毫秒 → HH:mm（24 小时制，和详情页、通知里的时间写法保持一致）。 */
    private fun clockText(atMs: Long): String =
        SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(atMs))

    /**
     * 比设定时刻晚了几分钟（向下取整）。
     *
     * 早于设定时刻（ROM 提前触发）会得到 0 或负数，调用方统一用 `>= 1` 判断，
     * 所以「早」不会被误报成延迟 —— 早期触发是这个 App 已知且已修过的行为，不是问题。
     */
    private fun lateMinutes(intendedAt: Long, actualAt: Long): Int =
        ((actualAt - intendedAt) / 60_000L).toInt()

    private fun openAppNotificationSettings() {
        val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
        try {
            startActivity(intent)
        } catch (e: Exception) {
            // 个别 ROM 没有「应用通知」这一页；退回应用详情页，用户至少能自己找到通知开关。
            // 先留一行日志：真机上跳转失败时如果什么都不打，用户只看到「点了没反应」，
            // 我们这边也拿不到任何线索，只能靠猜是哪个 ROM 缺了哪一页。
            Log.w(TAG, "无法打开应用通知设置页，退回应用详情页", e)
            startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))
            )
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
            getString(R.string.settings_map_key),
            getString(R.string.settings_remind_mode)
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
                    4 -> openRemindModeDialog()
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
     * 提醒日模式选择：法定工作日 / 自选星期 / 每天，三选一，互斥单选、不叠加。
     * 选「自选星期」时展开 7 个勾选框；选「法定工作日」且放假表过期时，显示黄字提示 + 更新按钮。
     *
     * 改模式**只持久化、不调 reschedule**：提醒日模式只决定「今天响不响」，不改闹钟的触发时刻
     * （触发时刻由 ScheduleUtils 管，只有上班/下班时间改了才需要 reschedule）。
     */
    private fun openRemindModeDialog() {
        val view = layoutInflater.inflate(R.layout.dialog_remind_mode, null)
        val rg = view.findViewById<RadioGroup>(R.id.rgMode)
        val rbStatutory = view.findViewById<RadioButton>(R.id.rbStatutory)
        val rbCustom = view.findViewById<RadioButton>(R.id.rbCustom)
        val rbEvery = view.findViewById<RadioButton>(R.id.rbEvery)
        val weekdaysRow = view.findViewById<LinearLayout>(R.id.weekdaysRow)
        val tvWeekdaysTitle = view.findViewById<TextView>(R.id.tvWeekdaysTitle)
        val tvExpired = view.findViewById<TextView>(R.id.tvExpired)
        val btnUpdate = view.findViewById<Button>(R.id.btnUpdate)
        val cbMon = view.findViewById<CheckBox>(R.id.cbMon)
        val cbTue = view.findViewById<CheckBox>(R.id.cbTue)
        val cbWed = view.findViewById<CheckBox>(R.id.cbWed)
        val cbThu = view.findViewById<CheckBox>(R.id.cbThu)
        val cbFri = view.findViewById<CheckBox>(R.id.cbFri)
        val cbSat = view.findViewById<CheckBox>(R.id.cbSat)
        val cbSun = view.findViewById<CheckBox>(R.id.cbSun)

        val mask = Prefs.getWeekdaysMask(this)

        // 回显当前选择（存的是枚举名字符串，解析失败兜底法定工作日）
        val currentMode = runCatching { RemindMode.valueOf(Prefs.getRemindMode(this)) }
            .getOrDefault(RemindMode.STATUTORY_WORKDAY)
        when (currentMode) {
            RemindMode.STATUTORY_WORKDAY -> rbStatutory.isChecked = true
            RemindMode.CUSTOM_WEEKDAYS -> rbCustom.isChecked = true
            RemindMode.EVERY_DAY -> rbEvery.isChecked = true
        }

        // 位掩码 → 勾选框：位序 0..6 对应周一..周日（与 RemindPolicy 的 (dayOfWeek.value-1) 一致）
        fun setMaskToCheckboxes(m: Int) {
            cbMon.isChecked = (m and (1 shl 0)) != 0
            cbTue.isChecked = (m and (1 shl 1)) != 0
            cbWed.isChecked = (m and (1 shl 2)) != 0
            cbThu.isChecked = (m and (1 shl 3)) != 0
            cbFri.isChecked = (m and (1 shl 4)) != 0
            cbSat.isChecked = (m and (1 shl 5)) != 0
            cbSun.isChecked = (m and (1 shl 6)) != 0
        }
        setMaskToCheckboxes(mask)

        fun selectedMode(): RemindMode = when (rg.checkedRadioButtonId) {
            R.id.rbCustom -> RemindMode.CUSTOM_WEEKDAYS
            R.id.rbEvery -> RemindMode.EVERY_DAY
            else -> RemindMode.STATUTORY_WORKDAY
        }

        // 选「自选星期」才显示 7 个勾选框
        fun refreshCustomVisibility() {
            val show = selectedMode() == RemindMode.CUSTOM_WEEKDAYS
            weekdaysRow.visibility = if (show) View.VISIBLE else View.GONE
            tvWeekdaysTitle.visibility = if (show) View.VISIBLE else View.GONE
        }

        // 放假表过期黄字提示：仅法定工作日模式有意义（另两种模式不依赖表）
        fun refreshExpiredHint() {
            val table = HolidayStore.load(this)
            val expired = selectedMode() == RemindMode.STATUTORY_WORKDAY &&
                RemindPolicy.shouldRemind(LocalDate.now(), RemindMode.STATUTORY_WORKDAY, mask, table).second
            if (expired) {
                val missingYear = if (table != null)
                    LocalDate.parse(table.coveredThrough).year + 1 else LocalDate.now().year
                tvExpired.text = getString(R.string.remind_expired_hint, missingYear)
                tvExpired.visibility = View.VISIBLE
                btnUpdate.visibility = View.VISIBLE
                // 记一笔「已经提示过用户放假表过期」，供其它入口判断是否还要重复提示。
                Prefs.setHolidayExpiredShown(this, true)
            } else {
                tvExpired.visibility = View.GONE
                btnUpdate.visibility = View.GONE
            }
        }

        refreshCustomVisibility()
        refreshExpiredHint()
        rg.setOnCheckedChangeListener { _, _ ->
            refreshCustomVisibility()
            refreshExpiredHint()
        }

        // lateinit：下面的监听器在 show() 之前就绑在 view 上，但只有在用户点击时才会执行到，
        // 那时 dialog 必然已经赋值完。用 lateinit 让编译器放行这种"先捕获、后赋值"的写法。
        // 必须在本函数作用域内「先声明」再在监听器里引用，否则会是 Unresolved reference。
        lateinit var dialog: AlertDialog

        // 更新按钮：手动触发一次联网校验（force=true，不受"本月已校验过"阻挡）。
        // 在子线程跑，避免卡 UI；完成后回主线程按 checkFreshness 的返回值区分真/假成功
        // （断网四个源全失败、表仍过期时会返回 false，绝不弹「已更新」这种假成功），
        // 再重开本弹窗刷新黄字。
        btnUpdate.setOnClickListener {
            Toast.makeText(this, R.string.remind_updating, Toast.LENGTH_SHORT).show()
            Thread {
                val ok = HolidayClient.checkFreshness(this, force = true)
                runOnUiThread {
                    Toast.makeText(
                        this,
                        if (ok) R.string.remind_updated else R.string.remind_update_failed,
                        Toast.LENGTH_SHORT
                    ).show()
                    dialog.dismiss()
                    openRemindModeDialog()
                }
            }.start()
        }

        dialog = AlertDialog.Builder(this)
            .setTitle(R.string.remind_dialog_title)
            .setView(view)
            .setPositiveButton(R.string.btn_save) { _, _ ->
                val mode = selectedMode()
                Prefs.setRemindMode(this, mode.name)
                if (mode == RemindMode.CUSTOM_WEEKDAYS) {
                    var m = 0
                    if (cbMon.isChecked) m = m or (1 shl 0)
                    if (cbTue.isChecked) m = m or (1 shl 1)
                    if (cbWed.isChecked) m = m or (1 shl 2)
                    if (cbThu.isChecked) m = m or (1 shl 3)
                    if (cbFri.isChecked) m = m or (1 shl 4)
                    if (cbSat.isChecked) m = m or (1 shl 5)
                    if (cbSun.isChecked) m = m or (1 shl 6)
                    Prefs.setWeekdaysMask(this, m)
                }
                dialog.dismiss()
                // 只持久化、不 reschedule：提醒日模式不改变闹钟触发时刻。
                openSettings()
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

        /**
         * 「· N 条」相对标题本体的放大倍数。
         *
         * 1.15 是「看得出来但不抢戏」的一档：16sp × 1.15 ≈ 18.4sp，和 20sp 的页头标题
         * 还差一档，不会出现分组标题比页面标题更大的倒挂；再小（如 1.05）在 16sp 上只有
         * 0.8sp 的差，肉眼基本看不出，就白做了。
         */
        private const val COUNT_EMPHASIS_SCALE = 1.15f
    }
}
