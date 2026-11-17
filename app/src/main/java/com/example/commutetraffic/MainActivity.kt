package com.example.commutetraffic

import android.Manifest
import android.app.AlarmManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.text.Spannable
import android.text.SpannableStringBuilder
import android.text.style.RelativeSizeSpan
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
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
import com.example.commutetraffic.util.AmapSdk
import com.example.commutetraffic.util.NotificationHelper
import com.example.commutetraffic.util.Prefs
import com.example.commutetraffic.util.RoutePointCodec
import com.example.commutetraffic.util.ScheduleUtils
import com.example.commutetraffic.util.SystemSettings
import com.google.android.material.snackbar.Snackbar

class MainActivity : AppCompatActivity() {
    private lateinit var binding: ActivityMainBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.btnSettings.setOnClickListener {
            // 设置入口改为进入系统化的设置主页（分组卡片 + 复用弹窗）
            startActivity(Intent(this, SettingsActivity::class.java))
        }
        binding.addWork.setOnClickListener { openEdit(DIR_WORK) }
        binding.addHome.setOnClickListener { openEdit(DIR_HOME) }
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
        val routes = RouteStore.load(this)
        val workRoutes = routes.filter { it.direction == DIR_WORK }
        val homeRoutes = routes.filter { it.direction == DIR_HOME }
        fillContainer(binding.workContainer, workRoutes)
        fillContainer(binding.homeContainer, homeRoutes)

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
     * 填充一个方向的分组。
     *
     * 起终点按需显示：只有同方向里几条路线的起终点**文字**真的不一样时才逐条显示。
     * 全部一致时它是一列全都相同的值，而分组标题「上班 / 下班」已经说清了这两头是哪儿，
     * 再写一遍只是多占一行；1 条时同理不显示（顺带修掉「2 条删到 1 条时卡片突然长出一行
     * 起终点、页面跳一下」）。判定只用文字、不比坐标（文字相同坐标不同属异常数据，
     * 按「一致」处理并如实显示文字）。
     */
    private fun fillContainer(container: LinearLayout, list: List<Route>) {
        container.removeAllViews()
        // 起终点只有在「同方向里几条路线真的不一样」时才带信息：去重后种类 > 1 才显示
        val showPath = list.map { Pair(it.originText, it.destText) }.distinct().size > 1

        if (list.isEmpty()) {
            val tv = TextView(this).apply {
                text = getString(R.string.empty_routes)
                setPadding(0, 8, 0, 8)
            }
            container.addView(tv)
            return
        }
        for (r in list) {
            val ib = ItemRouteBinding.inflate(layoutInflater)
            ib.routeName.text = r.name
            ib.routePath.text = getString(R.string.route_path_format, r.originText, r.destText)
            ib.routePath.visibility = if (showPath) View.VISIBLE else View.GONE
            ib.root.setOnClickListener { openEdit(r.direction, r.id) }
            // 复制是独立子 View，不与整行的 openEdit 点击冲突（二者互不消费事件）
            ib.btnCopy.setOnClickListener { copyRoute(r) }
            ib.btnDelete.setOnClickListener { deleteRoute(r) }
            container.addView(ib.root)
        }
    }

    private fun openEdit(direction: Int, id: String? = null) {
        val intent = Intent(this, RouteEditActivity::class.java)
        intent.putExtra("direction", direction)
        id?.let { intent.putExtra("route_id", it) }
        startActivity(intent)
    }

    /**
     * 复制一条路线为新路线：带源路线的点序列（起终点 + 途经点的文字与坐标）和名称进编辑页，
     * 由用户在编辑页确认后另存。复制按钮不分方向 —— 想复制成上班还是下班，方向在编辑页里改。
     *
     * 铁律：绝不 putExtra("route_id")。一旦带上，编辑页的 editingId 就不是 null，
     * save() 会走 update 分支覆盖源路线 —— 用户以为「复制」，其实把原路线改了。
     * 不带 route_id 时 editingId = null → save() 走 add 分支 → 天然新建，save() 零改动。
     */
    private fun copyRoute(src: Route) {
        val intent = Intent(this, RouteEditActivity::class.java)
        intent.putExtra("direction", src.direction)
        // RoutePoint 可序列化（serialVersionUID=1L），解码出完整的有序点序列带给编辑页
        intent.putExtra("copy_points", ArrayList(RoutePointCodec.decode(src)))
        // 副本名连同「 副本」后缀一起塞进 8 字上限（否则后缀会被 maxLength 截掉、两条同名）
        intent.putExtra("copy_name", copyNameOf(src.name))
        startActivity(intent)
    }

    /**
     * 生成副本名：原名 + 「 副本」后缀，整体不超过 [R.integer.route_name_max]。
     *
     * 后缀占 3 个字符（空格 + 副本两个字），原名超过余量就先截短 ——
     * 宁可副本名少一个字，也不能让后缀被 maxLength 吃掉、两条路线名字变得一模一样。
     */
    private fun copyNameOf(srcName: String): String {
        val suffix = " 副本"
        val room = getResources().getInteger(R.integer.route_name_max) - suffix.length
        return srcName.removeSuffix(suffix).take(room.coerceAtLeast(1)) + suffix
    }

    /**
     * 删除一条路线，并给一次可撤销的机会。
     *
     * 不做二次确认弹框，原因：删除虽是低频操作，但「清理旧路线」时是连续动作，
     * 弹框会变成一路点确定，人很快练成闭眼点确定，届时它一个都挡不住；
     * 而且挡不住「想点复制、手滑点到删除、弹框弹出后手指又落一次确定」这种连击。
     * 删完立刻在底部给一次撤销，正常删除只点一次，删错了点一次挽回。
     *
     * 只保最近一次：连删两条时新提示会顶掉旧提示，第一条救不回来 —— 这是有意的取舍，
     * 不要为了「都救得回来」改成队列。
     */
    private fun deleteRoute(r: Route) {
        // 记下删除前的全量下标：主页按方向过滤渲染，只有全量下标插回才能保住同方向内的顺序
        val index = RouteStore.load(this).indexOfFirst { it.id == r.id }
        if (index < 0) return
        RouteStore.remove(this, r.id)
        refreshLists()
        Snackbar.make(binding.root, getString(R.string.route_deleted, r.name), SNACKBAR_DURATION_MS)
            .setAction(R.string.undo) {
                RouteStore.insertAt(this, r, index)
                refreshLists()
            }
            .show()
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
            ) { SystemSettings.openAppNotificationSettings(this) }
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                !exactAlarmManager().canScheduleExactAlarms() -> showNotifyStatus(
                R.string.notify_exact_alarm_off
            ) { SystemSettings.openExactAlarmSettings(this) }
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
                SystemSettings.openExactAlarmSettings(this)
            }
            .setNegativeButton(R.string.exact_alarm_dialog_later, null)
            .show()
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

        /** 删除后「撤销」提示的停留时长（ms）：太短来不及点，太长会一直盖住底部「添加」按钮。 */
        private const val SNACKBAR_DURATION_MS = 6000
    }
}
