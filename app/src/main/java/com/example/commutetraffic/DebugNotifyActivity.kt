package com.example.commutetraffic

import android.app.Activity
import android.os.Bundle
import com.example.commutetraffic.model.CongestedRoad
import com.example.commutetraffic.model.DIR_WORK
import com.example.commutetraffic.model.Route
import com.example.commutetraffic.model.RouteTraffic
import com.example.commutetraffic.model.TrafficSegment
import com.example.commutetraffic.util.NotificationHelper

/**
 * 仅用于真机 / 模拟器验证：把规格 §3 的三种样例路况直接喂给真实的
 * [NotificationHelper.notifyDirection]（复用正式发通知全链路），再用
 * `adb shell dumpsys notification` 抓取系统实际收到的标题 / 正文 / 展开文逐字核对。
 *
 * 不参与任何正式功能；验证完成后应删除本文件并移除 Manifest 中的注册。
 */
class DebugNotifyActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val case = intent.getIntExtra("case", 1)
        val rt = when (case) {
            2 -> buildCase2()      // 拥堵带路名（S2）
            3 -> buildCase3()      // 严重拥堵（S7）
            else -> buildCase1()   // 纯缓行（S8）
        }
        NotificationHelper.notifyDirection(this, DIR_WORK, listOf(rt))
        finish()
    }

    /** S8 纯缓行：整条路大体顺畅、只有一小段慢。 */
    private fun buildCase1() = RouteTraffic(
        route = Route("debug_s8", "海翔大道", DIR_WORK, "起点", "终点"),
        durationSec = 27 * 60,
        segments = listOf(
            TrafficSegment("畅通", 18500),
            TrafficSegment("缓行", 800)
        )
    )

    /** S2 拥堵带路名：有拥堵段、记录最堵路名「仙岳路」。 */
    private fun buildCase2() = RouteTraffic(
        route = Route("debug_s2", "成功大道", DIR_WORK, "起点", "终点"),
        durationSec = 31 * 60,
        segments = listOf(
            TrafficSegment("缓行", 12700),
            TrafficSegment("拥堵", 5100)
        ),
        congestedRoads = listOf(CongestedRoad("仙岳路", 5100))
    )

    /** S7 严重拥堵：有严重拥堵段、记录最堵路名「演武大桥」。 */
    private fun buildCase3() = RouteTraffic(
        route = Route("debug_s7", "环岛干道", DIR_WORK, "起点", "终点"),
        durationSec = 38 * 60,
        segments = listOf(
            TrafficSegment("缓行", 8500),
            TrafficSegment("严重拥堵", 12500)
        ),
        congestedRoads = listOf(CongestedRoad("演武大桥", 12500))
    )
}
