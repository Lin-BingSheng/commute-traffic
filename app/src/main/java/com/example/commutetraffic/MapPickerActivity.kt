package com.example.commutetraffic

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.widget.ImageViewCompat
import com.amap.api.location.AMapLocationClient
import com.amap.api.location.AMapLocationClientOption
import com.amap.api.location.AMapLocationListener
import com.amap.api.maps.AMap
import com.amap.api.maps.CameraUpdateFactory
import com.amap.api.maps.MapView
import com.amap.api.maps.model.CameraPosition
import com.amap.api.maps.model.LatLng
import com.example.commutetraffic.databinding.ActivityMapPickerBinding
import com.example.commutetraffic.model.PoiItem
import com.example.commutetraffic.net.AmapClient
import com.example.commutetraffic.util.AmapSdk
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 地图选点页：全屏地图 + 屏幕中央固定标记 + 底部候选（中心点 / 附近地点）+ 确认。
 *
 * ### 为什么要有这一页
 * 用户的原始诉求：POI 候选「不满足我的希望」，要能在**地图上手动挪准**再带回编辑页。
 * 所以本页的产物只有一件事：一个用户亲手挪出来的 `"lon,lat"`，附带名称与地址。
 *
 * ### 与 SDK 的三条硬约束（顺序错了就是黑屏 / 崩溃）
 * 1. 隐私接口必须在构造 `MapView` **之前**调用（见 [AmapSdk.ensurePrivacy]）；
 * 2. `MapsInitializer.setApiKey` 必须早于 `MapView` 创建（见 [AmapSdk.applyApiKey]）；
 * 3. `MapView` 的五个生命周期方法（onCreate/onResume/onPause/onDestroy/onSaveInstanceState）
 *    必须逐个转发，漏一个就是内存泄漏或旋转后黑屏。
 *
 * 因此 **布局里不写 MapView**，只在「已同意隐私 + 已配置 Key」之后用代码创建；
 * 两个条件不满足时展示闸门页（gateRoot），一个 SDK 对象都不创建 —— 这样「点不同意」
 * 之后再进来不可能崩，也不会白屏。
 *
 * ### QPS 保护（与 RouteEditActivity 同一套思路）
 * 只有 `onCameraChangeFinish`（手指离开、地图停稳）才发请求，并且 400ms 防抖；
 * 逆地理 + 周边搜索**串行**执行、共用一道 [netBusy] 单飞闸门，绝不并发。
 */
class MapPickerActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMapPickerBinding

    /** 主线程 Handler：UI 回填与防抖都走它 */
    private val main = Handler(Looper.getMainLooper())

    /** 单飞闸门：逆地理 + 周边搜索共用，同一时刻只允许一组在途请求 */
    private val netBusy = AtomicBoolean(false)

    private var mapView: MapView? = null
    private var aMap: AMap? = null

    /** 定位客户端：一次性定位，用完即销毁（[onDestroy] 里兜底） */
    private var locationClient: AMapLocationClient? = null

    /** 旋转重建时传给 MapView.onCreate 的 Bundle（与 onSaveInstanceState 是同一个对象） */
    private var mapState: Bundle? = null

    /** Web 服务 Key：逆地理 / 周边搜索用；为空时地图能拖但没有地址与附近地点 */
    private var webKey = ""
    /** Android 平台 Key：地图渲染用；为空时根本不进这一页的内容区 */
    private var androidKey = ""

    private var centerLocation = ""
    private var centerAddress = ""
    private var centerName = ""
    private var centerPending = false
    private val nearby = mutableListOf<PoiItem>()

    /** 当前选中的候选（默认是中心点）；确认时原样回传 */
    private var selected: PoiItem? = null

    private var pending: Runnable? = null
    private var token = 0
    private var destroyed = false

    private val locationPermission = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        val granted = result[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            result[Manifest.permission.ACCESS_COARSE_LOCATION] == true
        if (granted) {
            startLocationOnce()
        } else {
            // 拒绝也能用：地图照样可以手动拖动选点，只是不能一键定位
            toast(getString(R.string.map_picker_locate_denied))
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMapPickerBinding.inflate(layoutInflater)
        setContentView(binding.root)

        webKey = AmapClient.resolveKey(this)
        androidKey = AmapSdk.androidKey(this)
        mapState = savedInstanceState

        alignCenterMarker()

        binding.btnBack.setOnClickListener { finish() }
        binding.btnGateBack.setOnClickListener { finish() }
        binding.btnConfirm.setOnClickListener { confirm() }
        binding.btnLocate.setOnClickListener { locate() }
        binding.btnGateAgree.setOnClickListener {
            AmapSdk.agreePrivacy(this)
            startMapOrGate()
        }

        startMapOrGate()
    }

    // =====================================================================
    // 闸门：隐私 / Key
    // =====================================================================

    /** 三选一：隐私未同意 -> 隐私闸门；Key 为空 -> Key 闸门；否则建地图。 */
    private fun startMapOrGate() {
        androidKey = AmapSdk.androidKey(this)
        if (!AmapSdk.isPrivacyAgreed(this)) {
            showGate(
                titleRes = R.string.map_picker_need_privacy_title,
                messageRes = R.string.map_picker_need_privacy_msg,
                showAgree = true
            )
            return
        }
        if (androidKey.isBlank()) {
            showGate(
                titleRes = R.string.map_picker_need_key_title,
                messageRes = R.string.map_picker_need_key_msg,
                showAgree = false
            )
            return
        }
        setupMap()
    }

    private fun showGate(titleRes: Int, messageRes: Int, showAgree: Boolean) {
        binding.contentRoot.visibility = View.GONE
        binding.gateRoot.visibility = View.VISIBLE
        binding.tvGateTitle.setText(titleRes)
        binding.tvGateMessage.setText(messageRes)
        binding.btnGateAgree.visibility = if (showAgree) View.VISIBLE else View.GONE
    }

    // =====================================================================
    // 地图
    // =====================================================================

    private fun setupMap() {
        if (mapView != null) return
        // 顺序不能动：privacy -> setApiKey -> new MapView
        AmapSdk.ensurePrivacy(this)
        if (!AmapSdk.applyApiKey(this)) {
            showGate(R.string.map_picker_need_key_title, R.string.map_picker_need_key_msg, false)
            return
        }

        val mv = MapView(this)
        binding.mapContainer.addView(
            mv,
            0,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        mv.onCreate(mapState)
        mapState = null
        mapView = mv

        val map = mv.map
        if (map == null) {
            showGate(R.string.map_picker_map_fail_title, R.string.map_picker_map_fail, false)
            return
        }
        aMap = map
        // 初始绿色：还没查之前不能先给用户一个「红点＝查不到」的信号
        tintMarker(R.color.status_smooth)

        // 自带的缩放按钮会挡住地图手势区（右下角还有定位按钮），这里全关掉，只保留双指手势
        map.uiSettings.isZoomControlsEnabled = false
        map.uiSettings.isScaleControlsEnabled = false

        map.setOnCameraChangeListener(object : AMap.OnCameraChangeListener {
            /** 拖动过程中：什么都不做。每次回调都发请求会直接撞 QPS 限制 */
            override fun onCameraChange(position: CameraPosition?) = Unit

            /** 地图停稳：防抖后取中心点 */
            override fun onCameraChangeFinish(position: CameraPosition?) {
                scheduleCenterRequest()
            }
        })

        val fromIntent = parseLonLat(intent.getStringExtra(EXTRA_LOCATION))
        val start = fromIntent ?: DEFAULT_CENTER
        map.moveCamera(CameraUpdateFactory.newLatLngZoom(start, INITIAL_ZOOM))

        // moveCamera 是程序化移动，部分版本不会回调 onCameraChangeFinish（只有手势才回调），
        // 所以首屏必须自己触发一次，否则底部面板会一直是空的。
        scheduleCenterRequest()

        // 没带坐标且有定位权限：自动定位一次并居中（没权限则停在默认点，用户可点右下角按钮申请）
        if (fromIntent == null && hasLocationPermission()) startLocationOnce()

        binding.contentRoot.visibility = View.VISIBLE
        binding.gateRoot.visibility = View.GONE
    }

    /**
     * 让中心标记的**尖端**落在 MapView 中心（而不是图片中心）。
     *
     * 为什么要算：`layout_gravity="center"` 对齐的是图片中心；Material「place」这个 path 的尖端在
     * 24 单位视图的 y=22，图片中心在 y=12，所以尖端本来就比中心低 `(22-12)/24` 个高度。
     * 把整个图片上移同样距离，尖端才正好压在相机中心点上（相机中心 = MapView 中心）。
     *
     * 用 dp 换算而不是等布局测量完再取 `view.height`：布局里的尺寸是固定的 40dp，
     * 换算结果与测量结果完全一致，但不需要等一次 layout（否则首次进入会先错位一帧）。
     * 若改了布局里的尺寸，必须同步改 [CENTER_MARKER_DP]。
     */
    private fun alignCenterMarker() {
        val sizePx = CENTER_MARKER_DP * resources.displayMetrics.density
        binding.ivCenterMarker.translationY = -sizePx * (CENTER_TIP_Y - 12f) / 24f
    }

    // =====================================================================
    // 中心点信息：逆地理 + 周边搜索
    // =====================================================================

    private fun scheduleCenterRequest(delay: Long = DEBOUNCE_MS) {
        if (destroyed) return
        pending?.let { main.removeCallbacks(it) }
        val r = Runnable { requestCenterInfo() }
        pending = r
        main.postDelayed(r, delay)
    }

    private fun requestCenterInfo() {
        if (destroyed) return
        val target = aMap?.cameraPosition?.target ?: return
        val loc = formatLocation(target)

        // 同一个点重复回调（程序化 moveCamera 后很常见）：已经有结果就不必再打一次接口
        val hasInfo = centerAddress.isNotBlank() || nearby.isNotEmpty()
        if (loc == centerLocation && hasInfo && !centerPending) return

        centerLocation = loc
        centerPending = true
        // 位置变了：旧的地址/附近列表都不再对应当前中心点，先清掉再显示「查询中」
        centerAddress = ""
        centerName = ""
        nearby.clear()
        // 地图被拖走了：之前的选中项已经不在中心，先回到「中心点」
        selected = null
        renderCandidates()

        if (webKey.isBlank()) {
            // 只有地图 Key、没有 Web 服务 Key：能拖能确认坐标，但查不到文字
            centerPending = false
            renderCandidates()
            updateMarkerColor()
            return
        }

        if (!netBusy.compareAndSet(false, true)) {
            // 闸门被占：延后重试（本页只有这一条链路，正常只在极端情况下走到）
            scheduleCenterRequest()
            return
        }
        val myToken = ++token
        val ctx = this
        Thread {
            var addr: String? = null
            var list: List<PoiItem> = emptyList()
            try {
                // 串行：个人 Key 的并发额度很紧，逆地理与周边搜索必须排队
                addr = AmapClient.reverseGeocode(ctx, loc)
                list = AmapClient.searchAround(ctx, loc, NEARBY_RADIUS)
            } catch (e: Exception) {
                Log.w(TAG, "center info failed", e)
            } finally {
                netBusy.set(false)
            }
            val gotAddr = addr
            val gotList = list
            main.post {
                if (destroyed || myToken != token) return@post
                centerPending = false
                centerAddress = gotAddr.orEmpty()
                nearby.clear()
                nearby.addAll(gotList.filter { it.location != loc }.take(MAX_NEARBY))
                centerName = nearestName(target)
                renderCandidates()
                updateMarkerColor()
            }
        }.start()
    }

    /**
     * 中心点的名称：取 60 米内最近的那个 POI 名（用户把点挪到某栋楼上时，名字就是那栋楼）；
     * 附近没有足够近的 POI 时用「地图选点」—— 它会被回填进起点/终点输入框，
     * 所以不能写成「位置」这种更抽象的词。
     */
    private fun nearestName(center: LatLng): String {
        var best: PoiItem? = null
        var bestDistance = Double.MAX_VALUE
        for (p in nearby) {
            val ll = parseLonLat(p.location) ?: continue
            val d = distanceMeters(center, ll)
            if (d < bestDistance) {
                bestDistance = d
                best = p
            }
        }
        val nearest = best
        return if (nearest != null && bestDistance <= NEARBY_NAME_RADIUS) nearest.name
        else getString(R.string.map_picker_unnamed)
    }

    // =====================================================================
    // 底部候选渲染
    // =====================================================================

    private fun renderCandidates() {
        binding.llCandidates.removeAllViews()
        if (centerLocation.isBlank()) return

        val centerPoi = PoiItem(
            name = centerName.ifBlank { getString(R.string.map_picker_unnamed) },
            location = centerLocation,
            address = centerAddress,
            cityName = "",
            district = "",
            type = ""
        )
        val rows = ArrayList<PoiItem>(nearby.size + 1)
        rows.add(centerPoi)
        rows.addAll(nearby)

        // 选中态按坐标沿用（刷新前后同一个点不该丢选中），找不到就回到中心点
        val keepLocation = selected?.location
        selected = rows.firstOrNull { it.location == keepLocation } ?: centerPoi

        for ((index, poi) in rows.withIndex()) {
            val row = layoutInflater.inflate(R.layout.item_map_candidate, binding.llCandidates, false)
            val tvName = row.findViewById<TextView>(R.id.tvCandidateName)
            val tvSub = row.findViewById<TextView>(R.id.tvCandidateSub)
            tvName.text = poi.name
            val sub = when {
                index == 0 && centerPending -> getString(R.string.map_picker_querying)
                index == 0 && poi.address.isBlank() && webKey.isBlank() ->
                    getString(R.string.map_picker_no_web_key)
                index == 0 && poi.address.isBlank() -> getString(R.string.map_picker_no_address)
                index == 0 -> poi.address
                else -> AmapClient.poiSubtitle(poi).ifBlank { poi.address }
            }
            tvSub.text = sub
            tvSub.visibility = if (sub.isEmpty()) View.GONE else View.VISIBLE

            val isSelected = poi.location == selected?.location
            row.setBackgroundColor(
                if (isSelected) ContextCompat.getColor(this, R.color.map_candidate_selected)
                else Color.TRANSPARENT
            )
            row.setOnClickListener {
                selected = poi
                renderCandidates()
            }
            binding.llCandidates.addView(row)
        }
    }

    /** 绿色 = 这个位置能查到东西；红色 = 查不到地址也没有附近地点（用户仍可确认坐标）。 */
    private fun updateMarkerColor() {
        val ok = webKey.isBlank() || centerAddress.isNotBlank() || nearby.isNotEmpty()
        tintMarker(if (ok) R.color.status_smooth else R.color.status_jam)
    }

    private fun tintMarker(colorRes: Int) {
        ImageViewCompat.setImageTintList(
            binding.ivCenterMarker,
            ColorStateList.valueOf(ContextCompat.getColor(this, colorRes))
        )
    }

    // =====================================================================
    // 定位
    // =====================================================================

    private fun locate() {
        if (aMap == null) {
            toast(getString(R.string.map_picker_not_ready))
            return
        }
        if (hasLocationPermission()) {
            startLocationOnce()
        } else {
            locationPermission.launch(
                arrayOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION
                )
            )
        }
    }

    private fun hasLocationPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    /** 一次性定位：只为把地图中心挪到当前位置，拿到结果就停，不持续监听。 */
    private fun startLocationOnce() {
        if (aMap == null) return
        if (!AmapSdk.applyApiKey(this)) {
            showGate(R.string.map_picker_need_key_title, R.string.map_picker_need_key_msg, false)
            return
        }
        AmapSdk.ensurePrivacy(this)

        locationClient?.onDestroy()
        locationClient = null

        val client = try {
            AMapLocationClient(applicationContext)
        } catch (e: Exception) {
            // SDK 未就绪 / so 没打进 APK 之类：只提示，不影响手动拖动
            Log.w(TAG, "定位客户端创建失败", e)
            toast(getString(R.string.map_picker_locate_fail))
            return
        }

        val option = AMapLocationClientOption().apply {
            locationMode = AMapLocationClientOption.AMapLocationMode.Hight_Accuracy
            isOnceLocation = true
            isOnceLocationLatest = true
            isNeedAddress = false
            interval = 2000L
        }
        client.setLocationOption(option)
        client.setLocationListener(AMapLocationListener { location ->
            if (location == null) return@AMapLocationListener
            if (location.errorCode != 0) {
                main.post { if (!destroyed) toast(getString(R.string.map_picker_locate_fail)) }
                return@AMapLocationListener
            }
            val lat = location.latitude
            val lng = location.longitude
            main.post {
                if (destroyed) return@post
                aMap?.moveCamera(CameraUpdateFactory.newLatLngZoom(LatLng(lat, lng), INITIAL_ZOOM))
                // 同 setupMap：程序化移动不一定回调 onCameraChangeFinish
                scheduleCenterRequest()
            }
        })
        try {
            client.startLocation()
        } catch (e: Exception) {
            Log.w(TAG, "startLocation 失败", e)
            toast(getString(R.string.map_picker_locate_fail))
        }
        locationClient = client
    }

    // =====================================================================
    // 确认
    // =====================================================================

    private fun confirm() {
        val poi = selected
        if (poi == null || !AmapClient.isLonLat(poi.location)) {
            toast(getString(R.string.map_picker_not_ready))
            return
        }
        val data = Intent()
            .putExtra(EXTRA_LOCATION, poi.location)
            .putExtra(EXTRA_NAME, poi.name)
            .putExtra(EXTRA_ADDRESS, poi.address)
        setResult(RESULT_OK, data)
        finish()
    }

    // =====================================================================
    // 生命周期：MapView 的五个方法必须逐个转发
    // =====================================================================

    override fun onResume() {
        super.onResume()
        mapView?.onResume()
    }

    override fun onPause() {
        mapView?.onPause()
        super.onPause()
    }

    override fun onDestroy() {
        destroyed = true
        pending?.let { main.removeCallbacks(it) }
        pending = null
        locationClient?.onDestroy()
        locationClient = null
        mapView?.onDestroy()
        mapView = null
        aMap = null
        super.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        // 直接写进 Activity 的同一个 Bundle：onCreate 里也是把这个 savedInstanceState
        // 原样传给 MapView.onCreate，两边必须是同一个对象，否则旋转后地图状态对不上。
        mapView?.onSaveInstanceState(outState)
    }

    // =====================================================================
    // 小工具
    // =====================================================================

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    /** `"lon,lat"` -> LatLng；非法返回 null（高德 API 的经纬度顺序是经度在前）。 */
    private fun parseLonLat(value: String?): LatLng? {
        val v = value?.trim().orEmpty()
        if (!AmapClient.isLonLat(v)) return null
        val parts = v.split(",")
        val lng = parts[0].trim().toDoubleOrNull() ?: return null
        val lat = parts[1].trim().toDoubleOrNull() ?: return null
        return LatLng(lat, lng)
    }

    /** LatLng -> `"lon,lat"`，固定 6 位小数（约 0.1 米精度，足够高德接口用）。 */
    private fun formatLocation(p: LatLng): String =
        String.format(Locale.US, "%.6f,%.6f", p.longitude, p.latitude)

    /** 球面距离（米）。只用于「最近 POI 取名字」，不需要高精度。 */
    private fun distanceMeters(a: LatLng, b: LatLng): Double {
        val r = 6371000.0
        val dLat = Math.toRadians(b.latitude - a.latitude)
        val dLng = Math.toRadians(b.longitude - a.longitude)
        val s = Math.sin(dLat / 2) * Math.sin(dLat / 2) +
            Math.cos(Math.toRadians(a.latitude)) * Math.cos(Math.toRadians(b.latitude)) *
            Math.sin(dLng / 2) * Math.sin(dLng / 2)
        return 2 * r * Math.asin(Math.min(1.0, Math.sqrt(s)))
    }

    companion object {
        private const val TAG = "MapPickerActivity"

        /** 回传：`"lon,lat"`（唯一必需项） */
        const val EXTRA_LOCATION = "location"
        const val EXTRA_NAME = "name"
        const val EXTRA_ADDRESS = "address"

        /** 拖动防抖：与编辑页 POI 搜索同一档（连拖时只发最后一次） */
        private const val DEBOUNCE_MS = 400L
        private const val INITIAL_ZOOM = 17f
        private const val NEARBY_RADIUS = 500
        private const val MAX_NEARBY = 8

        /** 中心点 60 米内有 POI 才敢用它的名字当回填名称（再远就可能张冠李戴） */
        private const val NEARBY_NAME_RADIUS = 60.0

        /** Material「place」path 的尖端位于 24 单位视图的 y=22 */
        private const val CENTER_TIP_Y = 22f

        /** 中央标记的边长，必须与 activity_map_picker.xml 里 ivCenterMarker 的 40dp 一致 */
        private const val CENTER_MARKER_DP = 40f

        /** 没带坐标也没定位权限时的默认中心：天安门 */
        private val DEFAULT_CENTER = LatLng(39.909187, 116.397463)
    }
}
