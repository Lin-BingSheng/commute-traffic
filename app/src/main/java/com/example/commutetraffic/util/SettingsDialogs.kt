package com.example.commutetraffic.util

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.view.View
import android.widget.EditText
import android.widget.TextView
import android.widget.TimePicker
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.example.commutetraffic.R
import com.example.commutetraffic.net.AmapClient
import java.security.MessageDigest

/**
 * 设置相关的弹窗与选择器，从 MainActivity 迁出，供主页 Key 状态条与设置页共用。
 * 保留原逻辑与布局引用（dialog_amap_key.xml / dialog_map_key.xml）。
 */
object SettingsDialogs {

    /**
     * 高德 Web 服务 Key 填写弹窗。
     * - 显示生效值（[AmapClient.resolveKey]：App 内优先，否则编译期注入）；
     * - 输入框留空保存 = 不改动；「清空」只清 App 内那份（可能回退到编译期注入或模拟数据）。
     * [onSaved] 在保存/清空后回调，用于刷新调用方（主页状态条 / 设置页摘要）。
     */
    fun showAmapKeyDialog(activity: AppCompatActivity, onSaved: (() -> Unit)? = null) {
        val view = activity.layoutInflater.inflate(R.layout.dialog_amap_key, null)
        val tvCurrent = view.findViewById<TextView>(R.id.tvCurrentKey)
        val etKey = view.findViewById<EditText>(R.id.etKey)

        val appKey = Prefs.getAmapKey(activity)
        val effectiveKey = AmapClient.resolveKey(activity)
        tvCurrent.text = when {
            appKey.isNotBlank() ->
                activity.getString(R.string.amap_key_current, TrafficUtils.maskKey(appKey))
            effectiveKey.isNotBlank() ->
                activity.getString(
                    R.string.amap_key_current_injected,
                    TrafficUtils.maskKey(effectiveKey)
                )
            else -> activity.getString(R.string.amap_key_current_none)
        }

        AlertDialog.Builder(activity)
            .setTitle(R.string.amap_key_title)
            .setView(view)
            .setPositiveButton(R.string.amap_key_save) { _, _ ->
                val typed = etKey.text.toString().trim()
                if (typed.isEmpty()) {
                    Toast.makeText(activity, R.string.amap_key_unchanged, Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                Prefs.setAmapKey(activity, typed)
                Toast.makeText(
                    activity,
                    activity.getString(R.string.amap_key_saved, TrafficUtils.maskKey(typed)),
                    Toast.LENGTH_LONG
                ).show()
                onSaved?.invoke()
            }
            .setNeutralButton(R.string.amap_key_clear) { _, _ ->
                Prefs.setAmapKey(activity, "")
                // 清空后仍然生效的 Key 可能来自编译期注入，此时不能说「已改为模拟数据」
                val remaining = AmapClient.resolveKey(activity)
                val msg = if (remaining.isNotBlank())
                    activity.getString(
                        R.string.amap_key_cleared_fallback,
                        TrafficUtils.maskKey(remaining)
                    )
                else
                    activity.getString(R.string.amap_key_cleared)
                Toast.makeText(activity, msg, Toast.LENGTH_LONG).show()
                onSaved?.invoke()
            }
            .setNegativeButton(R.string.btn_cancel, null)
            .show()
    }

    /**
     * 地图 Key（Android 平台）填写弹窗。与 Web 服务 Key 分开（服务平台不同），
     * 没有编译期注入兜底，掩码只显示 App 内这份。
     */
    fun showMapKeyDialog(activity: AppCompatActivity, onSaved: (() -> Unit)? = null) {
        val view = activity.layoutInflater.inflate(R.layout.dialog_map_key, null)
        val tvCurrent = view.findViewById<TextView>(R.id.tvMapKeyCurrent)
        val tvHelp = view.findViewById<TextView>(R.id.tvMapKeyHelp)
        val etKey = view.findViewById<EditText>(R.id.etMapKey)

        // 把真实包名填进说明：绑定 Key 时必须原样抄到高德控制台
        tvHelp.text = activity.getString(R.string.map_key_help, activity.packageName)

        val current = Prefs.getAmapAndroidKey(activity)
        tvCurrent.text = if (current.isNotBlank())
            activity.getString(R.string.map_key_current, TrafficUtils.maskKey(current))
        else
            activity.getString(R.string.map_key_current_none)

        AlertDialog.Builder(activity)
            .setTitle(R.string.map_key_title)
            .setView(view)
            .setPositiveButton(R.string.map_key_save) { _, _ ->
                val typed = etKey.text.toString().trim()
                if (typed.isEmpty()) {
                    Toast.makeText(activity, R.string.map_key_unchanged, Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                Prefs.setAmapAndroidKey(activity, typed)
                Toast.makeText(
                    activity,
                    activity.getString(R.string.map_key_saved, TrafficUtils.maskKey(typed)),
                    Toast.LENGTH_LONG
                ).show()
                onSaved?.invoke()
            }
            .setNeutralButton(R.string.map_key_clear) { _, _ ->
                Prefs.setAmapAndroidKey(activity, "")
                Toast.makeText(activity, R.string.map_key_cleared, Toast.LENGTH_LONG).show()
                onSaved?.invoke()
            }
            .setNegativeButton(R.string.btn_cancel, null)
            .show()
    }

    /**
     * 「如何申请 Key」引导弹窗：三步拿 Key、一键复制包名和当前 APK 的签名 SHA1。
     * 只讲步骤，不代申请——高德 Key 必须在用户自己的账号下实名申请并填写。
     */
    fun showKeyGuideDialog(activity: AppCompatActivity) {
        val view = activity.layoutInflater.inflate(R.layout.dialog_key_guide, null)
        val tvSteps = view.findViewById<TextView>(R.id.tvKeyGuideSteps)
        tvSteps.text = activity.getString(R.string.key_guide_steps, activity.packageName)

        val sha1 = signatureSha1(activity)
        view.findViewById<TextView>(R.id.tvSignInfo).text =
            activity.getString(R.string.key_guide_sign_info, activity.packageName, sha1)

        val dialog = AlertDialog.Builder(activity)
            .setTitle(R.string.key_guide_title)
            .setView(view)
            .setPositiveButton(R.string.key_guide_done, null)
            .create()

        val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        view.findViewById<View>(R.id.btnCopyPackage).setOnClickListener {
            cm.setPrimaryClip(ClipData.newPlainText("package", activity.packageName))
            Toast.makeText(activity, R.string.key_guide_copied, Toast.LENGTH_SHORT).show()
        }
        view.findViewById<View>(R.id.btnCopySha1).setOnClickListener {
            cm.setPrimaryClip(ClipData.newPlainText("sha1", sha1))
            Toast.makeText(activity, R.string.key_guide_sha1_copied, Toast.LENGTH_SHORT).show()
        }

        dialog.show()
    }

    /**
     * 读取当前 APK 签名证书的 SHA1，格式与 keytool 输出一致（冒号分隔大写十六进制）。
     * 读的是这个 APK 自己的签名，调试版/发布版各自显示各自的值，不用手抄。
     */
    @Suppress("DEPRECATION")
    private fun signatureSha1(activity: AppCompatActivity): String = try {
        val sig = activity.packageManager
            .getPackageInfo(activity.packageName, PackageManager.GET_SIGNATURES)
            .signatures?.firstOrNull()
        if (sig == null) activity.getString(R.string.key_guide_sha1_unavailable)
        else MessageDigest.getInstance("SHA-1").digest(sig.toByteArray())
            .joinToString(":") { "%02X".format(it.toInt() and 0xFF) }
    } catch (e: Exception) {
        activity.getString(R.string.key_guide_sha1_unavailable)
    }

    /** 时间选择器；[cb] 在用户确认后回调选中的小时/分钟。 */
    fun pickTime(activity: AppCompatActivity, h: Int, m: Int, cb: (Int, Int) -> Unit) {
        val dialog = android.app.TimePickerDialog(
            activity,
            { _: TimePicker, hh, mm -> cb(hh, mm) },
            h, m, true
        )
        dialog.show()
    }
}
