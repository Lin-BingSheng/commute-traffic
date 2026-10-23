package com.example.commutetraffic.widget

import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.example.commutetraffic.databinding.ItemWaypointBinding
import com.example.commutetraffic.model.PoiItem

/**
 * 途经点列表适配器。
 *
 * 数据源是 RouteEditActivity 里那个 **同一个** `MutableList<PoiItem>` 实例（不是副本）：
 * 拖动排序在 `ItemTouchHelper.onMove` 里直接 `Collections.swap` 这个 list，
 * 于是「列表显示顺序 == 保存时拼接 waypointsText / waypointsCoord 的顺序」天然成立。
 *
 * 序号按 `position + 1` 实时渲染：交换 / 删除后由 Activity 调 `notifyItemMoved` /
 * `notifyItemRemoved` / `notifyItemRangeChanged` 触发重绑，序号不会和位置脱节。
 */
class WpAdapter(
    private val items: List<PoiItem>,
    private val onRemove: (position: Int) -> Unit,
    private val onStartDrag: (holder: RecyclerView.ViewHolder) -> Unit
) : RecyclerView.Adapter<WpAdapter.VH>() {

    inner class VH(val binding: ItemWaypointBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
        VH(ItemWaypointBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val b = holder.binding
        b.tvWpIndex.text = (position + 1).toString()
        b.tvWpName.text = items[position].name

        b.btnWpRemove.setOnClickListener {
            // 用点击时的 position 而不是绑定时的 position：条目被拖动/删除后绑定副本会过期。
            // 这里用 adapterPosition 而不是 bindingAdapterPosition —— 后者要 recyclerview 1.2.0+，
            // 而本项目只靠 material 传递进来的 recyclerview（版本由 Maven 解析决定，本机无法验证），
            // adapterPosition 在各版本都存在（新版仅标记 deprecated，不影响编译）。
            @Suppress("DEPRECATION")
            val pos = holder.adapterPosition
            if (pos != RecyclerView.NO_POSITION) onRemove(pos)
        }

        // 只在把手上按下时才起拖（Activity 侧 isLongPressDragEnabled = false）：
        // 返回 false 不消费事件，涟漪与父容器的滚动仍按原样工作。
        b.ivDragHandle.setOnTouchListener { _, event ->
            if (event.actionMasked == MotionEvent.ACTION_DOWN) onStartDrag(holder)
            false
        }
    }
}
