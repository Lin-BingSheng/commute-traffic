package com.example.commutetraffic.util

import android.content.Context
import android.util.Log
import com.amap.api.location.AMapLocationClient
import com.amap.api.maps.MapsInitializer

/**
 * 高德 SDK 的「隐私合规 + Key」唯一入口。
 *
 * ### 为什么必须集中在一处
 * 高德的硬性要求是：**先调用隐私接口，再初始化**（MapView / AMapLocationClient），
 * 顺序错了地图不显示、甚至直接崩。这个顺序很容易在多个 Activity 里各写一遍然后写歪，
 * 所以只保留这一个地方调用 [MapsInitializer] / [AMapLocationClient] 的静态方法。
 *
 * ### 调用时机（不要放到 Application.onCreate）
 * 见 [ensurePrivacy]：只在实际要显示地图 / 定位之前（[com.example.commutetraffic.MapPickerActivity]
 * 创建 MapView 之前）调用。App 启动时无条件初始化 SDK，等于用户还没同意就把 SDK 拉起来了，
 * 正是高德隐私合规不允许的做法。
 *
 * ### 版本说明
 * 本项目只依赖 `com.amap.api:3dmap:10.0.600`，它的 jar 内已经带了完整的定位 SDK
 * （`com.amap.api.location.*`，见 app/build.gradle.kts 的依赖注释：再单独引 `:location` 会撞类）。
 * 这两个 SDK 的隐私接口都是 `updatePrivacyShow(Context, boolean, boolean)` +
 * `updatePrivacyAgree(Context, boolean)`；**没有** `AMapPrivacyAgreeStatus` 这个枚举
 * （已用 class 解析脚本核对过 jar，不是凭记忆写的）。
 */
object AmapSdk {

    private const val TAG = "AmapSdk"

    /** 地图 SDK 用的 Android 平台 Key（未配置为空串）。 */
    fun androidKey(ctx: Context): String = Prefs.getAmapAndroidKey(ctx).trim()

    fun isPrivacyAgreed(ctx: Context): Boolean = Prefs.isPrivacyAgreed(ctx)

    /**
     * 用户点了「同意」：落盘 + 立刻把同意状态同步给 SDK。
     * 之后同一进程内再创建 MapView 就不必重复声明（但 [ensurePrivacy] 是幂等的，重复调用无害）。
     */
    fun agreePrivacy(ctx: Context) {
        Prefs.setPrivacyAgreed(ctx, true)
        ensurePrivacy(ctx)
    }

    /**
     * 把「已收集、已同意」两个事实告诉两个 SDK。**必须在创建 MapView / 定位客户端之前调用**。
     *
     * 幂等：高德允许重复调用。异常单独吞掉并记日志 —— 某一版 SDK 改了签名时，
     * 这里失败最多是地图不显示，不能让整个页面崩掉。
     */
    fun ensurePrivacy(ctx: Context) {
        try {
            MapsInitializer.updatePrivacyShow(ctx, true, true)
            MapsInitializer.updatePrivacyAgree(ctx, true)
        } catch (e: Throwable) {
            Log.w(TAG, "地图隐私接口调用失败", e)
        }
        try {
            AMapLocationClient.updatePrivacyShow(ctx, true, true)
            AMapLocationClient.updatePrivacyAgree(ctx, true)
        } catch (e: Throwable) {
            Log.w(TAG, "定位隐私接口调用失败", e)
        }
    }

    /**
     * 给两个 SDK 设置 Android 平台 Key。**必须早于 MapView 创建**（[MapsInitializer.setApiKey] 是静态的，
     * 只需设置一次；重复设置也无害）。Key 一律从 [Prefs] 读，绝不写死。
     *
     * @return false 表示 Key 未配置 —— 调用方应展示提示而不是继续创建地图（否则是白屏/黑屏）。
     */
    fun applyApiKey(ctx: Context): Boolean {
        val key = androidKey(ctx)
        if (key.isEmpty()) return false
        try {
            MapsInitializer.setApiKey(key)
            AMapLocationClient.setApiKey(key)
            return true
        } catch (e: Throwable) {
            Log.w(TAG, "设置地图 Key 失败", e)
            return false
        }
    }
}
