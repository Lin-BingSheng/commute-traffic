package com.example.commutetraffic.widget

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import androidx.core.content.ContextCompat
import com.example.commutetraffic.model.TrafficSegment
import com.example.commutetraffic.util.TrafficUtils

/**
 * 连续路况色带：按 segments 的距离比例横向铺满，段与段之间不留间隙。
 *
 * 与通知栏的 emoji 色带（14 格，受一行宽度限制）不同：这里直接画原始 tmc 分段，
 * 一条路可能有 100~200 段，每段宽度 = 控件宽度 × 该段距离 / 总距离。
 * 段数不受格数限制，视觉上是一条真正的色带。
 *
 * **为什么这里能画 100+ 段而通知栏只能 14 格**：
 * - 通知栏是**字符网格**：14 个 emoji 就要占满一行（14 × 1.2 ≈ 16.8 字宽，见 `NOTIF_BAND_CELLS`），
 *   再多必然折行，而折行会把下面的行数预算吃掉（展开态每条路线固定 2 行：一条说明行 +
 *   一条色带行，最多 `MAX_NOTIFICATION_ROUTES` = 3 条 = 6 行，加 title 共 7 行，没有余量给折行）。
 *   所以通知栏必须先用 `TrafficUtils.bandCells(segments, 14)` 把 196 段**压成 14 格**。
 * - 这里是**像素画布**：宽度由屏幕决定（一条 1080px 的带子有 1080 个可寻址像素），
 *   用 `drawRect` 一次循环画完，不生成任何 View。段数多只是画 200 个矩形（GPU 合成一条显示
 *   列表，不是 200 个 View 参与布局/测量），代价可以忽略。
 *
 * 取舍：**不做「最小 1px 宽度」补偿**。极端密集时（单段 < 1px）段宽舍入后为 0，直接跳过不画；
 * 若强行给每段补 1px，总宽会超出控件宽度、右端被裁掉，色带与「左端=出发地、右端=目的地」
 * 的语义就错了。分不清个别亚像素段是物理限制，不是 bug。
 *
 * 颜色只用 `TrafficUtils.bandColorRes(status)` 这一套**填充色**映射（与地图折线同源）。
 * **不要**换成 `colorRes`：那是给文字用的深色调，画成色带会偏暗（用户实测反馈「颜色偏暗」）。
 * 通知栏仍是 emoji 色带，与本 View 的配色互不影响。
 */
class BandView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val paint = Paint()
    private val clip = Path()
    private val bounds = RectF()
    private val cornerRadius = CORNER_DP * resources.displayMetrics.density

    private var segments: List<TrafficSegment> = emptyList()

    init {
        paint.isAntiAlias = false // 竖条是纯色矩形，关掉抗锯齿让边界落在整像素上
    }

    /**
     * 设置要画的分段（**原始 tmc 顺序**：左端=出发地，右端=目的地，不要反向、不要排序）。
     * 触发重绘；空列表 / 总距离 0 时 [onDraw] 直接返回（控件留白，调用方一般会把本 View 置 GONE）。
     */
    fun setSegments(list: List<TrafficSegment>) {
        segments = list
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        // 圆角只做在整条带子的两端：用一条圆角路径裁剪，段与段之间仍然是硬边
        bounds.set(0f, 0f, w.toFloat(), h.toFloat())
        clip.reset()
        clip.addRoundRect(bounds, cornerRadius, cornerRadius, Path.Direction.CW)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val total = segments.sumOf { it.distance }
        val w = width.toFloat()
        val h = height.toFloat()
        // 没有分段 / 总距离为 0 / 还没测量出宽度：不画，也不崩
        if (total <= 0 || w <= 0f || h <= 0f) return

        val save = canvas.save()
        canvas.clipPath(clip)

        // 用「累计里程 × 宽度 / 总里程」算每段的左右边界：误差不会逐段累积，
        // 最后一段的 right 恰好等于 w（总宽不溢出）。
        var traveled = 0.0
        for (seg in segments) {
            if (seg.distance <= 0) continue // 0 距离段不占宽度
            val left = (w * traveled / total).toFloat()
            traveled += seg.distance
            val right = (w * traveled / total).toFloat()
            if (right <= left) continue // 段宽舍入后为 0：跳过，不做最小 1px 补偿
            paint.color = ContextCompat.getColor(context, TrafficUtils.bandColorRes(seg.status))
            canvas.drawRect(left, 0f, right, h, paint)
        }

        canvas.restoreToCount(save)
    }

    private companion object {
        /** 两端圆角（dp）。高度由布局给（建议 10dp），这里只管拐角。 */
        const val CORNER_DP = 2f
    }
}
