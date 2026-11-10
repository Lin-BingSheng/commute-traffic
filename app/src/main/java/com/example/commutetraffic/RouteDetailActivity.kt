package com.example.commutetraffic

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.example.commutetraffic.data.RouteStore
import com.example.commutetraffic.databinding.ActivityRouteDetailBinding
import com.example.commutetraffic.databinding.ItemResultBinding
import com.example.commutetraffic.model.DIR_WORK
import com.example.commutetraffic.model.RouteTraffic
import com.example.commutetraffic.R
import com.example.commutetraffic.net.AmapClient
import com.example.commutetraffic.util.TrafficUtils

/**
 * 详情页：**给出通知栏物理上做不到的三件事**。
 *
 * 1. 每条路一条**连续色带**（`widget/BandView`，按原始 100~200 个 tmc 分段等比例绘制），
 *    三条路线的色带等宽、上下紧挨 —— 一眼能横向对比红色分布；
 * 2. 折叠态就显示**最堵哪一段**（`TrafficUtils.statusLine`，与通知栏折叠态同一套拼装）；
 * 3. 点开条目给出**全部拥堵路段 + 各自米数**（按起点到终点顺序），通知栏放不下这些。
 *
 * 「推荐」标识已取消：按耗时排序后第一条就是最快的，排序本身就是推荐（与通知栏一致）。
 */
class RouteDetailActivity : AppCompatActivity() {
    private lateinit var binding: ActivityRouteDetailBinding
    private var direction = DIR_WORK

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityRouteDetailBinding.inflate(layoutInflater)
        setContentView(binding.root)

        direction = intent.getIntExtra("direction", DIR_WORK)
        // 标题走 strings.xml，不在代码里写字面量：写死在代码里的中文，换语言时会被整套漏掉
        // （strings.xml 里找不到这一条，翻译的人也就没机会译它）。
        binding.tvTitle.text = getString(
            if (direction == DIR_WORK) R.string.detail_title_work else R.string.detail_title_home
        )
        binding.btnRefresh.setOnClickListener { load() }
        load()
    }

    private fun load() {
        showHint(getString(R.string.detail_loading))
        binding.detailContainer.removeAllViews()
        Thread {
            val routes = RouteStore.load(this).filter { it.direction == direction }
            val results = if (routes.isEmpty()) emptyList() else AmapClient.evaluate(this, routes)
            Handler(Looper.getMainLooper()).post { render(results) }
        }.start()
    }

    private fun render(results: List<RouteTraffic>) {
        binding.detailContainer.removeAllViews()
        if (results.isEmpty()) {
            showHint(getString(R.string.detail_no_routes))
            return
        }
        // 按耗时排序后渲染：用户录入顺序 ≠ 快慢顺序。第一条就是最快那条（隐式推荐）。
        val sorted = TrafficUtils.sortByDuration(results)
        // 顶部提示位现在只服务降级说明（推荐结论条已取消），没有降级就整行收起、不占位置。
        if (sorted.any { it.degraded }) {
            showHint(getString(R.string.degraded_hint))
        } else {
            hideHint()
        }

        sorted.forEachIndexed { index, rt ->
            val ib = ItemResultBinding.inflate(layoutInflater)
            // 1px 分隔线画在条目底部；最后一条不画，避免列表尾部多一条悬空线
            ib.resDivider.visibility = if (index == sorted.lastIndex) View.GONE else View.VISIBLE

            if (rt.error != null) {
                ib.resEmoji.text = "⚠️"
                ib.resName.text = rt.route.name
                ib.resDuration.text = ""
                ib.resStatus.text = rt.error
                ib.resBand.visibility = View.GONE
                ib.resDetail.visibility = View.GONE
            } else {
                ib.resEmoji.text = TrafficUtils.emoji(rt.worstStatus)
                ib.resName.text = rt.route.name
                ib.resDuration.text = durationLabel(rt.durationMin, false)
                // 折叠态就给出「最堵哪一段」：状态词 · 堵X · 最堵Y（与通知栏折叠态同一函数）
                // 折叠态就把「多难受、堵在哪」说完：状态 + 拥堵里程 + 最堵路名。
                // 全畅通时 statusLine 只剩状态词，补上全程里程——否则「顺畅」两个字
                // 等于什么也没告诉用户（与通知栏 contentText 的口径保持一致）。
                ib.resStatus.text = buildString {
                    append(TrafficUtils.statusLine(rt))
                    if (rt.congestedMeters == 0 && rt.distanceMeters > 0) {
                        append(" · 全程").append(TrafficUtils.formatMeters(rt.distanceMeters))
                    }
                }
                // 文字用深色调（colorRes），不要用色带的亮色：亮红/亮绿在浅色卡片上对比度不足。
                ib.resStatus.setTextColor(
                    ContextCompat.getColor(this, TrafficUtils.colorRes(rt.worstStatus))
                )

                bindBand(ib, rt)

                // 明细区（默认收起，点条目展开）：摘要 + 全部拥堵路段（起点→终点顺序）
                ib.resDetailSummary.text =
                    if (rt.congestedMeters > 0)
                        getString(
                            R.string.detail_summary_jam,
                            rt.durationMin,
                            spacedMeters(rt.distanceMeters),
                            spacedMeters(rt.congestedMeters)
                        )
                    else
                        getString(
                            R.string.detail_summary,
                            rt.durationMin,
                            spacedMeters(rt.distanceMeters)
                        )
                ib.resDetailRoads.text =
                    if (rt.congestedRoads.isEmpty()) {
                        "全程无拥堵路段"
                    } else {
                        // 顺序 = congestedRoads 的首次出现顺序 = 起点→终点，不要排序、不要按米数重排
                        rt.congestedRoads.joinToString(" · ") {
                            "${it.name} ${TrafficUtils.formatMeters(it.meters)}"
                        }
                    }
                ib.root.setOnClickListener {
                    val expand = ib.resDetail.visibility != View.VISIBLE
                    ib.resDetail.visibility = if (expand) View.VISIBLE else View.GONE
                    ib.resDuration.text = durationLabel(rt.durationMin, expand)
                }
            }
            binding.detailContainer.addView(ib.root)
        }
    }

    /**
     * 连续色带：把**原始 tmc 分段**交给 [com.example.commutetraffic.widget.BandView]
     * 按距离比例 drawRect（不再用 bandCells 压成 20 格 —— 20 格与通知栏 14 格只差 6 格，
     * 看不出区别；连续色带才能看出「红色具体压在哪个位置」）。
     * 无分段 / 总距离 0 时整条收起：空白带会被误读成「全程未知」。
     *
     * 颜色不在这里给：`BandView` 内部按段调 `TrafficUtils.bandColorRes`（填充色），
     * 与地图折线同一套；本页的状态**文字**才用 `colorRes`（深色调）。
     */
    private fun bindBand(ib: ItemResultBinding, rt: RouteTraffic) {
        if (rt.segments.isEmpty() || rt.segments.sumOf { it.distance } <= 0) {
            ib.resBand.visibility = View.GONE
            return
        }
        ib.resBand.visibility = View.VISIBLE
        ib.resBand.setSegments(rt.segments)
    }

    /** 顶部提示位（降级说明 / 加载中 / 空态）：只有一行文字，没有推荐结论。 */
    private fun showHint(text: String) {
        binding.tvHint.text = text
        binding.tvHint.visibility = View.VISIBLE
    }

    private fun hideHint() {
        binding.tvHint.text = ""
        binding.tvHint.visibility = View.GONE
    }

    /** 耗时 + 展开指示箭头（▾ 收起 / ▴ 展开），让"点条目看明细"有可发现的入口。 */
    private fun durationLabel(minutes: Int, expanded: Boolean): String =
        "${minutes}分 " + if (expanded) "▴" else "▾"

    /** 详情页用：给单位前加一个空格（`19.6 公里`），与通知栏的紧凑写法区分。 */
    private fun spacedMeters(meters: Int): String {
        val s = TrafficUtils.formatMeters(meters)
        val unit = if (meters < 1000) "米" else "公里"
        return s.removeSuffix(unit) + " " + unit
    }

    companion object {
        fun start(ctx: Context, direction: Int) {
            val i = Intent(ctx, RouteDetailActivity::class.java)
            i.putExtra("direction", direction)
            ctx.startActivity(i)
        }
    }
}
