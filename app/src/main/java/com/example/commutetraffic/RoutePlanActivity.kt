package com.example.commutetraffic

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.util.Log
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.amap.api.location.AMapLocationClient
import com.amap.api.location.AMapLocationClientOption
import com.amap.api.location.AMapLocationListener
import com.example.commutetraffic.databinding.ActivityRoutePlanBinding
import com.example.commutetraffic.databinding.ItemRoutePointBinding
import com.example.commutetraffic.model.PoiItem
import com.example.commutetraffic.model.RoutePoint
import com.example.commutetraffic.net.AmapClient
import com.example.commutetraffic.util.AmapSdk
import com.example.commutetraffic.util.PlacePrefsCodec
import com.example.commutetraffic.util.Prefs
import java.util.Collections
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 行程单编辑页：按顺序管理起点 / 途经点 / 终点。
 *
 * ### 角色按**位置**判断，不按数据标记
 * 第 0 行恒为「起点」、最后一行恒为「终点」、中间行是「途经点 N」。拖动后只是位置变了，
 * 拖到中间的那一行自然变成途经点 —— 这正是用户要的「重排行程」语义。
 *
 * ### 一行能做什么
 * - 点地点名 -> 进入输入态（EditText + 下拉候选，400ms 防抖 + 单飞 + 缓存）；
 * - 选中候选 -> 进入 [MapPickerActivity] 微调坐标，确认后回填该行；
 * - 点地图图钉 -> 直接进 [MapPickerActivity]（搜索不可用时也能选点）；
 * - 拖动把手 -> 排序（只在把手上起拖，长按整行不拖）；
 * - ✕ -> 删除（起点/终点不可删，至少保留 2 个点）。
 *
 * ### 返回
 * `[完成]` 时把 `ArrayList<RoutePoint>` 通过 Intent 回传给地图页（Serializable，见 `RoutePoint`）。
 * 未配 Key 时允许只有文字、没有坐标（保留「不配 Key 也能演示」这条路径）。
 */
class RoutePlanActivity : AppCompatActivity() {

    private lateinit var binding: ActivityRoutePlanBinding

    private val main = Handler(Looper.getMainLooper())

    /** 全页单飞闸门：行内搜索与周边建议共用 */
    private val netBusy = AtomicBoolean(false)

    private var destroyed = false
    private var amapKey = ""

    /** 有序点列表（第 0 个起点、最后一个终点） */
    private val points = mutableListOf<RoutePoint>()

    /** 当前处于输入态的行；-1 表示没有 */
    private var editingPos = -1

    /** 当前聚焦的行：顶部「附近地点」点击后填到这一行 */
    private var focusPos = 0

    private lateinit var adapter: PointAdapter
    private lateinit var touchHelper: ItemTouchHelper

    private var searchToken = 0
    private var searchPending: Runnable? = null
    private var cacheQuery = ""
    private var cacheResult: List<PoiItem> = emptyList()

    /** 程序化 setText 期间抑制 TextWatcher */
    private var suppressWatcher = false

    /** 正在等待地图选点结果的行 */
    private var pickingPos = -1

    private var suggestToken = 0
    private var locationClient: AMapLocationClient? = null

    private val mapPicker = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode != Activity.RESULT_OK) return@registerForActivityResult
        fillFromPicker(result.data)
    }

    private val locationPermission = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        val granted = result[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            result[Manifest.permission.ACCESS_COARSE_LOCATION] == true
        if (granted) startLocationOnce() else toast(getString(R.string.route_plan_locate_denied))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityRoutePlanBinding.inflate(layoutInflater)
        setContentView(binding.root)

        amapKey = AmapClient.resolveKey(this)

        pointsFromIntent(intent)?.let { points.addAll(it) }
        if (points.size < 2) {
            points.clear()
            points.add(RoutePoint("", ""))
            points.add(RoutePoint("", ""))
        }
        focusPos = intent.getIntExtra(EXTRA_FOCUS, 0).coerceIn(0, points.size - 1)
        if (intent.getBooleanExtra(EXTRA_INSERT_BEFORE_DEST, false)) {
            insertEmptyBeforeDest()
        }
        pointsFromBundle(savedInstanceState)?.let {
            points.clear()
            points.addAll(it)
            editingPos = savedInstanceState?.getInt(EXTRA_EDITING_POS, -1) ?: -1
            pickingPos = savedInstanceState?.getInt(EXTRA_PICKING_POS, -1) ?: -1
            focusPos = (savedInstanceState?.getInt(EXTRA_FOCUS_STATE, focusPos) ?: focusPos)
                .coerceIn(0, points.size - 1)
        }

        binding.btnBack.setOnClickListener { cancelAndFinish() }
        binding.btnDone.setOnClickListener { finishWithResult() }
        binding.btnAddWaypoint.setOnClickListener { addWaypoint() }
        binding.btnMyLocation.setOnClickListener { locate() }

        setupList()
        renderAddHint()
        renderFavPlaces()
        loadSuggestions()

        binding.rvPoints.post { beginEdit(focusPos) }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = cancelAndFinish()
        })
    }

    override fun onDestroy() {
        destroyed = true
        searchPending?.let { main.removeCallbacks(it) }
        searchPending = null
        locationClient?.onDestroy()
        locationClient = null
        super.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putSerializable(EXTRA_POINTS, ArrayList(points))
        outState.putInt(EXTRA_EDITING_POS, editingPos)
        outState.putInt(EXTRA_PICKING_POS, pickingPos)
        outState.putInt(EXTRA_FOCUS_STATE, focusPos)
    }

    // =====================================================================
    // 列表与拖动排序
    // =====================================================================

    private fun setupList() {
        adapter = PointAdapter()
        binding.rvPoints.layoutManager = LinearLayoutManager(this)
        binding.rvPoints.adapter = adapter

        touchHelper = ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(
            ItemTouchHelper.UP or ItemTouchHelper.DOWN, 0
        ) {
            @Suppress("DEPRECATION")
            override fun onMove(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
                target: RecyclerView.ViewHolder
            ): Boolean {
                val from = viewHolder.adapterPosition
                val to = target.adapterPosition
                if (from == RecyclerView.NO_POSITION || to == RecyclerView.NO_POSITION) return false
                // 直接改数据源：回传时列表顺序就是 RoutePoint 的顺序
                Collections.swap(points, from, to)
                editingPos = -1
                adapter.notifyItemMoved(from, to)
                // 序号读的是 position：交换后两端都要重绑才能刷新
                adapter.notifyItemRangeChanged(minOf(from, to), Math.abs(to - from) + 1)
                return true
            }

            override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) = Unit

            /** 只在把手上起拖（见 PointAdapter.onCreateViewHolder），长按整行不拖 */
            override fun isLongPressDragEnabled(): Boolean = false
        })
        touchHelper.attachToRecyclerView(binding.rvPoints)
    }

    /**
     * 行程单一行（起点/途经/终点共用）。
     *
     * 刻意放在 Activity 层级而不是 Adapter 内部：如果写成 `Adapter<PointAdapter.VH>` 并在
     * Adapter 体内声明 `class VH`，Kotlin 会报 "Class is not allowed here"（泛型参数里自引用
     * 内部嵌套类导致声明位置被误判）。挪到外面就没有这个问题。
     */
    class PointVH(val b: ItemRoutePointBinding) : RecyclerView.ViewHolder(b.root)

    private inner class PointAdapter : RecyclerView.Adapter<PointVH>() {

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PointVH {
            val vh = PointVH(ItemRoutePointBinding.inflate(layoutInflater, parent, false))
            val b = vh.b

            b.tvPointName.setOnClickListener {
                val pos = adapterPositionOf(vh)
                if (pos >= 0) beginEdit(pos)
            }
            b.btnPointMap.setOnClickListener {
                val pos = adapterPositionOf(vh)
                if (pos >= 0) openPickerFor(pos)
            }
            b.btnPointRemove.setOnClickListener {
                val pos = adapterPositionOf(vh)
                if (pos >= 0) removePoint(pos)
            }
            b.ivDragHandle.setOnTouchListener { _, event ->
                if (event.actionMasked == MotionEvent.ACTION_DOWN) touchHelper.startDrag(vh)
                false
            }
            b.etPointName.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) {
                    if (suppressWatcher) return
                    val pos = adapterPositionOf(vh)
                    if (pos >= 0) onQueryChanged(pos, s?.toString().orEmpty())
                }
            })
            b.etPointName.setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_DONE || actionId == EditorInfo.IME_ACTION_SEARCH) {
                    commitActiveText()
                    true
                } else {
                    false
                }
            }
            return vh
        }

        override fun getItemCount(): Int = points.size

        override fun onBindViewHolder(holder: PointVH, position: Int) {
            val b = holder.b
            val point = points[position]
            val last = points.size - 1

            b.tvPointIndex.text = when (position) {
                0 -> getString(R.string.route_plan_index_origin)
                last -> getString(R.string.route_plan_index_dest)
                else -> position.toString()
            }

            val editing = position == editingPos
            b.tvPointName.visibility = if (editing) View.GONE else View.VISIBLE
            b.etPointName.visibility = if (editing) View.VISIBLE else View.GONE
            // 非编辑态的行必须收起候选列表（回收复用的行可能残留上一行的下拉）
            if (!editing) b.llPointResults.visibility = View.GONE

            b.tvPointName.text = point.name.ifBlank { getString(R.string.route_plan_name_hint) }
            // 占位词是文字：用 status_unknown_text（深灰），不用填充色
            b.tvPointName.setTextColor(
                ContextCompat.getColor(
                    this@RoutePlanActivity,
                    if (point.name.isBlank()) R.color.status_unknown_text else R.color.text_primary
                )
            )
            renderPointStatus(b, point)

            if (editing) {
                // 只在「这一行刚进入输入态」时灌一次文本。
                // 如果每次重绑都 setText，滚动/刷新会把用户正在输入的关键词覆盖掉
                // （搜索下拉撑高行时很容易触发重绑）。tag 记录当前 EditText 属于哪一行。
                if (b.etPointName.tag != position) {
                    b.etPointName.tag = position
                    suppressWatcher = true
                    b.etPointName.setText(point.name)
                    b.etPointName.setSelection(b.etPointName.text.length)
                    suppressWatcher = false
                }
            } else {
                b.etPointName.tag = null
            }
        }

        @Suppress("DEPRECATION")
        private fun adapterPositionOf(holder: RecyclerView.ViewHolder): Int =
            holder.adapterPosition
    }

    private fun renderPointStatus(b: ItemRoutePointBinding, point: RoutePoint) {
        val hasCoord = AmapClient.isLonLat(point.location)
        val text = when {
            hasCoord && point.address.isNotBlank() -> "✓ " + point.address
            hasCoord -> getString(R.string.route_plan_legacy_coord)
            point.name.isNotBlank() -> getString(R.string.route_plan_need_coord)
            else -> ""
        }
        b.tvPointStatus.text = text
        b.tvPointStatus.visibility = if (text.isEmpty()) View.GONE else View.VISIBLE
        // 行内状态是文字：用 *_text 深色调，保证在浅色行底上的可读性
        b.tvPointStatus.setTextColor(
            ContextCompat.getColor(
                this@RoutePlanActivity,
                if (hasCoord) R.color.status_smooth_text else R.color.status_jam_text
            )
        )
    }

    // =====================================================================
    // 行内编辑 / 搜索
    // =====================================================================

    private fun beginEdit(pos: Int) {
        if (destroyed || pos !in points.indices) return
        // 切到另一行前，先把上一行还没提交的文字落下来（否则切换行会丢输入）
        if (editingPos != pos) commitActiveText()
        val old = editingPos
        editingPos = pos
        focusPos = pos
        hideResults(pos)
        if (old != pos && old in points.indices) adapter.notifyItemChanged(old)
        adapter.notifyItemChanged(pos)

        binding.rvPoints.post {
            if (destroyed || editingPos != pos) return@post
            val vh = binding.rvPoints.findViewHolderForAdapterPosition(pos) as? PointVH ?: return@post
            vh.b.etPointName.requestFocus()
            vh.b.etPointName.setSelection(vh.b.etPointName.text.length)
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.showSoftInput(vh.b.etPointName, InputMethodManager.SHOW_IMPLICIT)
        }
    }

    /** 输入变化：作废旧搜索 -> 命中缓存直接渲染 -> 否则防抖后再搜。 */
    private fun onQueryChanged(pos: Int, text: String) {
        editingPos = pos
        focusPos = pos
        val q = text.trim()
        cancelPendingSearch()
        searchToken++
        hideResults(pos)

        if (q.isEmpty()) {
            showBaseStatus(pos)
            return
        }
        if (amapKey.isBlank()) {
            showRowStatus(pos, getString(R.string.poi_no_key), R.color.status_jam_text)
            return
        }
        if (q == cacheQuery) {
            renderResults(pos, cacheResult)
            return
        }
        showRowStatus(pos, getString(R.string.poi_status_searching), R.color.status_unknown_text)
        scheduleSearch(pos, q)
    }

    private fun scheduleSearch(pos: Int, query: String) {
        cancelPendingSearch()
        val token = searchToken
        val runnable = Runnable { startSearch(pos, query, token) }
        searchPending = runnable
        main.postDelayed(runnable, DEBOUNCE_MS)
    }

    private fun cancelPendingSearch() {
        searchPending?.let { main.removeCallbacks(it) }
        searchPending = null
    }

    private fun startSearch(pos: Int, query: String, token: Int) {
        if (destroyed || token != searchToken) return
        if (!netBusy.compareAndSet(false, true)) {
            // 已有在途请求：延后重试，只保留一个待发任务
            main.postDelayed({ startSearch(pos, query, token) }, DEBOUNCE_MS)
            return
        }
        Thread {
            val list = try {
                AmapClient.searchPoi(this@RoutePlanActivity, query)
            } catch (e: Exception) {
                emptyList<PoiItem>()
            } finally {
                netBusy.set(false)
            }
            main.post {
                if (destroyed || token != searchToken) return@post
                cacheQuery = query
                cacheResult = list
                renderResults(pos, list)
            }
        }.start()
    }

    private fun renderResults(pos: Int, list: List<PoiItem>) {
        if (editingPos != pos) return
        val vh = binding.rvPoints.findViewHolderForAdapterPosition(pos) as? PointVH ?: return
        val b = vh.b
        b.llPointResults.removeAllViews()
        if (list.isEmpty()) {
            b.llPointResults.visibility = View.GONE
            showRowStatus(pos, getString(R.string.poi_status_no_result), R.color.status_jam_text)
            return
        }
        for (poi in list) {
            val row = layoutInflater.inflate(R.layout.item_poi, b.llPointResults, false)
            row.findViewById<TextView>(R.id.tvPoiName).text = poi.name
            val sub = AmapClient.poiSubtitle(poi)
            val tvSub = row.findViewById<TextView>(R.id.tvPoiSub)
            tvSub.text = sub
            tvSub.visibility = if (sub.isEmpty()) View.GONE else View.VISIBLE
            row.setOnClickListener { pickCandidate(pos, poi) }
            b.llPointResults.addView(row)
        }
        b.llPointResults.visibility = View.VISIBLE
        showRowStatus(pos, getString(R.string.poi_status_pick_hint, list.size), R.color.status_unknown_text)
        // 下拉可能把行撑高到屏幕外：把这一行滚进可见区域
        binding.rvPoints.post { binding.rvPoints.smoothScrollToPosition(pos) }
    }

    private fun hideResults(pos: Int) {
        val vh = binding.rvPoints.findViewHolderForAdapterPosition(pos) as? PointVH ?: return
        vh.b.llPointResults.visibility = View.GONE
    }

    private fun showRowStatus(pos: Int, text: String, colorRes: Int) {
        val vh = binding.rvPoints.findViewHolderForAdapterPosition(pos) as? PointVH ?: return
        vh.b.tvPointStatus.text = text
        vh.b.tvPointStatus.visibility = View.VISIBLE
        vh.b.tvPointStatus.setTextColor(ContextCompat.getColor(this, colorRes))
    }

    /** 退出搜索态（清空输入）时恢复这一行原本的「已保存的位置 / 未选坐标」提示。 */
    private fun showBaseStatus(pos: Int) {
        if (pos !in points.indices) return
        val vh = binding.rvPoints.findViewHolderForAdapterPosition(pos) as? PointVH ?: return
        renderPointStatus(vh.b, points[pos])
    }

    /** 选中候选：先进地图微调，确认后才是这一行的最终坐标。 */
    private fun pickCandidate(pos: Int, poi: PoiItem) {
        cancelPendingSearch()
        searchToken++
        hideResults(pos)
        pickingPos = pos
        openPicker(poi.location)
    }

    private fun openPickerFor(pos: Int) {
        pickingPos = pos
        openPicker(points.getOrNull(pos)?.location.orEmpty())
    }

    private fun openPicker(location: String) {
        val intent = Intent(this, MapPickerActivity::class.java)
        if (AmapClient.isLonLat(location)) intent.putExtra(MapPickerActivity.EXTRA_LOCATION, location)
        mapPicker.launch(intent)
    }

    private fun fillFromPicker(data: Intent?) {
        if (data == null) return
        val location = data.getStringExtra(MapPickerActivity.EXTRA_LOCATION).orEmpty()
        if (!AmapClient.isLonLat(location)) return
        val pos = pickingPos
        if (pos !in points.indices) return
        val name = data.getStringExtra(MapPickerActivity.EXTRA_NAME).orEmpty().trim()
            .ifBlank { getString(R.string.map_picker_unnamed) }
        val address = data.getStringExtra(MapPickerActivity.EXTRA_ADDRESS).orEmpty().trim()
        points[pos] = RoutePoint(name, location, address)
        // 有合法坐标的选点自动沉淀为常用地点（按 location 去重、最新在前、上限 8）；
        // 点建议 / 我的位置不沉淀 —— 只有「地图选点确认」才是用户确认过坐标的动作。
        Prefs.setFavPlaces(this, PlacePrefsCodec.pushFav(Prefs.getFavPlaces(this), points[pos]))
        renderFavPlaces()
        editingPos = -1
        focusPos = pos
        hideKeyboard()
        adapter.notifyItemChanged(pos)
    }

    private fun hideKeyboard() {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(binding.rvPoints.windowToken, 0)
    }

    // =====================================================================
    // 增删点
    // =====================================================================

    private fun insertEmptyBeforeDest() {
        if (points.size < 2) return
        if (points.size - 2 >= RouteEditActivity.MAX_WAYPOINTS) {
            toast(getString(R.string.route_plan_limit_toast))
            return
        }
        val index = points.size - 1
        points.add(index, RoutePoint("", ""))
        focusPos = index
    }

    private fun addWaypoint() {
        if (points.size - 2 >= RouteEditActivity.MAX_WAYPOINTS) {
            toast(getString(R.string.route_plan_limit_toast))
            return
        }
        val index = points.size - 1
        points.add(index, RoutePoint("", ""))
        editingPos = -1
        focusPos = index
        adapter.notifyItemInserted(index)
        adapter.notifyItemRangeChanged(index, points.size - index)
        renderAddHint()
        beginEdit(index)
    }

    private fun removePoint(pos: Int) {
        if (pos !in points.indices) return
        if (points.size <= 2 || pos == 0 || pos == points.size - 1) {
            toast(getString(R.string.route_plan_locked))
            return
        }
        points.removeAt(pos)
        editingPos = -1
        focusPos = (pos - 1).coerceAtLeast(0)
        hideKeyboard()
        adapter.notifyItemRemoved(pos)
        adapter.notifyItemRangeChanged(0, points.size)
        renderAddHint()
    }

    private fun renderAddHint() {
        val waypoints = (points.size - 2).coerceAtLeast(0)
        val remaining = (RouteEditActivity.MAX_WAYPOINTS - waypoints).coerceAtLeast(0)
        binding.btnAddWaypoint.isEnabled = remaining > 0
        binding.tvAddHint.text = if (remaining > 0) {
            getString(R.string.route_plan_add_remaining, remaining)
        } else {
            getString(R.string.route_plan_add_full)
        }
    }

    // =====================================================================
    // 我的位置 / 周边建议
    // =====================================================================

    private fun locate() {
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

    /**
     * 一次性定位：拿到结果就把当前位置插到终点前。
     *
     * 失败 / 拒绝权限都只提示，不崩（与 MapPickerActivity 的定位按钮同一策略）。
     * 这里不创建地图，但仍需先设 Key + 隐私接口，否则定位 SDK 会初始化失败。
     */
    private fun startLocationOnce() {
        // 与 MapPickerActivity 一样：未同意隐私 / 未配地图 Key 时绝不构造 SDK 对象
        if (!AmapSdk.isPrivacyAgreed(this)) {
            toast(getString(R.string.route_plan_need_privacy))
            return
        }
        if (AmapSdk.androidKey(this).isBlank()) {
            toast(getString(R.string.route_plan_need_map_key))
            return
        }
        // 顺序与 MapPickerActivity 一致：privacy -> setApiKey -> new LocationClient
        AmapSdk.ensurePrivacy(this)
        if (!AmapSdk.applyApiKey(this)) {
            toast(getString(R.string.route_plan_locate_fail))
            return
        }

        locationClient?.onDestroy()
        locationClient = null

        val client = try {
            AMapLocationClient(applicationContext)
        } catch (e: Exception) {
            Log.w(TAG, "定位客户端创建失败", e)
            toast(getString(R.string.route_plan_locate_fail))
            return
        }

        val option = AMapLocationClientOption().apply {
            locationMode = AMapLocationClientOption.AMapLocationMode.Hight_Accuracy
            isOnceLocation = true
            isOnceLocationLatest = true
            isNeedAddress = true
            interval = 2000L
        }
        client.setLocationOption(option)
        client.setLocationListener(AMapLocationListener { location ->
            if (location == null) return@AMapLocationListener
            if (location.errorCode != 0) {
                main.post { if (!destroyed) toast(getString(R.string.route_plan_locate_fail)) }
                return@AMapLocationListener
            }
            val loc = String.format(Locale.US, "%.6f,%.6f", location.longitude, location.latitude)
            val address = location.address.orEmpty().trim()
            val name = address.ifBlank { getString(R.string.route_plan_my_location) }
            main.post {
                if (destroyed) return@post
                if (points.size - 2 >= RouteEditActivity.MAX_WAYPOINTS) {
                    toast(getString(R.string.route_plan_limit_toast))
                    return@post
                }
                val index = (points.size - 1).coerceAtLeast(0)
                points.add(index, RoutePoint(name, loc, address))
                editingPos = -1
                focusPos = index
                adapter.notifyItemInserted(index)
                adapter.notifyItemRangeChanged(index, points.size - index)
                renderAddHint()
                hideSuggestions()
            }
        })
        try {
            client.startLocation()
        } catch (e: Exception) {
            Log.w(TAG, "startLocation 失败", e)
            toast(getString(R.string.route_plan_locate_fail))
        }
        locationClient = client
    }

    /**
     * 周边地点建议：进入页面时用「第一个有坐标的点」（通常是起点）做中心拉一次。
     *
     * 没有坐标（未配 Key / 旧数据）就不显示该区块 —— 不去自动弹定位权限，
     * 避免用户只是进来改个名字就被系统弹窗打断。
     */
    private fun loadSuggestions() {
        val center = points.firstOrNull { AmapClient.isLonLat(it.location) }?.location
        if (amapKey.isBlank() || center == null) {
            hideSuggestions()
            return
        }
        if (destroyed) return
        if (!netBusy.compareAndSet(false, true)) {
            val token = ++suggestToken
            main.postDelayed({ if (!destroyed && token == suggestToken) loadSuggestions() }, DEBOUNCE_MS)
            return
        }
        val token = ++suggestToken
        Thread {
            val list = try {
                AmapClient.searchAround(this@RoutePlanActivity, center, SUGGEST_RADIUS)
            } catch (e: Exception) {
                emptyList<PoiItem>()
            } finally {
                netBusy.set(false)
            }
            main.post {
                if (destroyed || token != suggestToken) return@post
                renderSuggestions(list)
            }
        }.start()
    }

    private fun renderSuggestions(list: List<PoiItem>) {
        binding.llSuggestions.removeAllViews()
        if (list.isEmpty()) {
            hideSuggestions()
            return
        }
        for (poi in list.take(MAX_SUGGESTIONS)) {
            val row = layoutInflater.inflate(R.layout.item_poi, binding.llSuggestions, false)
            row.findViewById<TextView>(R.id.tvPoiName).text = poi.name
            val sub = AmapClient.poiSubtitle(poi)
            val tvSub = row.findViewById<TextView>(R.id.tvPoiSub)
            tvSub.text = sub
            tvSub.visibility = if (sub.isEmpty()) View.GONE else View.VISIBLE
            row.setOnClickListener { fillFromSuggestion(poi) }
            binding.llSuggestions.addView(row)
        }
        binding.suggestRoot.visibility = View.VISIBLE
    }

    private fun hideSuggestions() {
        suggestToken++
        binding.llSuggestions.removeAllViews()
        binding.suggestRoot.visibility = View.GONE
    }

    /** 点一条建议 = 填入当前聚焦的行（没有聚焦行就填起点）。 */
    private fun fillFromSuggestion(poi: PoiItem) {
        fillPointIntoCurrentRow(RoutePoint(poi.name, poi.location, poi.address))
    }

    /** 点一条常用地点 = 与周边建议走同一条填写路径（收键盘、刷新行、行状态显示 ✓ + 地址）。 */
    private fun fillFromFavorite(point: RoutePoint) {
        fillPointIntoCurrentRow(point)
    }

    /** 把地点填入正在编辑或聚焦的行；常用地点与周边建议共用，避免两套填写逻辑漂移。 */
    private fun fillPointIntoCurrentRow(point: RoutePoint) {
        var pos = if (editingPos in points.indices) editingPos else focusPos
        if (pos !in points.indices) pos = 0
        points[pos] = point
        editingPos = -1
        focusPos = pos
        hideKeyboard()
        adapter.notifyItemChanged(pos)
    }

    // =====================================================================
    // 常用地点
    // =====================================================================

    /** 从 Prefs 渲染常用地点；空数据时整块 GONE，不留空标题。 */
    private fun renderFavPlaces() {
        val places = Prefs.getFavPlaces(this)
        binding.llFavPlaces.removeAllViews()
        if (places.isEmpty()) {
            binding.favRoot.visibility = View.GONE
            return
        }
        for (p in places) {
            val row = layoutInflater.inflate(R.layout.item_poi, binding.llFavPlaces, false)
            row.findViewById<TextView>(R.id.tvPoiName).text = p.name
            val sub = listOfNotNull(
                p.address.takeIf { it.isNotBlank() },
                p.location.takeIf { it.isNotBlank() }
            ).joinToString(" · ")
            val tvSub = row.findViewById<TextView>(R.id.tvPoiSub)
            tvSub.text = sub
            tvSub.visibility = if (sub.isEmpty()) View.GONE else View.VISIBLE
            row.setOnClickListener { fillFromFavorite(p) }
            binding.llFavPlaces.addView(row)
        }
        binding.favRoot.visibility = View.VISIBLE
    }

    // =====================================================================
    // 完成 / 取消
    // =====================================================================

    /** 把输入态里还没提交的文字落到数据里（坐标只有在文字没变时才保留）。 */
    private fun commitActiveText() {
        val pos = editingPos
        if (pos !in points.indices) return
        val vh = binding.rvPoints.findViewHolderForAdapterPosition(pos) as? PointVH
        if (vh != null) {
            val text = vh.b.etPointName.text.toString().trim()
            val old = points[pos]
            if (text.isEmpty()) {
                // 清空文字 = 放弃这个点（坐标一并清掉，绝不允许「文字没了、坐标还留着」）
                points[pos] = RoutePoint("", "", "")
            } else {
                val keep = text == old.name
                points[pos] = RoutePoint(text, if (keep) old.location else "", if (keep) old.address else "")
            }
        }
        editingPos = -1
        if (pos in points.indices) adapter.notifyItemChanged(pos)
        hideKeyboard()
    }

    private fun finishWithResult() {
        commitActiveText()
        cancelPendingSearch()

        val clean = points.filter { it.name.isNotBlank() || it.location.isNotBlank() }
        if (clean.size < 2) {
            toast(getString(R.string.route_plan_err_min))
            return
        }
        val origin = clean.first()
        val dest = clean.last()
        if (origin.name.isBlank()) {
            toast(getString(R.string.route_plan_err_name, 1))
            return
        }
        if (dest.name.isBlank()) {
            toast(getString(R.string.route_plan_err_name, clean.size))
            return
        }
        for (i in 1 until clean.size - 1) {
            if (clean[i].name.isBlank()) {
                toast(getString(R.string.route_plan_err_name, i + 1))
                return
            }
        }
        if (amapKey.isNotBlank()) {
            if (!AmapClient.isLonLat(origin.location) || !AmapClient.isLonLat(dest.location)) {
                toast(getString(R.string.route_plan_err_origin_coord))
                return
            }
            for (i in 1 until clean.size - 1) {
                val p = clean[i]
                if (!AmapClient.isLonLat(p.location)) {
                    toast(getString(R.string.route_plan_err_coord, p.name))
                    return
                }
            }
        }

        val data = Intent().putExtra(EXTRA_POINTS, ArrayList(clean))
        setResult(RESULT_OK, data)
        finish()
    }

    private fun cancelAndFinish() {
        commitActiveText()
        cancelPendingSearch()
        setResult(RESULT_CANCELED)
        finish()
    }

    @Suppress("DEPRECATION")
    private fun pointsFromIntent(intent: Intent?): List<RoutePoint>? {
        val raw = intent?.getSerializableExtra(EXTRA_POINTS) as? ArrayList<*> ?: return null
        return raw.filterIsInstance<RoutePoint>().takeIf { it.size >= 2 }
    }

    @Suppress("DEPRECATION")
    private fun pointsFromBundle(state: Bundle?): List<RoutePoint>? {
        if (state == null) return null
        val raw = state.getSerializable(EXTRA_POINTS) as? ArrayList<*> ?: return null
        return raw.filterIsInstance<RoutePoint>().takeIf { it.size >= 2 }
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    companion object {
        private const val TAG = "RoutePlanActivity"

        /** 传入 / 回传：`ArrayList<RoutePoint>`（Serializable） */
        const val EXTRA_POINTS = "points"

        /** 传入：打开时聚焦的行号 */
        const val EXTRA_FOCUS = "focus"

        /** 传入：是否在终点前插入一个空位并聚焦（地图页的「＋」按钮） */
        const val EXTRA_INSERT_BEFORE_DEST = "insert_before_dest"

        private const val EXTRA_EDITING_POS = "editing_pos"
        private const val EXTRA_PICKING_POS = "picking_pos"
        private const val EXTRA_FOCUS_STATE = "focus_state"

        /** 输入防抖：与旧编辑页 / MapPickerActivity 同一档 */
        private const val DEBOUNCE_MS = 400L
        private const val SUGGEST_RADIUS = 500
        private const val MAX_SUGGESTIONS = 8
    }
}
