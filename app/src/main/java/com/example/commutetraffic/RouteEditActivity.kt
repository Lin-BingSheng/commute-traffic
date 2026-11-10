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
import androidx.core.view.doOnLayout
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
import com.example.commutetraffic.util.RoutePointCodec
import com.example.commutetraffic.util.TrafficUtils
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 路线编辑页（地图式）。
 *
 * ### 为什么从「表单」改成「地图」
 * 用户的原始诉求是：**加完起终点后，先在地图上确认这条路线是不是自己想走的**，
 * 不对就加途经点修正，确认无误再保存。表单里的静态地图只能看一个点，做不到这件事，
 * 所以这一页改成：地图铺底 + 浮层行程单 + 底部耗时/名称/保存，路线按实时路况染色。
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
     * 地图未就绪时暂存的相机操作：onMapLoaded 回调触发时取最新一份执行后清空。
     * 重绘会多次调 [fitBounds]、每次覆盖旧 action —— 这是有意的：
     * onMapLoaded 只触发一次，执行的自然是最新也最完整的那份 bounds。
     */
    private var pendingCamera: (() -> Unit)? = null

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
            points.add(RoutePoint("", ""))
            points.add(RoutePoint("", ""))
        }
        // 旋转重建：未保存的编辑内容优先于存储里的旧数据
        pointsFromBundle(savedInstanceState)?.let {
            points.clear()
            points.addAll(it)
        }

        binding.rgDir.check(if (direction == DIR_WORK) R.id.rbWork else R.id.rbHome)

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
        // 地图引擎就绪前所有相机更新都会静默失败（相机停在 SDK 默认位置），
        // 所以这里不再先设一个初始中心，只注册就绪回调，把首次相机操作交给 onMapLoaded 后执行。
        map.setOnMapLoadedListener {
            mapLoaded = true
            val action = pendingCamera
            pendingCamera = null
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
    }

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
        for ((index, point) in clean.withIndex()) {
            val ll = parseLonLat(point.location)
            if (ll == null) continue
            boundsPoints.add(ll)
            val isOrigin = index == 0
            val isDest = index == clean.size - 1
            // 起点/终点保持原来的绿/红圆点；途经点改成「深灰圆 + 白色序号」——
            // 全是同一个灰点时看不出哪个是第 1 个、哪个是第 2 个。
            // 序号 = index：起点是 0，所以第一个途经点正好是 1（与行程单编辑页一致）。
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
                    .position(ll)
                    .icon(icon)
                    .anchor(0.5f, 0.5f)
                    .title(title)
            )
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
     * 让整条路线自动落进地图上看得见的那块区域。
     *
     * 顶部行程单卡片和底部面板会盖住地图一截，遮挡高度要等控件量完布局才准，
     * 太早问拿到的是 0，所以先等两个容器都布局完，再用 post 延后一帧，
     * 再交给 [applyBounds] 算缩放和中心；单点分支同样用 [shiftedNorth] 做像素偏移校正。
     * 相机更新必须等 onMapLoaded：MapView 刚创建、引擎未就绪时 moveCamera 会静默失败、
     * 相机停在 SDK 默认位置 —— 未就绪时把整段相机操作存进 [pendingCamera]，
     * 由 onMapLoaded 回调取最新一份执行。
     * 只有一个点时没范围可算缩放，但仍要和多点一样把落点挪到可见区中心，
     * 不然这个点会停在控件中心、被顶部卡片压住。
     */
    private fun fitBounds(points: List<LatLng>) {
        val map = aMap ?: return
        if (points.isEmpty()) return
        if (points.size == 1) {
            // 遮挡高度要等布局量完才准，所以单点也等两个容器布局完、再 post 延后一帧；
            // 之后用纯数学的 Web Mercator 像素偏移，把这个点从控件中心挪到可见区中心。
            val action = {
                binding.overlayRoot.doOnLayout {
                    binding.mapContainer.doOnLayout {
                        binding.mapContainer.post {
                            if (destroyed) return@post
                            try {
                                val mapH = binding.mapContainer.height
                                val cy = (overlappedTopPx() + mapH - overlappedBottomPx()) / 2
                                val d = cy.toDouble() - mapH / 2.0
                                val zoom = 15f
                                val center = points[0]
                                val shifted = shiftedNorth(center, zoom, d)
                                map.moveCamera(CameraUpdateFactory.newLatLngZoom(shifted, zoom))
                            } catch (e: Exception) {
                                // 地图未就绪时相机更新可能抛异常：不影响已画出的标记
                            }
                        }
                    }
                }
            }
            // 引擎未就绪时 moveCamera 会静默失败，先存不执行，等 onMapLoaded 回调取这份最新 action
            if (!mapLoaded) {
                pendingCamera = action
                return
            }
            action.invoke()
            return
        }
        val bounds = try {
            val builder = LatLngBounds.Builder()
            for (p in points) builder.include(p)
            builder.build()
        } catch (e: Exception) {
            return
        }
        // 遮挡高度要等控件量完布局才准，首次重绘时高度还是 0；
        // doOnLayout 只保证 View 测量完成，不保证地图 surface / 相机内部状态就位，
        // 所以最内层再 post 一帧，在已完成布局时也只是延后一帧，肉眼无感。
        val action = {
            binding.overlayRoot.doOnLayout {
                binding.mapContainer.doOnLayout {
                    binding.mapContainer.post {
                        if (destroyed) return@post
                        applyBounds(map, bounds)
                    }
                }
            }
        }
        // 引擎未就绪时 moveCamera 会静默失败，先存不执行，等 onMapLoaded 回调取这份最新 action
        if (!mapLoaded) {
            pendingCamera = action
            return
        }
        action.invoke()
    }

    /**
     * 把整条路线摆进顶部卡片和底部面板之间那块看得见的区域。
     *
     * newLatLngBounds 四参在 10.0.600 真机上不生效（zoom 停在 SDK 默认整数、中心恒在默认
     * 位置，从未移到路线范围），所以缩放改为自己按 Web Mercator 反推：整条路线恰好铺满
     * 可见区时所需的世界宽度 world = min(可见宽·360/经度跨度, 可见高/Mercator y 跨度)，
     * 而 world = 256·2^zoom·density，解出 zoom 后用已验证生效的 newLatLngZoom 把相机移到
     * 路线中心。第二步要让画面内容下移 d = cy - mapH/2 像素（cy 为可见区中心），
     * 等价于把相机中心向北移动 d 像素对应的纬度：[shiftedNorth] 用 Web Mercator 把中心点
     * 换算成世界像素 y、减去 d 再反算回纬度，全程只做纯数学运算，不依赖任何地图渲染状态。
     *
     * 不用 SDK 的屏幕点反算：MapView 刚创建、引擎未就绪时那套反算会返回无效经纬度，
     * 把地图带到没有瓦片的区域；而相机位置的读取是同步可靠的，缩放与目标点都从这里拿。
     * 相机更新本身也必须等 onMapLoaded：引擎未就绪时 moveCamera 会静默失败、
     * 相机停在 SDK 默认位置 —— 本函数只由 [fitBounds] 在就绪后（或 onMapLoaded 回调里）调用。
     */
    private fun applyBounds(map: AMap, bounds: LatLngBounds) {
        if (destroyed) return
        val mapW = binding.mapContainer.width
        val mapH = binding.mapContainer.height
        val cardH = overlappedTopPx()
        val panelH = overlappedBottomPx()
        val gutter = dp(SIDE_GUTTER_DP)
        val visibleW = mapW - 2 * gutter
        val visibleH = mapH - cardH - panelH - 2 * gutter
        // 可见区被算成非正数时，拿它给地图算缩放没有意义，此时一步都不做，直接放弃本次校正
        if (visibleW <= 0 || visibleH <= 0) return
        val cy = (cardH + mapH - panelH) / 2

        val fmt2 = { v: Double -> java.lang.String.format(java.util.Locale.US, "%.2f", v) }
        val fmt4 = { v: Double -> java.lang.String.format(java.util.Locale.US, "%.4f", v) }
        // 诊断值全部拼进同一行、关键值排在最前，真机 Toast 不换行就能一次读全。
        // 异常或回退时没读到的值留成 na、fb 置 1，一眼分辨走的是哪条路。
        var z1 = "na"
        var dText = "na"
        var lat2 = "na"
        var fb = 0
        fun showDiag() {
            Toast.makeText(
                this@RouteEditActivity,
                "fit2 z=$z1 d=$dText lat=$lat2 fb=$fb",
                Toast.LENGTH_LONG
            ).show()
        }
        try {
            // newLatLngBounds 四参在 10.0.600 真机上不生效（zoom 停在 SDK 默认、中心不动），
            // 缩放改为自己按 Web Mercator 反推：整条路线恰好铺进可见区时
            // world = min(可见宽·360/经度跨度, 可见高/Mercator y 跨度)，而 world = 256·2^zoom·density。
            val sw = bounds.southwest
            val ne = bounds.northeast
            val center = LatLng((sw.latitude + ne.latitude) / 2.0, (sw.longitude + ne.longitude) / 2.0)
            val spanLng = ((ne.longitude - sw.longitude + 360.0) % 360.0).coerceAtLeast(1e-9)
            val spanYn = (mercatorYn(sw.latitude) - mercatorYn(ne.latitude)).coerceAtLeast(1e-12)
            val worldNeeded = minOf(
                visibleW.toDouble() * 360.0 / spanLng,
                visibleH.toDouble() / spanYn
            )
            var zoomNeeded = (Math.log(worldNeeded / (256.0 * resources.displayMetrics.density)) / Math.log(2.0)).toFloat()
            zoomNeeded = (zoomNeeded - 0.15f).coerceIn(3f, 20f)   // 留 0.15 级余量，路线不贴边被裁
            map.moveCamera(CameraUpdateFactory.newLatLngZoom(center, zoomNeeded))
            val cam = map.getCameraPosition()
            val zoom = cam.zoom
            val target = cam.target
            if (zoom.isNaN() || zoom.isInfinite() || zoom < 3f || zoom > 20f || target == null) {
                // 读数异常说明地图状态不可靠，第一步已把路线中心设进视野，
                // 此时不再二次改动相机，避免把画面推到错误位置。
                fb = 1
                showDiag()
                return
            }
            z1 = fmt2(zoom.toDouble())
            val d = cy.toDouble() - mapH / 2.0
            dText = Math.round(d).toString()
            // 可见区中心几乎与控件中心重合时无需校正，避免多余的相机跳变
            if (Math.abs(d) >= 1.0) {
                val shifted = shiftedNorth(target, zoom, d)
                map.moveCamera(CameraUpdateFactory.newLatLngZoom(shifted, zoom))
            }
            // 第二步之后再读一次最终相机，拿到实际生效的中心纬度
            val cam2 = map.getCameraPosition()
            cam2.target?.let { lat2 = fmt4(it.latitude) }
        } catch (e: Exception) {
            // 点几乎重合 / 地图未就绪时相机更新可能抛异常：不影响已画出的线，诊断里标记成回退
            fb = 1
        }
        showDiag()
    }

    /**
     * 把相机中心向北平移 shiftPx 个屏幕像素对应的纬度（Web Mercator）。
     *
     * 不用 SDK 的屏幕点反算：MapView 刚创建、引擎未就绪时那套反算会返回无效经纬度，
     * 把地图带到没有瓦片的区域。世界像素边长由缩放级别和
     * 屏幕密度共同决定，这里先用 [mercatorYn] 正算中心点的归一化 y，
     * 向北平移 shiftPx 再反算回纬度。
     *
     * 量纲必须对齐：shiftPx（调用方传进来的 d）来自 View 的宽高，是设备像素；而标准的
     * 256 * 2^zoom 是密度无关像素，必须再乘上 density 换算成设备像素，否则 d 会被
     * 放大 density 倍，相机中心会被推离真实位置十几公里。
     *
     * @param center  当前相机中心（第一步缩放定下后的目标点）
     * @param zoom    当前缩放级别
     * @param shiftPx 需要向北平移的屏幕像素数（设备像素）
     */
    private fun shiftedNorth(center: LatLng, zoom: Float, shiftPx: Double): LatLng {
        val world = 256.0 * Math.pow(2.0, zoom.toDouble()) * resources.displayMetrics.density.toDouble()
        val yn = mercatorYn(center.latitude)
        val yPx = yn * world - shiftPx
        val lat = Math.toDegrees(Math.atan(Math.sinh(Math.PI * (1.0 - 2.0 * yPx / world))))
        return LatLng(lat.coerceIn(-85.0, 85.0), center.longitude)
    }

    /** Web Mercator 归一化 y（0=北极，1=南极），向南增大。 */
    private fun mercatorYn(latDeg: Double): Double {
        val r = Math.toRadians(latDeg.coerceIn(-85.0, 85.0))
        return (1.0 - Math.log(Math.tan(r) + 1.0 / Math.cos(r)) / Math.PI) / 2.0
    }

    /**
     * 顶部浮层（[ActivityRouteEditBinding.overlayRoot]：返回键 + 行程单卡片 + 操作按钮）
     * 实际压住地图的高度（像素）。按「浮层底边 - 地图顶边」实测，不做常量估算。
     * 返回 0 表示还没布局完成（或浮层不可见），调用方据此走兜底路径。
     */
    private fun overlappedTopPx(): Int {
        if (binding.overlayRoot.height <= 0 || binding.mapContainer.height <= 0) return 0
        val mapLoc = IntArray(2)
        val overlayLoc = IntArray(2)
        binding.mapContainer.getLocationInWindow(mapLoc)
        binding.overlayRoot.getLocationInWindow(overlayLoc)
        return (overlayLoc[1] + binding.overlayRoot.height - mapLoc[1]).coerceAtLeast(0)
    }

    /**
     * 底部面板（[ActivityRouteEditBinding.bottomPanel]）压住地图的高度（像素）。
     *
     * **当前布局里面板是地图区域的兄弟节点（在地图下方，不覆盖地图），所以这里通常算出 0** ——
     * 仍然实测而不是写死 0：将来若把面板改成浮在地图上（或加了底部导航栏），这里会自动生效，
     * 不会又出现「终点被底部面板压住」。
     */
    private fun overlappedBottomPx(): Int {
        if (binding.bottomPanel.height <= 0 || binding.mapContainer.height <= 0) return 0
        val mapLoc = IntArray(2)
        val panelLoc = IntArray(2)
        binding.mapContainer.getLocationInWindow(mapLoc)
        binding.bottomPanel.getLocationInWindow(panelLoc)
        val mapBottom = mapLoc[1] + binding.mapContainer.height
        return (mapBottom - panelLoc[1]).coerceAtLeast(0)
    }

    /** 布局里写的 dp 值 -> 像素（地图 SDK 的宽度/边距都是像素）。 */
    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    /**
     * 生成带序号的途经点图标：深灰实心圆 + 白色数字。
     * 途经点多的时候只看颜色无法分辨哪个在前、哪个在后，序号直接解决这个问题。
     *
     * @param index  途经点在整条路线里的**1 基序号**（起点是 0，第一个途经点就是 1），
     *               与行程单编辑页的序号、`route_plan_point_num` 文案一致。
     * @param sizePx 圆点直径（像素），调用方按 dp 换算后传入。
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
        canvas.drawCircle(center, center, center, fill)

        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = WAYPOINT_TEXT_SP * resources.displayMetrics.scaledDensity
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
     * 途经点不走这里 —— 它们要带序号，见 [waypointIcon]。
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
        toast(
            if (!requireCoord && (route.originCoord.isBlank() || route.destCoord.isBlank())) {
                getString(R.string.saved_no_key)
            } else {
                getString(R.string.saved_ok)
            }
        )
        finish()
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    companion object {
        /** 途经点上限：与行程单编辑页共用同一个数字（5 个） */
        const val MAX_WAYPOINTS = 5

        private const val EXTRA_POINTS = "points"
        private const val PREVIEW_ID = "preview"

        /** 改动防抖：与 POI 搜索同一档 */
        private const val DEBOUNCE_MS = 400L

        /** 折线彩色线宽（像素）。16px ≈ 5.3dp @3x。 */
        private const val POLYLINE_WIDTH_PX = 16f

        /** 折线白色描边宽度（像素）。比彩线宽 10px，两侧各露出约 5px 的白边。 */
        private const val OUTLINE_WIDTH_PX = 26f

        /** 左右留白（dp）：给地图手势区留出余量。 */
        private const val SIDE_GUTTER_DP = 20

        /** 途经点圆点直径（dp）。比起点/终点的 18dp 大，序号才看得清。 */
        private const val WAYPOINT_ICON_DP = 40

        /** 途经点序号字号（sp）。 */
        private const val WAYPOINT_TEXT_SP = 18f

        /** 途经点圆点底色（深灰）：与起点绿/终点红拉开，且能在浅色底图上站住。 */
        private val WAYPOINT_FILL_COLOR = Color.parseColor("#616161")
    }
}
