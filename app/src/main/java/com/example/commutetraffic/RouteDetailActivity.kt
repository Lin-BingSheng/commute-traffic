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
 * 3. **拥堵路段清单常显**（`TrafficUtils.roadsLine`）：哪几段堵、各堵多长，通知栏放不下这些。
 *    一行装得下就一行说完，装不下才截到预算并给 ▾，点一下看全部。
 *
 * **为什么不默认把清单全展开**：这一页存在的第一个理由是「色带上下紧挨、横向对比红色分布」。
 * 真机实测（1216×2688，3 条路线）折叠时条目间距 81.2dp、全展开 146.5dp —— 全展开等于把这个
 * 优势拉散。所以切点放在「有价值的常显、重复的删掉」，而不是「全部摊开」。
 * 原来那块灰底明细里还有一行摘要「预计 48 分钟 · 全程 19.6 公里 · 堵 6.9 公里」：
 * 三个数字里耗时和拥堵上面两行已经写了，只有全程里程在「全程不堵」时有用，而那种情况
 * 状态行自己会补「 · 全程19.6公里」—— 所以整块删掉，不留重复。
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
        findViewById<View>(R.id.btnBack).setOnClickListener { finish() }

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
                // 取数失败的路线没有路段可言，这一行整行收起（也不可点，点开没东西看）
                ib.resRoads.visibility = View.GONE
            } else {
                ib.resEmoji.text = TrafficUtils.emoji(rt.worstStatus)
                ib.resName.text = rt.route.name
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

                // 拥堵路段清单：**常显**，只有装不下时才允许点开看全部。
                // 「能不能点」只看折叠态下有没有段落被藏起来：
                //  · 一行装得下全部 → 点开看到的内容一模一样，所以不给箭头、也不接点击，
                //    免得用户点一下发现什么也没变；
                //  · 全程畅通（congestedRoads 为空）→ 文本是空串 → 整行收起。上面那行已经写着
                //    「顺畅 · 全程19.6公里」，再补一句「全程无拥堵路段」是重复。
                val expandable = TrafficUtils.roadsLine(rt.congestedRoads, expanded = false).second
                var expanded = false
                renderRoads(ib, rt, expanded, expandable)
                if (expandable) {
                    ib.root.setOnClickListener {
                        expanded = !expanded
                        renderRoads(ib, rt, expanded, expandable)
                    }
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

    /**
     * 画「拥堵路段」这一行，并把耗时右边的展开指示一起刷新。
     *
     * 耗时右边是**三态**：不能展开 → 只有「48分」；能展开且收起 → 「48分 ▾」；展开中 → 「48分 ▴」。
     * 不能展开时坚决不画箭头 —— 画了就会有人去点，点完内容一模一样，比没有箭头更让人困惑。
     *
     * 箭头挂在耗时后面而不是路段行末尾：路段行本身可能很长，末尾再挂箭头容易折行；
     * 而耗时那一行末尾本来就有空位，位置从头到尾没变过。
     */
    private fun renderRoads(
        ib: ItemResultBinding,
        rt: RouteTraffic,
        expanded: Boolean,
        expandable: Boolean
    ) {
        val text = TrafficUtils.roadsLine(rt.congestedRoads, expanded).first
        ib.resRoads.text = text
        // 空串（全程畅通）就整行收起：不留一条空白行把色带间距撑开
        ib.resRoads.visibility = if (text.isEmpty()) View.GONE else View.VISIBLE
        ib.resDuration.text = durationLabel(rt.durationMin, expanded, expandable)
    }

    /** 耗时 + 展开指示（▾ 收起 / ▴ 展开）；[expandable] 为 false 时不带箭头。 */
    private fun durationLabel(minutes: Int, expanded: Boolean, expandable: Boolean): String {
        val arrow = when {
            !expandable -> ""
            expanded -> " ▴"
            else -> " ▾"
        }
        // 注意 `${minutes}` 必须带大括号：Kotlin 里中文字符是合法标识符字符，
        // 美元符后面直接跟 minutes 再接「分」，会被词法当成一个叫 minutes分 的整体标识符 →
        // 未定义、编译不过。这里也刻意不写裸插值，避免说明本身踩同一个坑。
        return "${minutes}分$arrow"
    }

    companion object {
        fun start(ctx: Context, direction: Int) {
            val i = Intent(ctx, RouteDetailActivity::class.java)
            i.putExtra("direction", direction)
            ctx.startActivity(i)
        }
    }
}
