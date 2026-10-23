package com.example.commutetraffic

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.LinearLayout
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.example.commutetraffic.data.RouteStore
import com.example.commutetraffic.databinding.ActivityRouteDetailBinding
import com.example.commutetraffic.databinding.ItemResultBinding
import com.example.commutetraffic.model.DIR_HOME
import com.example.commutetraffic.model.DIR_WORK
import com.example.commutetraffic.model.RouteTraffic
import com.example.commutetraffic.R
import com.example.commutetraffic.net.AmapClient
import com.example.commutetraffic.util.TrafficUtils

class RouteDetailActivity : AppCompatActivity() {
    private lateinit var binding: ActivityRouteDetailBinding
    private var direction = DIR_WORK

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityRouteDetailBinding.inflate(layoutInflater)
        setContentView(binding.root)

        direction = intent.getIntExtra("direction", DIR_WORK)
        binding.tvTitle.text =
            if (direction == DIR_WORK) "上班路况（实时）" else "下班路况（实时）"
        binding.btnRefresh.setOnClickListener { load() }
        load()
    }

    private fun load() {
        binding.tvRecommend.text = "加载中…"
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
            binding.tvRecommend.text = "这个方向还没有候选路线，先去主页添加"
            return
        }
        // 按耗时排序后渲染：用户录入顺序 ≠ 快慢顺序
        val sorted = TrafficUtils.sortByDuration(results)
        val recommended = TrafficUtils.pickRecommended(sorted)
        val anyDegraded = sorted.any { it.degraded }
        binding.tvRecommend.text = buildString {
            // 真实调用失败回退 mock（degraded）时，在推荐条最前面加降级提示
            if (anyDegraded) append("${getString(R.string.degraded_hint)}\n")
            if (recommended != null)
                append("👉 推荐走：${recommended.route.name}（${recommended.durationMin}分·${TrafficUtils.label(recommended.worstStatus)}）")
            else
                append("暂无可用路线")
        }

        for (rt in sorted) {
            val ib = ItemResultBinding.inflate(layoutInflater)
            val isRecommended = rt === recommended

            if (rt.error != null) {
                ib.resEmoji.text = "⚠️"
                ib.resName.text = rt.route.name
                ib.resDuration.text = ""
                ib.resStatus.text = rt.error
                ib.resBand.visibility = View.GONE
                ib.resDetail.visibility = View.GONE
            } else {
                // 推荐那条加高亮：标题前 👉 + 卡片底色略深（不只靠顶部那行文字）
                ib.resEmoji.text = TrafficUtils.emoji(rt.worstStatus)
                ib.resName.text =
                    if (isRecommended) "👉 ${rt.route.name}" else rt.route.name
                ib.resDuration.text = durationLabel(rt.durationMin, false)
                ib.resStatus.text = TrafficUtils.label(rt.worstStatus) +
                    if (rt.congestedMeters > 0) " · 堵${TrafficUtils.formatMeters(rt.congestedMeters)}" else ""
                ib.resStatus.setTextColor(
                    ContextCompat.getColor(this, TrafficUtils.colorRes(rt.worstStatus))
                )
                if (isRecommended) {
                    ib.root.setBackgroundColor(
                        ContextCompat.getColor(this, R.color.card_recommended)
                    )
                }

                bindBand(ib, rt)

                // 明细区（默认收起，点卡片展开）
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
     * 真色块色带：bandCells 给出 [TrafficUtils.DETAIL_BAND_CELLS] 个状态后**动态**生成格子。
     * 20 个 View 可以接受；绝不按 tmc 分段数（真实响应 196 段）生成 View。
     */
    private fun bindBand(ib: ItemResultBinding, rt: RouteTraffic) {
        val cells = TrafficUtils.bandCells(rt.segments, TrafficUtils.DETAIL_BAND_CELLS)
        ib.resBand.removeAllViews()
        if (cells.isEmpty()) {
            ib.resBand.visibility = View.GONE
            return
        }
        ib.resBand.visibility = View.VISIBLE
        for (status in cells) {
            val cell = View(this)
            cell.layoutParams =
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
            cell.setBackgroundColor(ContextCompat.getColor(this, TrafficUtils.bandColorRes(status)))
            ib.resBand.addView(cell)
        }
    }

    /** 耗时 + 展开指示箭头（▾ 收起 / ▴ 展开），让"点卡片看明细"有可发现的入口。 */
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
