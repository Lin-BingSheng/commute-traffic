package com.example.commutetraffic.util

import android.content.Context
import android.content.SharedPreferences

/**
 * 上一次闹钟的三个时刻，用来定位「通知比设定晚」到底晚在哪一段。
 *
 * 真机反馈过「实际推送比设定晚 10 分钟」，而「晚」只可能来自两处，修法完全不同：
 *  - [wokeAt] 就明显晚于 [intendedAt] → **系统把唤醒推后了**（国产 ROM 的省电策略常见）；
 *  - [wokeAt] 准时、只有 [notifiedAt] 晚 → 闹钟没问题，是**我们的通知被系统冻住**：
 *    广播窗口只有约 10 秒，之后进程进入 cached 状态被冻结，网络请求跟着挂起，
 *    等用户拿起手机解锁那一刻才解冻发出 —— 表现就是「晚十几分钟」。
 * 分不清这两者就动手，八成白做；三个时刻一落盘，一次实测就能定性。
 *
 * 全部是绝对墙钟毫秒。任一项为 0 表示「还没记录过」（老版本升级上来就是这样）。
 */
data class LastFireRecord(
    val direction: Int,
    val intendedAt: Long,
    val wokeAt: Long,
    val notifiedAt: Long
)

object Prefs {
    private const val NAME = "commute_prefs"
    private const val WORK_H = "work_hour"
    private const val WORK_M = "work_min"
    private const val HOME_H = "home_hour"
    private const val HOME_M = "home_min"
    private const val EXACT_ALARM_GRANTED = "exact_alarm_granted"
    private const val EXACT_ALARM_PROMPTED = "exact_alarm_prompted"
    // 通知权限只主动问一次；之后交给主页常驻状态条（不能每次启动都弹系统权限框）
    private const val NOTIFY_PERMISSION_PROMPTED = "notify_permission_prompted"
    // 高德 Web 服务 Key：App 内运行时填写并持久化（闹钟冷启动进程也能读到）
    private const val AMAP_WEB_KEY = "amap_web_key"
    // 高德 Android 平台 Key：只给地图 SDK（MapView）用，与上面的 Web 服务 Key 是两套东西
    private const val AMAP_ANDROID_KEY = "amap_android_key"
    // 是否同意高德隐私政策（决定地图/定位相关功能可用性）
    private const val PRIVACY_AGREED = "privacy_agreed"
    // 是否已经问过一次（拒绝后不再每次启动都弹，避免骚扰；用户可从地图选点页重新同意）
    private const val PRIVACY_PROMPTED = "privacy_prompted"
    // 上一次闹钟的三个时刻（见 LastFireRecord）。键不存在 / 值为 0 = 还没记录过。
    private const val LAST_FIRE_DIR = "last_fire_dir"
    private const val LAST_INTENDED_AT = "last_intended_at"
    private const val LAST_WOKE_AT = "last_woke_at"
    private const val LAST_NOTIFIED_AT = "last_notified_at"

    private fun sp(ctx: Context): SharedPreferences =
        ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE)

    fun getWorkTime(ctx: Context): Pair<Int, Int> =
        sp(ctx).let { Pair(it.getInt(WORK_H, 8), it.getInt(WORK_M, 0)) }

    fun setWorkTime(ctx: Context, h: Int, m: Int) =
        sp(ctx).edit().putInt(WORK_H, h).putInt(WORK_M, m).apply()

    fun getHomeTime(ctx: Context): Pair<Int, Int> =
        sp(ctx).let { Pair(it.getInt(HOME_H, 18), it.getInt(HOME_M, 0)) }

    fun setHomeTime(ctx: Context, h: Int, m: Int) =
        sp(ctx).edit().putInt(HOME_H, h).putInt(HOME_M, m).apply()

    // 记录上次见到的精准闹钟权限状态，用于 onResume 检测"刚从拒绝变成已授权"
    fun isExactAlarmGranted(ctx: Context): Boolean =
        sp(ctx).getBoolean(EXACT_ALARM_GRANTED, false)

    fun setExactAlarmGranted(ctx: Context, granted: Boolean) =
        sp(ctx).edit().putBoolean(EXACT_ALARM_GRANTED, granted).apply()

    // 是否已经引导过一次：用户拒绝后不再反复弹窗打扰
    fun isExactAlarmPrompted(ctx: Context): Boolean =
        sp(ctx).getBoolean(EXACT_ALARM_PROMPTED, false)

    fun setExactAlarmPrompted(ctx: Context, prompted: Boolean) =
        sp(ctx).edit().putBoolean(EXACT_ALARM_PROMPTED, prompted).apply()

    /** 是否已经主动问过一次通知权限。问过就不再弹框，改由主页状态条常驻提示。 */
    fun isNotifyPermissionPrompted(ctx: Context): Boolean =
        sp(ctx).getBoolean(NOTIFY_PERMISSION_PROMPTED, false)

    fun setNotifyPermissionPrompted(ctx: Context, prompted: Boolean) =
        sp(ctx).edit().putBoolean(NOTIFY_PERMISSION_PROMPTED, prompted).apply()

    /**
     * 用户在 App 内填写的高德 Web 服务 Key（未配置时返回空串，绝不返回 null）。
     * 存 SharedPreferences 而非内存单例：闹钟唤醒时进程可能是全新的，必须能持久化读到。
     */
    fun getAmapKey(ctx: Context): String =
        sp(ctx).getString(AMAP_WEB_KEY, "") ?: ""

    /** 保存 Key；会自动去掉首尾空白，传空串即清空（下次走 mock 模拟数据）。 */
    fun setAmapKey(ctx: Context, key: String) =
        sp(ctx).edit().putString(AMAP_WEB_KEY, key.trim()).apply()

    /**
     * 高德 **Android 平台** Key（地图 SDK 用），未配置返回空串。
     *
     * 与 [getAmapKey] 是两个不同服务平台的 Key，不能混用：
     * - [getAmapKey] 是「Web 服务」Key，走 HTTP 接口（POI 搜索 / 逆地理 / 路线规划）；
     * - 本方法是「Android 平台」Key，绑定 Package name + SHA1，只给 MapView 渲染地图用。
     */
    fun getAmapAndroidKey(ctx: Context): String =
        sp(ctx).getString(AMAP_ANDROID_KEY, "") ?: ""

    fun setAmapAndroidKey(ctx: Context, key: String) =
        sp(ctx).edit().putString(AMAP_ANDROID_KEY, key.trim()).apply()

    /**
     * 是否已同意高德隐私政策。
     *
     * 默认 false：高德 SDK 要求「先声明同意、再初始化」，未同意时绝不允许构造 MapView
     * （否则地图不显示甚至直接崩）。未同意不影响 POI 搜索 / 路线规划 / 通知等其余功能。
     */
    fun isPrivacyAgreed(ctx: Context): Boolean =
        sp(ctx).getBoolean(PRIVACY_AGREED, false)

    fun setPrivacyAgreed(ctx: Context, agreed: Boolean) =
        sp(ctx).edit().putBoolean(PRIVACY_AGREED, agreed).apply()

    /** 是否已经弹过一次隐私对话框：用户拒绝后不再每次启动都打扰（可在选点页重新同意）。 */
    fun isPrivacyPrompted(ctx: Context): Boolean =
        sp(ctx).getBoolean(PRIVACY_PROMPTED, false)

    fun setPrivacyPrompted(ctx: Context, prompted: Boolean) =
        sp(ctx).edit().putBoolean(PRIVACY_PROMPTED, prompted).apply()

    /**
     * 记下这次闹钟的三个时刻：设定（应响）/ 闹钟真正被叫醒 / 通知真正发出。
     *
     * 用一次 `edit()...apply()` 写完四个键：分成四次 put 会留下中间态，主页 onResume
     * 正好撞上时会读到「设定时刻有、通知时刻还是 0」的半截记录 —— 那行字一闪而过，
     * 看到的人会以为真有一条时间对不上的记录。
     *
     * @param intendedAt 设定时刻（闹钟里带的 `EXTRA_SCHEDULED_AT`）
     * @param wokeAt 闹钟真正被叫醒的时刻（onReceive 里取的 currentTimeMillis）
     * @param notifiedAt 通知真正发出去的时刻（notifyDirection / cancelDirection 返回之后）
     */
    fun setLastFireRecord(
        ctx: Context,
        direction: Int,
        intendedAt: Long,
        wokeAt: Long,
        notifiedAt: Long
    ) = sp(ctx).edit()
        .putInt(LAST_FIRE_DIR, direction)
        .putLong(LAST_INTENDED_AT, intendedAt)
        .putLong(LAST_WOKE_AT, wokeAt)
        .putLong(LAST_NOTIFIED_AT, notifiedAt)
        .apply()

    /**
     * 读上一次闹钟的三个时刻；任一项缺失（<= 0）就返回 null，主页那一行整个不显示。
     *
     * 老版本升级上来没有这些键，读到 0 → null，主页退回原样，不会显示
     * 「设定 08:00 · 闹钟 08:00 · 通知 08:00」这种一眼就知道是假的三段式。
     */
    fun getLastFireRecord(ctx: Context): LastFireRecord? {
        val p = sp(ctx)
        val direction = p.getInt(LAST_FIRE_DIR, 0)
        val intendedAt = p.getLong(LAST_INTENDED_AT, 0L)
        val wokeAt = p.getLong(LAST_WOKE_AT, 0L)
        val notifiedAt = p.getLong(LAST_NOTIFIED_AT, 0L)
        if (intendedAt <= 0L || wokeAt <= 0L || notifiedAt <= 0L) return null
        return LastFireRecord(direction, intendedAt, wokeAt, notifiedAt)
    }
}
