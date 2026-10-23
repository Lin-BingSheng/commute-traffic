package com.example.commutetraffic

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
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
        val recommended = TrafficUtils.pickRecommended(results)
        val anyDegraded = results.any { it.degraded }
        binding.tvRecommend.text = buildString {
            // 真实调用失败回退 mock（degraded）时，在推荐条最前面加降级提示
            if (anyDegraded) append("${getString(R.string.degraded_hint)}\n")
            if (recommended != null)
                append("👉 推荐走：${recommended.route.name}（${recommended.durationMin}分·${TrafficUtils.label(recommended.worstStatus)}）")
            else
                append("暂无可用路线")
        }

        for (rt in results) {
            val ib = ItemResultBinding.inflate(layoutInflater)
            if (rt.error != null) {
                ib.resEmoji.text = "⚠️"
                ib.resName.text = rt.route.name
                ib.resStatus.text = rt.error
                ib.resRoads.text = ""
            } else {
                ib.resEmoji.text = TrafficUtils.emoji(rt.worstStatus)
                ib.resName.text = rt.route.name
                ib.resDuration.text = "${rt.durationMin}分"
                ib.resStatus.text = TrafficUtils.label(rt.worstStatus) +
                    if (rt.congestedMeters > 0) " · 堵${TrafficUtils.formatMeters(rt.congestedMeters)}" else ""
                ib.resStatus.setTextColor(
                    ContextCompat.getColor(this, TrafficUtils.colorRes(rt.worstStatus))
                )
                ib.resRoads.text = if (rt.congestedRoads.isNotEmpty())
                    "拥堵路段：${rt.congestedRoads.joinToString("、")}"
                else "全程无拥堵路段"
            }
            binding.detailContainer.addView(ib.root)
        }
    }

    companion object {
        fun start(ctx: Context, direction: Int) {
            val i = Intent(ctx, RouteDetailActivity::class.java)
            i.putExtra("direction", direction)
            ctx.startActivity(i)
        }
    }
}
