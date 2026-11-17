package com.example.commutetraffic

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.amap.api.maps.AMap
import com.amap.api.maps.CameraUpdateFactory
import com.amap.api.maps.MapView
import com.amap.api.maps.model.BitmapDescriptor
import com.amap.api.maps.model.BitmapDescriptorFactory
import com.amap.api.maps.model.LatLng
import com.amap.api.maps.model.LatLngBounds
import com.amap.api.maps.model.MarkerOptions
import com.amap.api.maps.model.PolylineOptions
import com.example.commutetraffic.data.RouteStore
import com.example.commutetraffic.databinding.ActivityRouteEditBinding
import com.example.commutetraffic.model.DIR_HOME
import com.example.commutetraffic.model.DIR_WORK
import com.example.commutetraffic.model.Route
import com.example.commutetraffic.model.RoutePoint
import com.example.commutetraffic.model.RouteTraffic
import com.example.commutetraffic.net.AmapClient
import com.example.commutetraffic.util.AmapSdk
import com.example.commutetraffic.util.DefaultEndpoints
import com.example.commutetraffic.util.PlacePrefsCodec
import com.example.commutetraffic.util.Prefs
import com.example.commutetraffic.util.RoutePointCodec
import com.example.commutetraffic.util.TrafficUtils
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 路线编辑页（地图式）。
 *
 * ### 为什么从「表单」改成「地图」
 * 用户的原始诉求是：**加完起终点后，先在地图上确认这条路线是不是自己想走的**，
 * 不对就加途经点修正，确认无误再保存。表单里的静态地图只能看一个点，做不到这件事，
 * 所以这一页改成三段式（与高德地图一致的「头部面板 / 地图 / 底部面板」）：
 * 顶部通栏行程单面板（起点 / 途经 / 终点，每行内联操作按钮）+ 中间地图 + 底部耗时/名称/保存，
 * 路线按实时路况染色。
 *
 * ### 数据模型
 * 编辑态用 `List<RoutePoint>`（有序点序列，起点/途经/终点统一表示），保存时由
 * [RoutePointCodec.encode] 压回 `Route` 的扁平字段（`;` 分隔格式不变，老数据可读）。
 *
 * ### 与高德 SDK 的三条硬约束（与 MapPickerActivity 完全一致）
 * 1. 隐私接口必须在构造 `MapView` **之前**调用；
 * 2. `MapsInitializer.setApiKey` 必须早于 `MapView` 创建；
 * 3. `MapView` 的五个生命周期方法必须逐个转发。
 * 所以布局里不写 MapView，条件不满足时只显示提示（tvMapNotice），**保存仍然可用**。
 *
 * ### 请求策略（QPS 保护）
 * - 起点/终点都有坐标才发请求；
 * - 任何改动 400ms 防抖；
 * - 全页一个 `netBusy` 单飞闸门；
 * - 每次改动自增 `planToken`，旧请求的结果回来时 token 已变则丢弃（不会覆盖新结果）。
 */
class RouteEditActivity : AppCompatActivity() {

    private lateinit var binding: ActivityRouteEditBinding

    private val main = Handler(Looper.getMainLooper())

    /** 全页单飞闸门：同一时刻只允许一个在途的驾车规划请求 */
    private val netBusy = AtomicBoolean(false)

    /** 页面已销毁：后台线程回来时据此丢弃结果 */
    private var destroyed = false

    /** Web 服务 Key（搜索 / 路线）；为空时整条链路 mock，且不显示真实路线 */
    private var amapKey = ""

    private var editingId: String? = null
    private var direction = DIR_WORK

    /** 有序点列表：第 0 个是起点、最后一个是终点、中间是途经点 */
    private val points = mutableListOf<RoutePoint>()

    /** 最近一次规划结果：仅用于保存前的状态展示与重绘（点变了会先清空） */
    private var traffic: RouteTraffic? = null

    private var planToken = 0
    private var planPending: Runnable? = null

    private var mapView: MapView? = null
    private var aMap: AMap? = null
    private var mapState: Bundle? = null

    /** 地图引擎是否已就绪（[setupMapIfReady] 里注册的 onMapLoaded 回调置 true，只触发一次） */
    private var mapLoaded = false

    /**
     * 地图未就绪时暂存的相机操作：[runWhenMapReady] 在地图未就绪时先存这里，
     * onMapLoaded 回调触发后执行最新一份并清空。
     * 重绘会多次调 [fitBounds]、每次覆盖旧 action —— 这是有意的：
     * onMapLoaded 只触发一次，执行的自然是最新也最完整的那份操作。
     */
    private var pendingAction: (() -> Unit)? = null

    /** 自定义圆点标记缓存（按颜色资源 id），避免每次重绘都新建 bitmap */
    private val iconCache = HashMap<Int, BitmapDescriptor>()

    /** 带序号途经点图标的缓存（按 1 基序号），5 个途经点最多 5 张 bitmap */
    private val waypointIconCache = HashMap<Int, BitmapDescriptor>()

    private val planLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode != Activity.RESULT_OK) return@registerForActivityResult
        val list = pointsFromIntent(result.data) ?: return@registerForActivityResult
        points.clear()
        points.addAll(list)
        renderCard()
        schedulePlan()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityRouteEditBinding.inflate(layoutInflater)
        setContentView(binding.root)

        amapKey = AmapClient.resolveKey(this)
        mapState = savedInstanceState

        editingId = intent.getStringExtra("route_id")
        direction = intent.getIntExtra("direction", DIR_WORK)

        val existing = editingId?.let { id -> RouteStore.load(this).firstOrNull { it.id == id } }
        if (existing != null) {
            points.addAll(RoutePointCodec.decode(existing))
            direction = existing.direction
            binding.etName.setText(existing.name)
        } else {
            // 复制为新路线优先：把源路线的点序列带进编辑页，用户确认后另存。
            // MainActivity 不带 route_id，editingId 为 null → save() 走 add 分支 → 天然新建。
            val copyPoints = copyPointsFromIntent(intent)
            if (copyPoints != null) {
                points.clear()
                points.addAll(copyPoints)
                val copyName = intent.getStringExtra(EXTRA_COPY_NAME)
                if (!copyName.isNullOrBlank()) binding.etName.setText(copyName)
            } else {
                points.add(RoutePoint("", ""))
                points.add(RoutePoint("", ""))
                // 新建路线：按打开时的方向预填默认起终点；当前方向没设但相反方向设了，
                // 则用相反方向反序反推（deriveOpposite 只产生内存对象，不写回 Prefs）。
                // 两个方向都没设时行为与现状一致（两个空点）。
                val defaults = Prefs.getDefaultEndpoints(this)
                val def = defaults[direction] ?: PlacePrefsCodec.deriveOpposite(defaults, direction)
                if (def != null) {
                    points[0] = def.origin.copy()
                    points[1] = def.dest.copy()
                }
            }
        }
        // 旋转重建：未保存的编辑内容优先于存储里的旧数据与复制带入的点。
        // 必须放在复制读取之后 —— 旋转后 savedInstanceState 里的未保存编辑优先级最高。
        pointsFromBundle(savedInstanceState)?.let {
            points.clear()
            points.addAll(it)
        }

        binding.rgDir.check(if (direction == DIR_WORK) R.id.rbWork else R.id.rbHome)
        updateRememberLabel()
        // 勾选框文案随方向切换更新；但预填只在打开时算一次，切方向不重预填（避免覆盖已编辑内容）
        binding.rgDir.setOnCheckedChangeListener { _, _ -> updateRememberLabel() }
        // 默认不勾选（即便已有默认值也不预勾，避免误覆盖）
        binding.cbRememberEndpoints.isChecked =
            savedInstanceState?.getBoolean(EXTRA_REMEMBER_ENDPOINTS, false) ?: false

        binding.btnBack.setOnClickListener { finish() }
        binding.rowOrigin.setOnClickListener { openPlan(0, insertBeforeDest = false) }
        binding.rowWaypoints.setOnClickListener {
            val focus = if (points.size > 2) 1 else (points.size - 1).coerceAtLeast(0)
            openPlan(focus, insertBeforeDest = false)
        }
        binding.rowDest.setOnClickListener {
            openPlan((points.size - 1).coerceAtLeast(0), insertBeforeDest = false)
        }
        binding.btnSwap.setOnClickListener { swapEnds() }
        binding.btnAddWaypoint.setOnClickListener { addWaypoint() }
        binding.btnSave.setOnClickListener { save() }

        setupMapIfReady()
        renderCard()
        schedulePlan()
    }

    // =====================================================================
    // 地图
    // =====================================================================

    /** 隐私 + Key 都就绪才创建地图；否则只显示提示，页面其余部分照常可用。 */
    private fun setupMapIfReady() {
        if (mapView != null || destroyed) return
        if (!AmapSdk.isPrivacyAgreed(this) || AmapSdk.androidKey(this).isBlank()) {
            binding.tvMapNotice.visibility = View.VISIBLE
            return
        }
        // 顺序不能动：privacy -> setApiKey -> new MapView
        AmapSdk.ensurePrivacy(this)
        if (!AmapSdk.applyApiKey(this)) {
            binding.tvMapNotice.visibility = View.VISIBLE
            return
        }

        val mv = MapView(this)
        binding.mapContainer.addView(
            mv,
            0,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        mv.onCreate(mapState)
        mapState = null
        mapView = mv

        val map = mv.map
        if (map == null) {
            binding.tvMapNotice.visibility = View.VISIBLE
            return
        }
        aMap = map
        // 自带的缩放按钮会挡住地图手势区，全部关掉
        map.uiSettings.isZoomControlsEnabled = false
        map.uiSettings.isScaleControlsEnabled = false
        binding.tvMapNotice.visibility = View.GONE
        // 把顶部面板的遮挡变成布局问题：地图控件从面板下沿开始，控件边界就是可见区，
        // 相机层因此不需要任何可见区偏移补偿，SDK 两参适配直接对准可见区。
        // 只加 topMargin，不动 height / bottom，地图仍在面板下方铺满到页面底部。
        //
        // 必须用持续监听而不是一次性的 doOnLayout：面板高度会变 ——
        // renderCard() 在 swapEnds() / addWaypoint() / 从行程单页返回后都会重设文案，
        // 某行从 1 行变 2 行时面板长高约 20dp，若 topMargin 还停在旧值，
        // 地图顶部就会被面板压住，相机还会把被压住的那条算进可见区，
        // 表现为「最上面的点贴着面板下沿」。
        binding.topPanel.addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
            if (destroyed) return@addOnLayoutChangeListener
            // 高度没变就直接返回：避免每次布局都去读 layoutParams
            if (bottom - top == oldBottom - oldTop) return@addOnLayoutChangeListener
            val cardH = bottom - top
            if (cardH <= 0) return@addOnLayoutChangeListener
            val lp = binding.mapContainer.layoutParams
            // topMargin 已经等于 cardH 时绝不回写 layoutParams：
            // 回写会再触发一次布局，高度又不等就又回写，容易自激
            if (lp is FrameLayout.LayoutParams && lp.topMargin != cardH) {
                lp.topMargin = cardH
                binding.mapContainer.layoutParams = lp
            }
        }
        // 地图引擎就绪前所有相机更新都会被静默忽略（相机停在 SDK 默认位置），
        // 所以这里不设初始中心，只注册就绪回调，把暂存的相机操作交给 onMapLoaded 执行。
        map.setOnMapLoadedListener {
            mapLoaded = true
            val action = pendingAction
            pendingAction = null
            if (!destroyed) action?.invoke()
        }
        redrawMap(traffic)
    }

    override fun onResume() {
        super.onResume()
        // 用户可能刚从行程单编辑页里的 MapPicker 同意完隐私回来：这里补建地图
        setupMapIfReady()
        mapView?.onResume()
    }

    override fun onPause() {
        mapView?.onPause()
        super.onPause()
    }

    override fun onDestroy() {
        destroyed = true
        planPending?.let { main.removeCallbacks(it) }
        planPending = null
        mapView?.onDestroy()
        mapView = null
        aMap = null
        super.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        // 与 MapPickerActivity 一致：把 Activity 的同一个 Bundle 交给 MapView，
        // 旋转后地图状态（中心 / 缩放）才不会丢。
        mapView?.onSaveInstanceState(outState)
        outState.putSerializable(EXTRA_POINTS, ArrayList(points))
        outState.putBoolean(EXTRA_REMEMBER_ENDPOINTS, binding.cbRememberEndpoints.isChecked)
    }

    /** 勾选框文案随当前方向变化：「记住这条路线的起终点，作为「上班/下班」默认值」。 */
    private fun updateRememberLabel() {
        val label = dirLabel(if (binding.rgDir.checkedRadioButtonId == R.id.rbWork) DIR_WORK else DIR_HOME)
        binding.cbRememberEndpoints.text = getString(R.string.cb_remember_endpoints, label)
    }

    private fun dirLabel(dir: Int): String =
        getString(if (dir == DIR_WORK) R.string.dir_work else R.string.dir_home)

    // =====================================================================
    // 行程单卡片
    // =====================================================================

    private fun renderCard() {
        val origin = points.firstOrNull()
        val dest = points.lastOrNull()
        val waypointCount = (points.size - 2).coerceAtLeast(0)

        binding.tvOriginRow.text =
            origin?.name?.takeIf { it.isNotBlank() } ?: getString(R.string.route_card_origin_placeholder)
        binding.tvDestRow.text =
            dest?.name?.takeIf { it.isNotBlank() } ?: getString(R.string.route_card_dest_placeholder)
        binding.tvWaypointsRow.text = if (waypointCount == 0) {
            getString(R.string.route_card_waypoints_none)
        } else {
            getString(R.string.route_card_waypoints, waypointCount)
        }
    }

    /**
     * 交换首尾：起点 ↔ 终点，途经点保持原相对顺序。
     *
     * `RoutePoint` 把「名称 + 坐标 + 地址」绑在同一个对象里，所以交换的是整个对象，
     * 不存在「文字交换了、坐标没换」的错位。
     */
    private fun swapEnds() {
        if (points.size < 2) return
        val last = points.size - 1
        val first = points[0]
        points[0] = points[last]
        points[last] = first
        renderCard()
        schedulePlan()
    }

    private fun addWaypoint() {
        if (points.size - 2 >= MAX_WAYPOINTS) {
            toast(getString(R.string.route_plan_limit_toast))
            return
        }
        // 不在本页插入空行：若用户从行程单页返回取消，本页不应留下一个空点
        openPlan((points.size - 1).coerceAtLeast(0), insertBeforeDest = true)
    }

    private fun openPlan(focusIndex: Int, insertBeforeDest: Boolean) {
        val intent = Intent(this, RoutePlanActivity::class.java)
        intent.putExtra(RoutePlanActivity.EXTRA_POINTS, ArrayList(points))
        intent.putExtra(RoutePlanActivity.EXTRA_FOCUS, focusIndex)
        intent.putExtra(RoutePlanActivity.EXTRA_INSERT_BEFORE_DEST, insertBeforeDest)
        planLauncher.launch(intent)
    }

    @Suppress("DEPRECATION")
    private fun pointsFromIntent(data: Intent?): List<RoutePoint>? {
        if (data == null) return null
        val raw = data.getSerializableExtra(RoutePlanActivity.EXTRA_POINTS) as? ArrayList<*> ?: return null
        return raw.filterIsInstance<RoutePoint>().takeIf { it.size >= 2 }
    }

    /** 复制为新路线：读源路线点序列，范式与 [pointsFromIntent] 完全一致（独立 key，不复用行程单协议）。 */
    @Suppress("DEPRECATION")
    private fun copyPointsFromIntent(data: Intent?): List<RoutePoint>? {
        if (data == null) return null
        val raw = data.getSerializableExtra(EXTRA_COPY_POINTS) as? ArrayList<*> ?: return null
        return raw.filterIsInstance<RoutePoint>().takeIf { it.size >= 2 }
    }

    @Suppress("DEPRECATION")
    private fun pointsFromBundle(state: Bundle?): List<RoutePoint>? {
        if (state == null) return null
        val raw = state.getSerializable(EXTRA_POINTS) as? ArrayList<*> ?: return null
        return raw.filterIsInstance<RoutePoint>().takeIf { it.size >= 2 }
    }

    // =====================================================================
    // 路线规划（400ms 防抖 + 单飞 + token 丢弃过期结果）
    // =====================================================================

    /**
     * 任何改动（换点 / 加删途经点 / 交换首尾 / 返回）都走这里。
     *
     * 先自增 token 并取消待发任务：连续改三次只会留下最后一次；在途的旧请求回来时
     * token 已变，结果被丢弃，不会覆盖新结果。
     */
    private fun schedulePlan() {
        if (destroyed) return
        planPending?.let { main.removeCallbacks(it) }
        planPending = null
        val token = ++planToken

        traffic = null
        redrawMap(null)

        if (!hasEndpointCoords()) {
            // 没有坐标就画不出任何线：配了 Key 提示去选点，未配 Key 说明为什么画不了
            binding.tvRouteSummary.setText(
                if (amapKey.isBlank()) R.string.route_edit_no_key else R.string.route_edit_need_coords
            )
            return
        }
        // 未配 Key 但已有坐标（例如以前配过 Key 保存的路线）也继续走：
        // AmapClient.driving 会回退 mock 并带 polylineSegments，地图上仍能看到一条「模拟」路线。
        binding.tvRouteSummary.setText(R.string.route_edit_planning)
        val runnable = Runnable { startPlan(token) }
        planPending = runnable
        main.postDelayed(runnable, DEBOUNCE_MS)
    }

    private fun startPlan(token: Int) {
        if (destroyed || token != planToken) return
        if (!hasEndpointCoords()) return
        if (!netBusy.compareAndSet(false, true)) {
            // 已有在途请求：延后重试，只保留这一个待发任务（与 PoiField 的策略一致）
            main.postDelayed({ startPlan(token) }, DEBOUNCE_MS)
            return
        }
        val route = buildPreviewRoute()
        if (route == null) {
            netBusy.set(false)
            return
        }
        Thread {
            val result = try {
                AmapClient.driving(route, amapKey)
            } catch (e: Exception) {
                null
            } finally {
                netBusy.set(false)
            }
            main.post {
                if (destroyed || token != planToken) return@post
                applyTraffic(result)
            }
        }.start()
    }

    /**
     * 预览用的 Route：只带**有坐标**的途经点。
     *
     * 为什么不直接用 `RoutePointCodec.encode`：当某个途经点没有坐标时，encode 会按
     * 「坐标全有或全无」留空 `waypointsCoord`，`AmapClient.driving` 就会拿途经点文字
     * 逐个去 geocode —— 既慢又会撞个人 Key 的 QPS 限制。预览阶段直接跳过无坐标的途经点，
     * 只保证「地图上这条线能对上起点和终点」。
     */
    private fun buildPreviewRoute(): Route? {
        val clean = points.filter { it.name.isNotBlank() || it.location.isNotBlank() }
        if (clean.size < 2) return null
        val origin = clean.first()
        val dest = clean.last()
        if (!AmapClient.isLonLat(origin.location) || !AmapClient.isLonLat(dest.location)) return null
        val mids = clean.subList(1, clean.size - 1).filter { AmapClient.isLonLat(it.location) }
        return Route(
            id = editingId ?: PREVIEW_ID,
            name = binding.etName.text.toString().trim(),
            direction = direction,
            originText = origin.name,
            destText = dest.name,
            originCoord = origin.location,
            destCoord = dest.location,
            waypointsText = mids.joinToString(";") { it.name },
            waypointsCoord = mids.joinToString(";") { it.location }
        )
    }

    private fun hasEndpointCoords(): Boolean {
        val clean = points.filter { it.name.isNotBlank() || it.location.isNotBlank() }
        if (clean.size < 2) return false
        return AmapClient.isLonLat(clean.first().location) && AmapClient.isLonLat(clean.last().location)
    }

    private fun applyTraffic(result: RouteTraffic?) {
        if (result == null) {
            binding.tvRouteSummary.setText(R.string.route_edit_no_route)
            redrawMap(null)
            return
        }
        traffic = result
        val err = result.error
        if (err != null) {
            binding.tvRouteSummary.text = getString(R.string.route_edit_plan_failed, err)
        } else {
            val base = getString(
                R.string.route_edit_summary,
                result.durationMin,
                TrafficUtils.formatMeters(result.distanceMeters)
            )
            binding.tvRouteSummary.text = base +
                (if (result.degraded) getString(R.string.route_edit_degraded_suffix) else "")
        }
        redrawMap(result)
    }

    // =====================================================================
    // 地图绘制
    // =====================================================================

    /**
     * 重画标记与折线。`traffic == null` 表示「点刚被改过，旧路线已失效」——只画标记。
     *
     * 用 `aMap.clear()` 全清再重加：点最多 7 个、折线最多几十段，重建成本远低于维护
     * 「哪个 overlay 对应哪个点」的增量更新逻辑（还容易在删除/排序后漏删）。
     */
    private fun redrawMap(result: RouteTraffic?) {
        val map = aMap ?: return
        map.clear()

        val boundsPoints = ArrayList<LatLng>()
        val clean = points.filter { it.name.isNotBlank() || it.location.isNotBlank() }
        // clean 可能为空（刚进本页时起点/终点都是空占位），此时没有标记可画，直接跳过
        if (clean.isNotEmpty()) {
            // 两趟绘制，顺序即层叠顺序（后画的压住先画的）：
            // 起点绿点与第一个途经点的圆点在地图上常常挤在一起，单趟按 index 从小到大画时
            // 途经点会盖住起点，起点等于看不见。所以先画全部途经点，最后再画起点与终点。
            for (index in 1 until clean.size - 1) {
                addPointMarker(map, clean[index], index, isOrigin = false, isDest = false)
                    ?.let { boundsPoints.add(it) }
            }
            // 起点：单点路线（clean.size == 1）时它同时是终点，语义与旧逻辑保持一致
            addPointMarker(map, clean[0], 0, isOrigin = true, isDest = clean.size == 1)
                ?.let { boundsPoints.add(it) }
            if (clean.size >= 2) {
                val lastIndex = clean.size - 1
                addPointMarker(map, clean[lastIndex], lastIndex, isOrigin = false, isDest = true)
                    ?.let { boundsPoints.add(it) }
            }
        }

        if (result != null) {
            // 先把每段折线解析成「经纬度 + 状态」，两遍绘制复用同一份结果（不重复解析）
            val lines = ArrayList<Pair<List<LatLng>, String>>()
            for (seg in result.polylineSegments) {
                if (seg.points.size < 2) continue
                val line = seg.points.mapNotNull { parseLonLat(it) }
                if (line.size < 2) continue
                boundsPoints.addAll(line)
                lines.add(line to seg.status)
            }
            // 第一遍：白色描边（更粗）。必须**全部画完**再画彩线 ——
            // 混着画时后面那条白线会把它之前已画的彩线盖掉，出现「彩线断成一截一截」。
            for ((line, _) in lines) {
                map.addPolyline(
                    PolylineOptions()
                        .addAll(line)
                        .width(OUTLINE_WIDTH_PX)
                        .color(Color.WHITE)
                )
            }
            // 第二遍：彩色线（略细），压在白线上，露出的白边就是描边
            for ((line, status) in lines) {
                map.addPolyline(
                    PolylineOptions()
                        .addAll(line)
                        .width(POLYLINE_WIDTH_PX)
                        .color(ContextCompat.getColor(this, TrafficUtils.bandColorRes(status)))
                )
            }
        }

        fitBounds(boundsPoints)
    }

    /**
     * 画一个点的标记（起点绿圆 / 终点红圆 / 途经点灰圆带序号）。
     *
     * 起点/终点用 [circleIcon]，途经点用 [waypointIcon]：两者都是「实心圆 + 白描边」，
     * 只有尺寸差一点点、途经点中间多一个序号，风格统一但又能一眼分辨。
     *
     * @param index 该点在整条路线里的下标（起点 0，第一个途经点 1），与行程单编辑页序号一致。
     * @return 该点的经纬度（供 [fitBounds] 汇总范围）；无坐标时返回 null 且不画标记。
     */
    private fun addPointMarker(
        map: AMap,
        point: RoutePoint,
        index: Int,
        isOrigin: Boolean,
        isDest: Boolean
    ): LatLng? {
        val latLng = parseLonLat(point.location) ?: return null
        val icon = when {
            isOrigin -> circleIcon(R.color.status_smooth)
            isDest -> circleIcon(R.color.status_jam)
            else -> waypointIcon(index, dp(WAYPOINT_ICON_DP))
        }
        val title = when {
            isOrigin -> point.name.ifBlank { getString(R.string.poi_field_origin) }
            isDest -> point.name.ifBlank { getString(R.string.poi_field_dest) }
            else -> getString(R.string.route_plan_point_num, index)
        }
        map.addMarker(
            MarkerOptions()
                .position(latLng)
                .icon(icon)
                .anchor(0.5f, 0.5f)
                .title(title)
        )
        return latLng
    }

    /**
     * 让整条路线自动落进地图上看得见的那块区域。
     *
     * 遮挡已经变成布局问题：地图控件只占可见区（[setupMapIfReady] 里按顶部面板实测高度给
     * mapContainer 设 topMargin，面板区域不渲染地图），控件边界就是可见区边界。
     * 所以相机层不需要任何可见区偏移计算：多点直接用 SDK 两参
     * newLatLngBounds(bounds, padding) 一句话让地图自己适配缩放和居中，零数学；
     * 单点没有范围可算，直接按固定缩放定位。
     * 相机指令必须等 onMapLoaded：[runWhenMapReady] 在引擎未就绪时先存起来，
     * 就绪后执行最新一份（onMapLoaded 冷启动可能过早，[applyFit] 再用动画回调里的
     * onCancel 做有限重试）。
     */
    private fun fitBounds(points: List<LatLng>) {
        val map = aMap ?: return
        if (points.isEmpty()) return
        if (points.size == 1) {
            // 单点没有范围可算，直接按固定缩放定位；仍要等地图就绪，否则指令会被引擎忽略
            runWhenMapReady {
                map.moveCamera(CameraUpdateFactory.newLatLngZoom(points[0], SINGLE_POINT_ZOOM))
            }
            return
        }
        val bounds = try {
            val builder = LatLngBounds.Builder()
            for (p in points) builder.include(p)
            builder.build()
        } catch (e: Exception) {
            return
        }
        runWhenMapReady { applyFit(map, bounds) }
    }

    /**
     * 地图未就绪时先把相机操作存起来，onMapLoaded 回调后执行最新一份。
     *
     * 重绘会多次调 [fitBounds]，每次覆盖 [pendingAction] 是有意的：
     * onMapLoaded 只触发一次，执行的自然是最新也最完整的那份操作。
     */
    private fun runWhenMapReady(action: () -> Unit) {
        if (!mapLoaded) {
            pendingAction = action
            return
        }
        action()
    }

    /**
     * 用 SDK 两参 newLatLngBounds 让地图自己适配整条路线。
     *
     * 引擎未真正就绪时相机动画会被取消，所以用 animateCamera + 回调做有限重试：
     * onCancel 就 [FIT_RETRY_MS] 后再试，最多 [MAX_FIT_RETRY] 次。
     * 重试期间来新的 [fitBounds] 会重新走这一条链，旧尝试的 destroyed 判断会拦住越界执行。
     */
    private fun applyFit(map: AMap, bounds: LatLngBounds, attempt: Int = 0) {
        if (destroyed) return
        val pad = dp(FIT_PADDING_DP)
        try {
            map.animateCamera(
                CameraUpdateFactory.newLatLngBounds(bounds, pad),
                FIT_ANIM_MS,
                object : AMap.CancelableCallback {
                    override fun onFinish() {
                        // 动画完成，相机已落到路线范围，无需额外处理
                    }

                    override fun onCancel() {
                        // 引擎未真正就绪时动画会被取消：隔 [FIT_RETRY_MS] 重试，最多 [MAX_FIT_RETRY] 次
                        if (attempt < MAX_FIT_RETRY && !destroyed) {
                            binding.mapContainer.postDelayed(
                                { applyFit(map, bounds, attempt + 1) },
                                FIT_RETRY_MS
                            )
                        }
                    }
                }
            )
        } catch (e: Exception) {
            // 相机动画在引擎未就绪时可能抛异常：忽略本次，等下一次重绘再发起
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    /**
     * 生成带序号的途经点图标：深灰实心圆 + 白色描边 + 白色数字。
     *
     * 尺寸只比起点/终点略大一点点（[WAYPOINT_ICON_DP] 22dp vs [circleIcon] 的 18dp），
     * 大到刚好能放下一位数字，不会在地图上抢走起终点的视觉焦点。
     * **图标内文字不随系统字体缩放**：位图尺寸是固定像素（[WAYPOINT_ICON_DP] dp），
     * 字号却按 `scaledDensity` 跟着系统字体设置放大时，`fontScale > 1.76` 数字 cap 高
     * 就会超过圆的内圈净空、压到白描边上（开车族里中老年用户常开大号字体，不是理论问题），
     * 所以这里只乘 `density`、不乘 `scaledDensity`。
     * 描边公式与 [circleIcon] 完全相同（`strokeWidth = size / 8f`，圆半径 `center - size / 8f`），
     * 所以两类标记是同一套风格，只是途经点中间多一个序号 ——
     * 序号解决「多个灰点时看不出哪个在前」的问题。
     *
     * @param index  途经点在整条路线里的**1 基序号**（起点是 0，第一个途经点就是 1），
     *               与行程单编辑页的序号、`route_plan_point_num` 文案一致。
     * @param sizePx 图标边长（像素），调用方按 dp 换算后传入。
     */
    private fun waypointIcon(index: Int, sizePx: Int): BitmapDescriptor {
        waypointIconCache[index]?.let { return it }
        val size = sizePx.coerceAtLeast(1)
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val center = size / 2f

        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = WAYPOINT_FILL_COLOR
            style = Paint.Style.FILL
        }
        // 与 circleIcon() 同一条公式：描边宽度按边长取 1/8，圆半径收缩同样的量，白边不被裁掉
        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = size / 8f
        }
        canvas.drawCircle(center, center, center - size / 8f, fill)
        canvas.drawCircle(center, center, center - size / 8f, stroke)

        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            // 只乘 density：图标位图尺寸固定，跟随 scaledDensity 会把数字放大到压住白描边
            textSize = WAYPOINT_TEXT_SP * resources.displayMetrics.density
            typeface = Typeface.DEFAULT_BOLD
        }
        val label = index.toString()
        // 水平居中：measureText 拿到这个数字的实际像素宽，左起点 = 圆心 - 半宽
        val x = center - text.measureText(label) / 2f
        // 垂直居中：只用 ascent/descent 的中点。
        // 不能用 fontMetrics.top —— top 比 ascent 更靠上（含字体行距留白），
        // 按 top 居中会把数字整体推高，视觉上数字贴在圆的上半部。
        val fm = text.fontMetrics
        val baseline = center - (fm.ascent + fm.descent) / 2f
        canvas.drawText(label, x, baseline, text)

        val icon = BitmapDescriptorFactory.fromBitmap(bitmap)
        waypointIconCache[index] = icon
        return icon
    }

    /** `"lon,lat"` -> LatLng；非法返回 null（高德经纬度顺序是「经度在前」）。 */
    private fun parseLonLat(value: String): LatLng? {
        val v = value.trim()
        if (!AmapClient.isLonLat(v)) return null
        val parts = v.split(",")
        val lng = parts.getOrNull(0)?.trim()?.toDoubleOrNull() ?: return null
        val lat = parts.getOrNull(1)?.trim()?.toDoubleOrNull() ?: return null
        return LatLng(lat, lng)
    }

    /**
     * 画一个带白边的圆点作为**起点/终点**标记（按颜色资源着色）。
     *
     * 不用 `BitmapDescriptorFactory.defaultMarker(hue)` 是因为自绘更容易和下面的
     * [waypointIcon] 保持同一套尺寸/描边规格，也不依赖任何图片资源。
     * 途经点不走这里 —— 它们要带序号，见 [waypointIcon]；
     * 两者是同一档尺寸（18dp vs 22dp）与同一个描边公式，风格一致。
     */
    private fun circleIcon(colorRes: Int): BitmapDescriptor {
        iconCache[colorRes]?.let { return it }
        val size = (18 * resources.displayMetrics.density).toInt().coerceAtLeast(24)
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val center = size / 2f
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ContextCompat.getColor(this@RouteEditActivity, colorRes)
            style = Paint.Style.FILL
        }
        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = size / 8f
        }
        canvas.drawCircle(center, center, center - size / 8f, fill)
        canvas.drawCircle(center, center, center - size / 8f, stroke)
        val icon = BitmapDescriptorFactory.fromBitmap(bitmap)
        iconCache[colorRes] = icon
        return icon
    }

    // =====================================================================
    // 保存
    // =====================================================================

    /**
     * 保存：只写本地存储，**不发任何网络请求**。
     *
     * 校验沿用旧页的规则：
     * - 名称、起点、终点必填；
     * - 配了 Key 时起点/终点必须有坐标；
     * - 途经点坐标「全有或全无」（由 [RoutePointCodec.encode] 保证，这里拦住半截数据）。
     * 未配 Key 时允许纯文字保存（整条链路走 mock）。
     */
    private fun save() {
        val name = binding.etName.text.toString().trim()
        val dir = if (binding.rgDir.checkedRadioButtonId == R.id.rbWork) DIR_WORK else DIR_HOME

        val clean = points.filter { it.name.isNotBlank() || it.location.isNotBlank() }
        if (name.isEmpty() || clean.size < 2) {
            toast(getString(R.string.err_required))
            return
        }
        val origin = clean.first()
        val dest = clean.last()
        if (origin.name.isBlank() || dest.name.isBlank()) {
            toast(getString(R.string.err_required))
            return
        }

        val requireCoord = amapKey.isNotBlank()
        for (i in 1 until clean.size - 1) {
            if (clean[i].name.isBlank()) {
                toast(getString(R.string.route_plan_err_name, i + 1))
                return
            }
        }
        if (requireCoord) {
            if (!AmapClient.isLonLat(origin.location)) {
                toast(getString(R.string.err_need_pick, getString(R.string.poi_field_origin)))
                return
            }
            if (!AmapClient.isLonLat(dest.location)) {
                toast(getString(R.string.err_need_pick, getString(R.string.poi_field_dest)))
                return
            }
            for (i in 1 until clean.size - 1) {
                val p = clean[i]
                if (!AmapClient.isLonLat(p.location)) {
                    toast(getString(R.string.err_wp_no_coord, p.name))
                    return
                }
            }
        }

        val base = Route(
            id = editingId ?: RouteStore.nextId(),
            name = name,
            direction = dir,
            originText = "",
            destText = ""
        )
        val route = RoutePointCodec.encode(base, clean, name)
        if (route == null) {
            toast(getString(R.string.err_required))
            return
        }

        if (editingId != null) RouteStore.update(this, route) else RouteStore.add(this, route)
        // 勾选「记住」且保存成功后才写默认值：地址取自 clean 首尾的 RoutePoint（picker 回填时有值），
        // 不能从 Route 取（Route 没有 address 字段），否则行程单里「✓ + 地址」状态会丢。
        if (binding.cbRememberEndpoints.isChecked) {
            val defaults = Prefs.getDefaultEndpoints(this).toMutableMap()
            defaults[dir] = DefaultEndpoints(clean.first().copy(), clean.last().copy())
            Prefs.setDefaultEndpoints(this, defaults)
            toast(getString(R.string.default_endpoints_saved, dirLabel(dir)))
        } else {
            toast(
                if (!requireCoord && (route.originCoord.isBlank() || route.destCoord.isBlank())) {
                    getString(R.string.saved_no_key)
                } else {
                    getString(R.string.saved_ok)
                }
            )
        }
        finish()
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    companion object {
        /** 途经点上限：与行程单编辑页共用同一个数字（5 个） */
        const val MAX_WAYPOINTS = 5

        private const val EXTRA_POINTS = "points"
        // 复制为新路线：与 EXTRA_POINTS（行程单页回传协议）刻意分开，避免两套协议串味
        private const val EXTRA_COPY_POINTS = "copy_points"
        private const val EXTRA_COPY_NAME = "copy_name"
        private const val EXTRA_REMEMBER_ENDPOINTS = "remember_endpoints"
        private const val PREVIEW_ID = "preview"

        /** 改动防抖：与 POI 搜索同一档 */
        private const val DEBOUNCE_MS = 400L

        /** 折线彩色线宽（像素）。16px ≈ 5.3dp @3x。 */
        private const val POLYLINE_WIDTH_PX = 16f

        /** 折线白色描边宽度（像素）。比彩线宽 10px，两侧各露出约 5px 的白边。 */
        private const val OUTLINE_WIDTH_PX = 26f

        /** 路线适配的边距（dp）：交给 SDK 两参 newLatLngBounds 的 padding，路线不贴屏幕边。 */
        private const val FIT_PADDING_DP = 24

        /** 适配动画时长（ms）。SDK 的 animateCamera 第二参是 long，必须是 Long 字面量。 */
        private const val FIT_ANIM_MS = 300L

        /** 适配重试上限：引擎未就绪时动画会被取消，onCancel 后再试，最多 3 次。 */
        private const val MAX_FIT_RETRY = 3

        /** 适配重试间隔（ms）。 */
        private const val FIT_RETRY_MS = 500L

        /** 单点定位缩放：没有范围可算，直接给一个街区级的固定倍数。 */
        private const val SINGLE_POINT_ZOOM = 15f

        /**
         * 途经点图标边长（dp）。只比起点/终点的 18dp 略大一点点 ——
         * 大到刚好放得下一位数字，又不至于在地图上比起终点更抢眼。
         */
        private const val WAYPOINT_ICON_DP = 22

        /** 途经点序号字号（sp）。随 22dp 的圆一起缩小，否则数字会顶到白边上。 */
        private const val WAYPOINT_TEXT_SP = 11f

        /** 途经点圆点底色（深灰）：与起点绿/终点红拉开，且能在浅色底图上站住。 */
        private val WAYPOINT_FILL_COLOR = Color.parseColor("#616161")
    }
}
