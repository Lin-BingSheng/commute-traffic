package com.example.commutetraffic

import android.app.Activity
import android.content.Intent
import android.graphics.BitmapFactory
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.commutetraffic.data.RouteStore
import com.example.commutetraffic.databinding.ActivityRouteEditBinding
import com.example.commutetraffic.model.DIR_HOME
import com.example.commutetraffic.model.DIR_WORK
import com.example.commutetraffic.model.PoiItem
import com.example.commutetraffic.model.Route
import com.example.commutetraffic.net.AmapClient
import com.example.commutetraffic.widget.WpAdapter
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 路线编辑页：地址录入改为「POI 搜索 + 下拉选择 + 坐标锁定」。
 *
 * ### 为什么必须改
 * 旧实现把用户手打的地址交给 `v3/geocode/geo` 解析。该接口做的是「结构化地址标准化」，
 * 对口语化输入会**返回 status="1" 却解析到外省市**（真实 Key 实测）：
 *
 * | 输入 | `geocode/geo` | `place/text`（本页改用） |
 * |---|---|---|
 * | 中关村 | 105.17,37.49（宁夏中卫） | 116.32,39.98（北京海淀） |
 * | 建国路88号 | 82.06,44.88（新疆博乐） | 116.47,39.90（现代城） |
 * | 望京SOHO | 116.47,39.99（住宅区「望京」） | 116.48,39.99（楼栋级） |
 *
 * 因此不是「加个失败提示」能解决的，而是接口选型错误。现在的链路是：
 * 输入 -> 防抖搜索 `place/text` -> 用户从下拉候选里点选 -> **锁定该候选的 "lon,lat"**
 * -> 保存时只写本地存储、**不再发任何网络请求**。没有锁定坐标就不允许保存（见 [save]）。
 *
 * ### QPS 保护（个人 Key 并发额度实测很紧）
 * 真机实测：两条路线各调 2 次 geocode 就触发 `CUQPS_HAS_EXCEEDED_THE_LIMIT`（infocode 10021）。
 * 故本页有三层保护：防抖 400ms、同关键词复用缓存、全页共用一个 `netBusy` 单飞闸门
 * （搜索 / 逆地理 / 静态地图三条链路都排队，绝不并发）。
 */
class RouteEditActivity : AppCompatActivity() {

    private lateinit var binding: ActivityRouteEditBinding
    private var editingId: String? = null

    /** 主线程 Handler：所有 UI 回填与防抖都走它 */
    private val main = Handler(Looper.getMainLooper())

    /**
     * 全页单飞闸门：同一时刻只允许一个在途的高德请求。
     * 竞态用 [AtomicBoolean.compareAndSet] 保证原子性（多个后台线程可能同时抢）。
     */
    private val netBusy = AtomicBoolean(false)

    /** 页面已销毁：后台线程回来时据此丢弃结果（避免泄漏与 IllegalStateException） */
    private var destroyed = false

    /** 本次打开页面时的有效 Key（App 内填写优先，其次编译期注入）；为空则全程禁用搜索 */
    private var amapKey: String = ""

    /** 已添加的途经点：每一项都必须来自下拉选定（因此一定带坐标） */
    private val waypoints = mutableListOf<PoiItem>()

    /** 途经点列表适配器：直接读写同一个 [waypoints] 实例，拖动后列表顺序即保存顺序 */
    private lateinit var wpAdapter: WpAdapter

    /** 只允许从把手起拖的 ItemTouchHelper（见 [setupWaypointList]） */
    private lateinit var wpTouchHelper: ItemTouchHelper

    private lateinit var originField: PoiField
    private lateinit var destField: PoiField
    private lateinit var wpField: PoiField

    /** 最近一次选定的地点：静态地图面板跟随它 */
    private var lastPicked: PoiItem? = null

    /** 静态地图请求令牌：重新选定 / 重新加载时自增，用于丢弃过期回填 */
    private var mapToken = 0

    /**
     * 起点 / 终点的「地图选点」回传。
     *
     * 拿到结果后**必须走 [PoiField.pick]**（而不是直接改 `selected`）：
     * 它会 programmatic setText（跳过 TextWatcher，不触发搜索）+ 锁定坐标 + 回填状态 + 反查地址。
     * 若只改 `selected` 不改文字，下一次输入就会按「文字变了 → 坐标作废」把坐标清掉。
     */
    private val originMapPicker = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode != Activity.RESULT_OK) return@registerForActivityResult
        val poi = poiFromPicker(result.data) ?: return@registerForActivityResult
        if (this::originField.isInitialized) originField.pick(poi)
    }

    private val destMapPicker = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode != Activity.RESULT_OK) return@registerForActivityResult
        val poi = poiFromPicker(result.data) ?: return@registerForActivityResult
        if (this::destField.isInitialized) destField.pick(poi)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityRouteEditBinding.inflate(layoutInflater)
        setContentView(binding.root)

        amapKey = AmapClient.resolveKey(this)

        val direction = intent.getIntExtra("direction", DIR_WORK)
        editingId = intent.getStringExtra("route_id")
        binding.rgDir.check(if (direction == DIR_WORK) R.id.rbWork else R.id.rbHome)

        originField = PoiField(
            fieldLabel = getString(R.string.poi_field_origin),
            et = binding.etOrigin,
            tvStatus = binding.tvOriginStatus,
            llResults = binding.llOriginResults,
            fillOnPick = true,
            onPicked = { poi -> rememberPicked(poi) }
        )
        destField = PoiField(
            fieldLabel = getString(R.string.poi_field_dest),
            et = binding.etDest,
            tvStatus = binding.tvDestStatus,
            llResults = binding.llDestResults,
            fillOnPick = true,
            onPicked = { poi -> rememberPicked(poi) }
        )
        // 途经点：选中即追加到列表并清空输入框（fillOnPick = false），便于连续添加多个
        wpField = PoiField(
            fieldLabel = getString(R.string.poi_field_waypoint),
            et = binding.etWp,
            tvStatus = binding.tvWpStatus,
            llResults = binding.llWpResults,
            fillOnPick = false,
            hideIdleStatus = true,
            onPicked = { poi -> addWaypoint(poi) }
        )
        originField.attach()
        destField.attach()
        wpField.attach()

        // 地图选点：入口只给起点 / 终点（途经点这一批不加，避免和「可加多个」的交互纠缠）
        binding.btnPickOrigin.setOnClickListener { openMapPicker(originMapPicker, originField) }
        binding.btnPickDest.setOnClickListener { openMapPicker(destMapPicker, destField) }

        if (editingId != null) {
            val existing = RouteStore.load(this).firstOrNull { it.id == editingId }
            if (existing != null) restoreExisting(existing)
        }
        // 先回填 waypoints 再挂 adapter：itemCount 直接读 list，挂上即显示，不需要 notifyDataSetChanged
        setupWaypointList()
        renderWaypointSummary()
        refreshMapPanel()

        binding.btnMapShow.setOnClickListener { loadStaticMap() }
        binding.btnSave.setOnClickListener { save() }
    }

    override fun onDestroy() {
        destroyed = true
        if (this::originField.isInitialized) originField.cancel()
        if (this::destField.isInitialized) destField.cancel()
        if (this::wpField.isInitialized) wpField.cancel()
        if (this::binding.isInitialized) binding.ivMap.setImageBitmap(null)
        super.onDestroy()
    }

    // =====================================================================
    // 地图选点（起点 / 终点）
    // =====================================================================

    /**
     * 打开地图选点页。带上当前已锁定的坐标作为初始中心，用户就不用从默认点开始挪。
     * 没锁定坐标（或旧数据的非法坐标）时不传，让选点页自己决定中心（定位 / 天安门）。
     */
    private fun openMapPicker(launcher: ActivityResultLauncher<Intent>, field: PoiField) {
        val intent = Intent(this, MapPickerActivity::class.java)
        val current = field.selected?.location.orEmpty()
        if (AmapClient.isLonLat(current)) {
            intent.putExtra(MapPickerActivity.EXTRA_LOCATION, current)
        }
        launcher.launch(intent)
    }

    /**
     * 选点页回传 -> [PoiItem]。
     *
     * 只认 `location`（唯一必须项）：坐标不合法就当作取消，绝不用半截数据去覆盖已有选择。
     * 名称 / 地址可能为空（例如只配了地图 Key、没配 Web 服务 Key），此时退回「地图选点」，
     * 保证输入框里不会出现空白。
     */
    private fun poiFromPicker(data: Intent?): PoiItem? {
        if (data == null) return null
        val location = data.getStringExtra(MapPickerActivity.EXTRA_LOCATION).orEmpty()
        if (!AmapClient.isLonLat(location)) return null
        val name = data.getStringExtra(MapPickerActivity.EXTRA_NAME).orEmpty().trim()
        val address = data.getStringExtra(MapPickerActivity.EXTRA_ADDRESS).orEmpty().trim()
        return PoiItem(
            name = name.ifBlank { getString(R.string.map_picker_unnamed) },
            location = location,
            address = address,
            cityName = "",
            district = "",
            type = ""
        )
    }

    // =====================================================================
    // 回填
    // =====================================================================

    /**
     * 回填已有路线。
     *
     * - **有合法坐标**：视为已选定并沿用。注意这类坐标可能来自旧实现的 `geocode`，有过解析到
     *   外省市的先例，所以状态文案写「沿用已保存的坐标，地点不对就重新搜索选定」，让用户核对。
     * - **没有坐标**（旧数据 / 当时解析失败）：不预置选择，状态显示红字要求重新选择，
     *   保存时会被拦下 —— 这是本轮修复的核心：不再允许「有文字、无坐标」的路线被存进去。
     */
    private fun restoreExisting(route: Route) {
        // 名称与方向必须回填。漏了名称会让编辑任何已有路线时「名称必填」校验永远不过，
        // 点保存只弹一句「名称、起点、终点都要填」，用户完全不知道为什么。
        binding.etName.setText(route.name)
        binding.rgDir.check(if (route.direction == DIR_WORK) R.id.rbWork else R.id.rbHome)

        originField.restore(route.originText, route.originCoord)
        destField.restore(route.destText, route.destCoord)

        val texts = route.waypointsText.split(";").map { it.trim() }.filter { it.isNotEmpty() }
        val coords = route.waypointsCoord.split(";").map { it.trim() }
        for (i in texts.indices) {
            val loc = coords.getOrNull(i) ?: ""
            waypoints.add(
                PoiItem(
                    name = texts[i],
                    location = if (AmapClient.isLonLat(loc)) loc else "",
                    address = "",
                    cityName = "",
                    district = "",
                    type = ""
                )
            )
        }
    }

    // =====================================================================
    // 起点 / 终点选定后的地图面板
    // =====================================================================

    /** 起点/终点选定后：记住它作为地图面板的目标，并清掉上一张图（避免张冠李戴）。 */
    private fun rememberPicked(poi: PoiItem) {
        lastPicked = poi
        mapToken++
        binding.ivMap.setImageBitmap(null)
        binding.ivMap.visibility = View.GONE
        refreshMapPanel()
    }

    private fun refreshMapPanel() {
        val poi = lastPicked
        if (poi == null) {
            binding.tvMapHint.text = getString(R.string.map_hint_none)
            binding.btnMapShow.isEnabled = false
        } else {
            binding.tvMapHint.text = getString(R.string.map_hint_ready, poi.name)
            binding.btnMapShow.isEnabled = amapKey.isNotBlank()
        }
    }

    /**
     * 按需加载静态地图（`v3/staticmap` 返回 PNG 字节，不是 JSON）。
     *
     * 只在用户点按钮时加载一次：**不随搜索自动加载**，否则每敲一次键盘就多一个请求，
     * 个人 Key 的并发额度扛不住。图片用 `BitmapFactory.decodeByteArray` 解（不引入 Glide/Coil）。
     */
    private fun loadStaticMap() {
        val poi = lastPicked ?: return
        if (amapKey.isBlank()) {
            toast(getString(R.string.poi_no_key))
            return
        }
        if (!netBusy.compareAndSet(false, true)) {
            toast(getString(R.string.map_busy))
            return
        }
        mapToken++
        val myToken = mapToken
        binding.btnMapShow.isEnabled = false
        binding.tvMapHint.text = getString(R.string.map_loading)
        val ctx = this
        Thread {
            val data = try {
                AmapClient.staticMap(ctx, poi.location)
            } catch (e: Exception) {
                null
            } finally {
                netBusy.set(false)
            }
            main.post {
                if (destroyed || myToken != mapToken) return@post
                binding.btnMapShow.isEnabled = true
                val bitmap = if (data == null || data.isEmpty()) null
                else BitmapFactory.decodeByteArray(data, 0, data.size)
                if (bitmap == null) {
                    binding.tvMapHint.text = getString(R.string.map_fail)
                    return@post
                }
                binding.ivMap.setImageBitmap(bitmap)
                binding.ivMap.visibility = View.VISIBLE
                binding.tvMapHint.text = getString(R.string.map_ok, poi.name)
            }
        }.start()
    }

    // =====================================================================
    // 途经点（支持多个，每个都必须从下拉列表选定，可拖动排序）
    // =====================================================================

    /**
     * 途经点列表 + 拖动排序。
     *
     * **排序范围只有「途经点之间」**：起点/终点是路线的两端，在数据模型里是独立字段
     * （`originText` / `destText`），不是同一个列表；把它们和途经点一起重排等于换了一条
     * 完全不同的路线，属于改语义而不是改交互。
     *
     * **为什么只在把手上起拖**：这个列表在 ScrollView 里，长按整行起拖会和「按住滚动页面」
     * 抢手势；把手是明确的拖拽语义（且常驻可见，用户能自己发现），点行、滑行都不会误拖。
     */
    private fun setupWaypointList() {
        wpAdapter = WpAdapter(
            items = waypoints,
            onRemove = { position -> removeWaypointAt(position) },
            // wpTouchHelper 在下面才赋值；lambda 只在按下把手时执行，届时一定已初始化
            onStartDrag = { holder -> wpTouchHelper.startDrag(holder) }
        )
        binding.rvWpSelected.layoutManager = LinearLayoutManager(this)
        binding.rvWpSelected.adapter = wpAdapter

        wpTouchHelper = ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(
            ItemTouchHelper.UP or ItemTouchHelper.DOWN, 0
        ) {
            // adapterPosition 在各版本 recyclerview 都有（bindingAdapterPosition 要 1.2.0+，
            // 而本项目只靠 material 传递进来的 recyclerview，版本无法在本机验证）
            @Suppress("DEPRECATION")
            override fun onMove(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
                target: RecyclerView.ViewHolder
            ): Boolean {
                val from = viewHolder.adapterPosition
                val to = target.adapterPosition
                if (from == RecyclerView.NO_POSITION || to == RecyclerView.NO_POSITION) return false
                // 直接改数据源：保存时按 list 顺序拼 waypointsText / waypointsCoord（见 save）
                Collections.swap(waypoints, from, to)
                wpAdapter.notifyItemMoved(from, to)
                // 序号读的是 adapter position，交换后两端都要重绑才能刷新。
                // 放在这里而不是 onMoved()：onMoved 是 API 24+ 的回调且签名带 ViewHolder，
                // 用它要多写一个 7 参重写；列表只有几行，直接在 onMove 里刷新更简单也够快。
                wpAdapter.notifyItemRangeChanged(minOf(from, to), Math.abs(to - from) + 1)
                return true
            }

            override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) = Unit

            /** 长按整行不拖，理由见 [setupWaypointList] 注释 */
            override fun isLongPressDragEnabled(): Boolean = false
        })
        wpTouchHelper.attachToRecyclerView(binding.rvWpSelected)
    }

    private fun addWaypoint(poi: PoiItem) {
        if (waypoints.any { it.location == poi.location }) {
            toast(getString(R.string.wp_duplicate, poi.name))
            return
        }
        waypoints.add(poi)
        wpAdapter.notifyItemInserted(waypoints.size - 1)
        renderWaypointSummary()
        toast(getString(R.string.wp_added, waypoints.size))
    }

    /** 按位置删除：列表已按坐标去重，位置比「同名 + 同坐标」的查找更直接 */
    private fun removeWaypointAt(position: Int) {
        if (position !in waypoints.indices) return
        waypoints.removeAt(position)
        wpAdapter.notifyItemRemoved(position)
        // 被删项之后的行序号全部前移一格 -> 重画它们
        if (waypoints.size > position) wpAdapter.notifyItemRangeChanged(position, waypoints.size - position)
        renderWaypointSummary()
    }

    /** 列表只有一行说明：空态说「怎么加」，有条目说「有几个 + 能拖」，不与输入框下的状态行重复 */
    private fun renderWaypointSummary() {
        binding.tvWpSummary.text = if (waypoints.isEmpty()) {
            getString(R.string.wp_none)
        } else {
            getString(R.string.wp_list_summary, waypoints.size)
        }
    }

    // =====================================================================
    // 保存
    // =====================================================================

    /**
     * 保存。
     *
     * **本轮修复的核心**：这里不再发任何网络请求。旧实现在保存时对文字做 geocode，
     * 而 `v3/geocode/geo` 会把「中关村」解析到宁夏、「建国路88号」解析到新疆并返回 status=1 ——
     * 路线存进去了、坐标是错的，直到到点查路况才暴露。现在坐标只能来自用户从下拉列表的选定。
     *
     * **坐标是否强制**：只有「配了 Key」时才强制。
     * - 有 Key：任一字段没锁定坐标就阻止保存并指出是哪个字段（因为真实路况必须有坐标）；
     * - 无 Key：允许纯文字保存 —— 此时整条链路走 mock，根本不需要坐标，
     *   若在这里硬拦就会把「不配 Key 也能演示」这条 PRD 路径彻底堵死。
     *
     * 不变量：`waypointsCoord` 要么是「与 waypointsText 等长且每项都合法」的全量坐标，
     * 要么是空串（由 `AmapClient.driving` 的旧逻辑回退到按文字取坐标），绝不出现半截坐标串。
     */
    private fun save() {
        val name = binding.etName.text.toString().trim()
        val originText = binding.etOrigin.text.toString().trim()
        val destText = binding.etDest.text.toString().trim()
        val dir = if (binding.rgDir.checkedRadioButtonId == R.id.rbWork) DIR_WORK else DIR_HOME

        if (name.isEmpty() || originText.isEmpty() || destText.isEmpty()) {
            toast(getString(R.string.err_required))
            return
        }

        // 配了 Key 才强制「必须从下拉列表选定」；未配 Key 时整条链路是 mock，不需要坐标
        val requireCoord = amapKey.isNotBlank()

        val origin = originField.selected
        if (origin == null && requireCoord) {
            toast(getString(R.string.err_need_pick, getString(R.string.poi_field_origin)))
            binding.etOrigin.requestFocus()
            return
        }

        val dest = destField.selected
        if (dest == null && requireCoord) {
            toast(getString(R.string.err_need_pick, getString(R.string.poi_field_dest)))
            binding.etDest.requestFocus()
            return
        }

        // 途经点文字：选定的（有坐标）优先；输入框里还没选定的文字只在「无 Key」时原样保留
        val wpNames = waypoints.map { it.name }.toMutableList()
        val wpCoords = waypoints.map { it.location }.toMutableList()
        val pendingWp = binding.etWp.text.toString().trim()
        if (pendingWp.isNotEmpty()) {
            if (requireCoord) {
                toast(getString(R.string.err_wp_pending))
                binding.etWp.requestFocus()
                return
            }
            wpNames.add(pendingWp)
        }

        val badWp = waypoints.firstOrNull { !AmapClient.isLonLat(it.location) }
        if (badWp != null && requireCoord) {
            toast(getString(R.string.err_wp_no_coord, badWp.name))
            return
        }

        // 坐标必须「全有或全无」：半截坐标串会让驾车接口拿到非法 waypoints
        val coordsComplete = wpCoords.isNotEmpty() &&
            wpCoords.size == wpNames.size &&
            wpCoords.all { AmapClient.isLonLat(it) }
        val wpCoordStr = if (coordsComplete) wpCoords.joinToString(";") else ""

        val id = editingId ?: RouteStore.nextId()
        val route = Route(
            id = id,
            name = name,
            direction = dir,
            // 文字用 POI 名称（比用户手打更规范，也是下拉里看到的那一行）
            originText = origin?.name?.takeIf { it.isNotBlank() } ?: originText,
            destText = dest?.name?.takeIf { it.isNotBlank() } ?: destText,
            originCoord = origin?.location.orEmpty(),
            destCoord = dest?.location.orEmpty(),
            waypointsText = wpNames.joinToString(";"),
            waypointsCoord = wpCoordStr
        )
        if (editingId != null) RouteStore.update(this, route) else RouteStore.add(this, route)

        val anyCoordMissing = route.originCoord.isBlank() || route.destCoord.isBlank()
        toast(
            if (!requireCoord && anyCoordMissing) getString(R.string.saved_no_key)
            else getString(R.string.saved_ok)
        )
        finish()
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    // =====================================================================
    // 一个「输入框 + 下拉候选」字段
    // =====================================================================

    /**
     * 起点 / 终点 / 途经点共用的字段行为：防抖搜索、单飞、竞态丢弃、选定锁定。
     *
     * 三层 QPS 保护（见类注释）：
     * 1. **防抖 400ms**：`Handler.postDelayed` + `removeCallbacks`，连续输入只发最后一次；
     * 2. **去重**：同一关键词命中 [cacheQuery] 直接复用上次结果，不再发请求；
     * 3. **单飞**：抢不到 `netBusy` 就延后 400ms 重试，永不并发。
     *
     * 竞态：`token` 在「输入变化 / 选定 / 取消」时自增，后台线程回来时 token 已变则丢弃结果，
     * 保证旧搜索结果不会覆盖用户刚选定的状态。
     */
    private inner class PoiField(
        private val fieldLabel: String,
        private val et: EditText,
        private val tvStatus: TextView,
        private val llResults: LinearLayout,
        private val fillOnPick: Boolean,
        private val onPicked: (PoiItem) -> Unit,
        /*
         * 「未选定：请从下拉列表选一个地点」这行是否隐藏。
         * 途经点用它：输入框 hint 已说明「可加多个」、下方 summary 已说明怎么加，
         * 再挂一行常驻提示就是三行字叠在一起。起点/终点仍保留（它们必须选、且只选一个）。
         */
        private val hideIdleStatus: Boolean = false
    ) {
        /** 当前锁定的候选；null 表示该字段没有坐标 */
        var selected: PoiItem? = null
            private set

        private var pending: Runnable? = null
        private var token = 0
        private var cacheQuery = ""
        private var cacheResult: List<PoiItem> = emptyList()

        /** 程序化 setText 期间抑制 TextWatcher（否则选定后会被自己的 setText 触发一次搜索） */
        private var programmatic = false

        fun attach() {
            et.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit

                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit

                override fun afterTextChanged(s: Editable?) {
                    if (programmatic) return
                    onQueryChanged(s?.toString().orEmpty())
                }
            })
        }

        /** 页面销毁时调用：摘掉待发请求并作废在途请求的结果 */
        fun cancel() {
            cancelPending()
            token++
        }

        /** 输入变化：作废旧选择与在途请求，收起旧列表，防抖后再搜。 */
        private fun onQueryChanged(text: String) {
            val q = text.trim()
            // 文字被改动 -> 之前锁定的坐标立刻作废（绝不允许「文字不是那个地点、坐标还留着」）
            if (selected != null && selected?.name != text) selected = null
            cancelPending()
            token++
            hideResults()

            val picked = selected
            if (picked != null) {
                showPicked(picked, "")
                return
            }
            if (q.isEmpty()) {
                showIdle()
                return
            }
            if (amapKey.isBlank()) {
                showStatus(getString(R.string.poi_no_key), R.color.status_jam)
                return
            }
            if (q == cacheQuery) {
                renderResults(cacheResult)
                return
            }
            showStatus(getString(R.string.poi_status_searching), R.color.status_unknown)
            schedule(q)
        }

        private fun schedule(q: String) {
            cancelPending()
            val runnable = Runnable { startSearch(q) }
            pending = runnable
            main.postDelayed(runnable, DEBOUNCE_MS)
        }

        private fun cancelPending() {
            pending?.let { main.removeCallbacks(it) }
            pending = null
        }

        private fun startSearch(q: String) {
            if (destroyed) return
            if (!netBusy.compareAndSet(false, true)) {
                // 已有在途请求（可能是别的字段 / 静态地图）：延后重试，只保留一个待发请求
                schedule(q)
                return
            }
            val myToken = token
            val ctx = this@RouteEditActivity
            Thread {
                val list = try {
                    AmapClient.searchPoi(ctx, q, "")
                } catch (e: Exception) {
                    emptyList()
                } finally {
                    netBusy.set(false)
                }
                main.post {
                    if (destroyed || myToken != token) return@post
                    cacheQuery = q
                    cacheResult = list
                    renderResults(list)
                }
            }.start()
        }

        private fun renderResults(list: List<PoiItem>) {
            llResults.removeAllViews()
            if (list.isEmpty()) {
                llResults.visibility = View.GONE
                showStatus(getString(R.string.poi_status_no_result), R.color.status_jam)
                return
            }
            for (poi in list) {
                val row = layoutInflater.inflate(R.layout.item_poi, llResults, false)
                row.findViewById<TextView>(R.id.tvPoiName).text = poi.name
                val sub = AmapClient.poiSubtitle(poi)
                val tvSub = row.findViewById<TextView>(R.id.tvPoiSub)
                tvSub.text = sub
                tvSub.visibility = if (sub.isEmpty()) View.GONE else View.VISIBLE
                row.setOnClickListener { pick(poi) }
                llResults.addView(row)
            }
            llResults.visibility = View.VISIBLE
            showStatus(getString(R.string.poi_status_pick_hint, list.size), R.color.status_unknown)
        }

        private fun hideResults() {
            llResults.visibility = View.GONE
        }

        /**
         * 用户点选某一行。
         * - 起点/终点：回填名称并把该行 location 锁定为坐标，随后异步反查完整地址做确认显示；
         * - 途经点：追加到途经点列表并清空输入框，便于连续添加。
         */
        fun pick(poi: PoiItem) {
            cancelPending()
            token++
            hideResults()
            if (fillOnPick) {
                programmatic = true
                et.setText(poi.name)
                et.setSelection(et.text.length)
                programmatic = false
                selected = poi
                showPicked(poi, "")
                onPicked(poi)
                confirmAddress(poi)
            } else {
                selected = null
                programmatic = true
                et.setText("")
                programmatic = false
                onPicked(poi)
                showIdle()
            }
        }

        /**
         * 选定后反查完整地址（`regeocode.formatted_address`）做确认显示。
         * best-effort：未配 Key / 抢不到闸门 / 请求失败 -> 放弃，不影响已锁定的坐标。
         */
        private fun confirmAddress(poi: PoiItem) {
            if (amapKey.isBlank()) return
            if (!netBusy.compareAndSet(false, true)) return
            val myToken = token
            val ctx = this@RouteEditActivity
            Thread {
                val addr = try {
                    AmapClient.reverseGeocode(ctx, poi.location)
                } catch (e: Exception) {
                    null
                } finally {
                    netBusy.set(false)
                }
                main.post {
                    if (destroyed || myToken != token) return@post
                    if (selected?.location != poi.location) return@post
                    if (!addr.isNullOrBlank()) showPicked(poi, addr)
                }
            }.start()
        }

        /** 回填已有路线：有合法坐标视为已选定（并提示是沿用的坐标），否则留空等用户重新选。 */
        fun restore(text: String, coord: String) {
            programmatic = true
            et.setText(text)
            programmatic = false
            if (AmapClient.isLonLat(coord)) {
                selected = PoiItem(text, coord, "", "", "", "")
                showStatus(getString(R.string.poi_status_legacy), R.color.status_slow)
            } else {
                selected = null
                if (text.isEmpty()) showIdle()
                else showStatus(getString(R.string.err_need_pick, fieldLabel), R.color.status_jam)
            }
        }

        private fun showIdle() {
            if (hideIdleStatus) {
                tvStatus.visibility = View.GONE
                return
            }
            showStatus(getString(R.string.poi_status_idle), R.color.status_unknown)
        }

        private fun showPicked(poi: PoiItem, address: String) {
            val text = if (address.isBlank()) getString(R.string.poi_status_picked, poi.name)
            else getString(R.string.poi_status_picked_addr, poi.name, address)
            showStatus(text, R.color.status_smooth)
        }

        private fun showStatus(text: String, colorRes: Int) {
            tvStatus.visibility = View.VISIBLE
            tvStatus.text = text
            tvStatus.setTextColor(ContextCompat.getColor(this@RouteEditActivity, colorRes))
        }
    }

    companion object {
        /** 输入防抖窗口：连打时只发最后一次请求（QPS 保护第一层） */
        private const val DEBOUNCE_MS = 400L
    }
}
