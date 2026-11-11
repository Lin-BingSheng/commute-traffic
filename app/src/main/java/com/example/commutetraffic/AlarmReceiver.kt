package com.example.commutetraffic

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.example.commutetraffic.data.RouteStore
import com.example.commutetraffic.model.DIR_WORK
import com.example.commutetraffic.net.AmapClient
import com.example.commutetraffic.util.NotificationHelper
import com.example.commutetraffic.util.Prefs
import com.example.commutetraffic.util.ScheduleUtils

class AlarmReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val direction = intent.getIntExtra("direction", DIR_WORK)
        // 这次本该响的时刻，排闹钟时随 PendingIntent 带过来的（见 ScheduleUtils.EXTRA_SCHEDULED_AT）。
        // 老版本排下的闹钟没有这个 extra，读到 0L，后面会自动退回「从现在就往后算」。
        // 不能拿下面那个 wokeAt 顶替它：某些 ROM 会提前触发，拿"被叫醒的时刻"当基准
        // 就会把下一次排成"20 秒后再响一次"。
        val intendedAt = intent.getLongExtra(ScheduleUtils.EXTRA_SCHEDULED_AT, 0L)
        // 闹钟**真正**被叫醒的时刻。和 intendedAt 一起记下来：两者之差就是系统把唤醒
        // 推后了多少。真机出现过「实际推送比设定晚 10 分钟」，只有把这两个时刻分开落盘，
        // 才能分清是「系统推后了唤醒」还是「唤醒准时、通知被系统冻住」。
        val wokeAt = System.currentTimeMillis()

        // 必须 goAsync()：本次广播要发网络请求、耗时数秒。
        // 若直接 return，系统认为广播已处理完，App 在后台又没有活跃组件，会立刻进入
        // cached 状态被 frozen（Android 12+ 的 cached app freezer）。此时子线程的网络
        // 请求会被一起挂起，Handler.post 永远不执行，通知静默丢失 —— 而「不打开 App、
        // 只等通知」正是本 App 的主要使用方式，正好命中冻结条件。
        val pending = goAsync()

        // 网络请求必须放子线程，结果回来再发通知。
        // 具体处理放在 handleAlarm 里：那边要用「提前 return」退出 0 条路线这条分支，
        // 放在普通函数里最稳 —— 这里的 runnable 是 SAM 转换的 lambda，往里写带标签的
        // return 能不能编译过，本机没 Gradle 验不了，不值得拿线上闹钟赌。
        Thread { handleAlarm(context, direction, intendedAt, wokeAt, pending) }.start()
    }

    /**
     * 一次闹钟到点的完整处理：读本方向的候选路线 → 取路况 → 回主线程发（或撤）通知。
     *
     * 0 条候选路线时**什么都不发**：那种情况下并没有「失败」，只是用户还没配路线。
     * 之前这里会拿空列表继续往下走，落进 [com.example.commutetraffic.util.TrafficUtils.buildNotificationContent]
     * 里 `recommended == null` 那条「路况没取到，点开重试」—— 那条文案是给「有路线但全部
     * 取数失败」写的，用在 0 条候选路线上说的就是假话：用户点进去看到的是「这个方向还没有
     * 候选路线，先去主页添加」。闹钟每天都会响，等于每天推一条说错话的通知。
     *
     * 主页在 0 条路线时已经把「看路况」入口藏了，通知是最后一个还指向空页的入口，这里堵上。
     */
    private fun handleAlarm(
        context: Context,
        direction: Int,
        intendedAt: Long,
        wokeAt: Long,
        pending: BroadcastReceiver.PendingResult
    ) {
        try {
            val routes = RouteStore.load(context).filter { it.direction == direction }

            if (routes.isEmpty()) {
                // 不发通知，只把通知栏里那条旧的撤掉（用户可能刚把某个方向的路线删光，
                // 昨天那条还挂着，点进去同样是空页），然后结束这次广播。
                // 这次广播的 pending.finish() 只在这一个地方调，不会重复。
                Handler(Looper.getMainLooper()).post {
                    try {
                        NotificationHelper.cancelDirection(context, direction)
                    } catch (e: Exception) {
                        Log.e(TAG, "cancel failed", e)
                    } finally {
                        // 撤通知也是「这次闹钟处理完了」，同样记一笔：否则用户把路线删光后，
                        // 主页会一直挂着上一条记录，时间对不上反而误导。
                        // 顺序要紧：先记录再 finish —— 记录若被 catch 兜住，finish 照跑；
                        // 反过来则可能出现「广播已收尾、记录还没写」时进程被杀的缺口。
                        recordFire(context, direction, intendedAt, wokeAt)
                        pending.finish()
                    }
                }
                // 提前退出：下面「取路况 + 发通知」那段不再执行。
                // 这个 return 不会跳过外层 finally —— ScheduleUtils.rescheduleAfterFire 照常把
                // 下一次的闹钟排上。千万别顺手改成「0 条就不排闹钟」：漏排一次闹钟，用户以后添加了
                // 路线也永远不会再响，而且没有任何报错；比起每天空跑一次本地广播（几乎不耗电、
                // 不发通知、用户完全感知不到），那个代价大得多，且发现不了。
                return
            }

            val results = AmapClient.evaluate(context, routes)
            Handler(Looper.getMainLooper()).post {
                try {
                    NotificationHelper.notifyDirection(context, direction, results)
                } catch (e: Exception) {
                    Log.e(TAG, "notify failed", e)
                } finally {
                    // 记录点必须在这里：notifyDirection 返回之后才算「通知真的发出去了」。
                    // notify() 只是把任务交给系统、立刻返回，所以这里记下的时刻就是
                    // 「我们这边完成投递」的时刻 —— 若它比 intendedAt 晚很多，说明整段处理
                    // 被系统冻住了（而不是我们算得晚）。
                    recordFire(context, direction, intendedAt, wokeAt)
                    pending.finish()
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "alarm handling failed", e)
            pending.finish()
        } finally {
            // 排好下一次（AlarmManager 的闹钟不跨天，需要每天续上）。
            // 放在 finally 里：即使本次取数失败、或者上面因为 0 条路线提前 return 了，
            // 也必须把下一次的闹钟排上，否则一次异常会让此后所有天的提醒都消失。
            //
            // 按「这次本该响的时刻」（intendedAt）往后推，而不是按"现在"、更不是按 wokeAt：
            // 某些厂商 ROM 会提前触发闹钟（实测 23:25 的闹钟 23:24:39.5 就响了）。若从
            // "现在"/"被叫醒的时刻"算，"今天 23:25"还在未来 → 不加一天 → 20 秒后再响一次，
            // 同一天响两次、反复重触发，真正的下一次永远排不出去。intendedAt 是排闹钟时
            // 写进去的那个时刻，与"什么时候被叫醒"无关。
            ScheduleUtils.rescheduleAfterFire(context, direction, intendedAt)
        }
    }

    /**
     * 把这次闹钟的三个时刻落盘，并打一行日志。
     *
     * 包 try/catch 是必须的：这行调用就在 `pending.finish()` 之前的同一个 finally 里，
     * 写记录失败（存储满、进程正在被杀）绝不能把 finish 一起带走 —— 那样系统要等到
     * 广播超时才认为处理完，而这段时间整段算在「App 还在跑」，反而更容易被判定为
     * 后台耗电而限制。
     *
     * 日志在真机上可能读不到（部分 ROM 屏蔽 shell 读 logcat），但 CI / 模拟器上一条命令
     * 就能看见三个时刻的差，比让用户描述「大概晚了十几分钟」准得多。
     */
    private fun recordFire(context: Context, direction: Int, intendedAt: Long, wokeAt: Long) {
        try {
            val notifiedAt = System.currentTimeMillis()
            Prefs.setLastFireRecord(context, direction, intendedAt, wokeAt, notifiedAt)
            Log.i(
                TAG,
                "fire dir=$direction intended=$intendedAt woke=$wokeAt" +
                    " notified=$notifiedAt late=${notifiedAt - intendedAt}ms"
            )
        } catch (e: Exception) {
            Log.e(TAG, "record fire failed", e)
        }
    }

    private companion object {
        const val TAG = "AlarmReceiver"
    }
}
