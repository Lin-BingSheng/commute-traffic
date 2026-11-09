package com.example.commutetraffic

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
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

    /** 自定义圆点标记缓存（按颜色资源 id），避免每次重绘都新建 bitmap */
    private val iconCache = HashMap<Int, BitmapDescriptor>()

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
        map.moveCamera(CameraUpdateFactory.newLatLngZoom(DEFAULT_CENTER, 13f))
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
            val colorRes = when {
                index == 0 -> R.color.status_smooth
                index == clean.size - 1 -> R.color.status_jam
                else -> R.color.status_unknown
            }
            val title = when {
                index == 0 -> point.name.ifBlank { getString(R.string.poi_field_origin) }
                index == clean.size - 1 -> point.name.ifBlank { getString(R.string.poi_field_dest) }
                else -> getString(R.string.route_plan_point_num, index)
            }
            map.addMarker(
                MarkerOptions()
                    .position(ll)
                    .icon(circleIcon(colorRes))
                    .anchor(0.5f, 0.5f)
                    .title(title)
            )
        }

        if (result != null) {
            for (seg in result.polylineSegments) {
                if (seg.points.size < 2) continue
                val line = seg.points.mapNotNull { parseLonLat(it) }
                if (line.size < 2) continue
                boundsPoints.addAll(line)
                map.addPolyline(
                    PolylineOptions()
                        .addAll(line)
                        .width(POLYLINE_WIDTH_PX)
                        .color(ContextCompat.getColor(this, TrafficUtils.colorRes(seg.status)))
                )
            }
        }

        fitBounds(boundsPoints)
    }

    /** 自动缩放：把所有点包含进视野，四周留 80px 边距。 */
    private fun fitBounds(points: List<LatLng>) {
        val map = aMap ?: return
        if (points.isEmpty()) return
        if (points.size == 1) {
            map.animateCamera(CameraUpdateFactory.newLatLngZoom(points[0], 15f))
            return
        }
        try {
            val builder = LatLngBounds.Builder()
            for (p in points) builder.include(p)
            map.animateCamera(CameraUpdateFactory.newLatLngBounds(builder.build(), BOUNDS_PADDING_PX))
        } catch (e: Exception) {
            // 极端情况下（点几乎重合 / 地图未就绪）newLatLngBounds 可能抛异常：不影响已画出的线
        }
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
     * 画一个带白边的圆点作为标记。
     *
     * 不用 `BitmapDescriptorFactory.defaultMarker(hue)` 是为了拿到**灰色**途经点：
     * 高德的 hue 常量只有红/橙/黄/绿/青/蓝/紫/品红，没有灰色。自己画一个 18dp 的圆点
     * 反而更简单，也不依赖任何图片资源。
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

        /** 折线宽度（像素）。地图缩放后仍清晰可辨，又不至于盖住道路。 */
        private const val POLYLINE_WIDTH_PX = 14f

        /** 自动缩放的四周留白（像素） */
        private const val BOUNDS_PADDING_PX = 80

        private val DEFAULT_CENTER = LatLng(39.909187, 116.397463)
    }
}
