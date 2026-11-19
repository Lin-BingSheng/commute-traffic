package com.example.commutetraffic.util

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.view.View
import android.widget.EditText
import android.widget.TextView
import android.widget.TimePicker
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.example.commutetraffic.R
import java.security.MessageDigest

/**
 * 设置相关弹窗。两种 Key 各自一个填写弹窗，共用一个教程弹窗。
 * 填写弹窗只管填 Key：当前值由设置页摘要统一显示，包名 / 签名 / 官网只在教程里出现。
 */
object SettingsDialogs {

    /** Web服务 Key（搜索地点、规划路线）。只有输入框、如何申请入口、取消 / 保存。 */
    fun showAmapKeyDialog(activity: AppCompatActivity, onSaved: (() -> Unit)? = null) {
        val view = activity.layoutInflater.inflate(R.layout.dialog_amap_key, null)
        val etKey = view.findViewById<EditText>(R.id.etKey)
        view.findViewById<View>(R.id.tvAmapKeyGuide).setOnClickListener {
            showKeyGuideDialog(activity)
        }

        AlertDialog.Builder(activity)
            .setTitle(R.string.amap_key_title)
            .setView(view)
            .setPositiveButton(R.string.btn_save) { _, _ ->
                val typed = etKey.text.toString().trim()
                if (typed.isEmpty()) {
                    Toast.makeText(activity, R.string.key_unchanged, Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                Prefs.setAmapKey(activity, typed)
                Toast.makeText(
                    activity,
                    activity.getString(R.string.key_saved, TrafficUtils.maskKey(typed)),
                    Toast.LENGTH_LONG
                ).show()
                onSaved?.invoke()
            }
            .setNegativeButton(R.string.btn_cancel, null)
            .show()
    }

    /** Android平台 Key（地图显示、定位、地图选点）。结构与上面一致，服务平台不同所以分开。 */
    fun showMapKeyDialog(activity: AppCompatActivity, onSaved: (() -> Unit)? = null) {
        val view = activity.layoutInflater.inflate(R.layout.dialog_map_key, null)
        val etKey = view.findViewById<EditText>(R.id.etMapKey)
        view.findViewById<View>(R.id.tvMapKeyGuide).setOnClickListener {
            showKeyGuideDialog(activity)
        }

        AlertDialog.Builder(activity)
            .setTitle(R.string.map_key_title)
            .setView(view)
            .setPositiveButton(R.string.btn_save) { _, _ ->
                val typed = etKey.text.toString().trim()
                if (typed.isEmpty()) {
                    Toast.makeText(activity, R.string.key_unchanged, Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                Prefs.setAmapAndroidKey(activity, typed)
                Toast.makeText(
                    activity,
                    activity.getString(R.string.key_saved, TrafficUtils.maskKey(typed)),
                    Toast.LENGTH_LONG
                ).show()
                onSaved?.invoke()
            }
            .setNegativeButton(R.string.btn_cancel, null)
            .show()
    }

    /**
     * 申请 Key 教程：5 步，第 4 步用两个栏位显示并复制当前 APK 的包名与签名 SHA1。
     * 只讲步骤，不代申请——高德 Key 必须在用户自己的账号下实名申请。
     */
    fun showKeyGuideDialog(activity: AppCompatActivity) {
        val view = activity.layoutInflater.inflate(R.layout.dialog_key_guide, null)
        val sha1 = signatureSha1(activity)
        val packageName = activity.packageName

        view.findViewById<TextView>(R.id.tvPackage).text = packageName
        view.findViewById<TextView>(R.id.tvSha1).text = sha1

        val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        view.findViewById<View>(R.id.btnCopyPackage).setOnClickListener {
            cm.setPrimaryClip(ClipData.newPlainText("package", packageName))
            Toast.makeText(activity, R.string.key_guide_copied, Toast.LENGTH_SHORT).show()
        }
        view.findViewById<View>(R.id.btnCopySha1).setOnClickListener {
            // 读不到签名时，不能把「读取签名失败」这句话当成 SHA1 复制出去
            if (sha1 == activity.getString(R.string.key_guide_sha1_unavailable)) {
                Toast.makeText(activity, R.string.key_guide_sha1_unavailable, Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            cm.setPrimaryClip(ClipData.newPlainText("sha1", sha1))
            Toast.makeText(activity, R.string.key_guide_sha1_copied, Toast.LENGTH_SHORT).show()
        }

        view.findViewById<View>(R.id.btnOpenSite).setOnClickListener {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://lbs.amap.com"))
            // 没装浏览器时 resolveActivity 为空，直接 startActivity 会崩
            if (intent.resolveActivity(activity.packageManager) != null) {
                activity.startActivity(intent)
            } else {
                Toast.makeText(activity, R.string.key_guide_no_browser, Toast.LENGTH_LONG).show()
            }
        }

        AlertDialog.Builder(activity)
            .setTitle(R.string.key_guide_title)
            .setView(view)
            .setPositiveButton(R.string.key_guide_done, null)
            .show()
    }

    /**
     * 读取当前 APK 签名证书的 SHA1，格式与 keytool 一致（冒号分隔大写十六进制）。
     * 读的是这个 APK 自己的签名，调试版 / 发布版各自显示各自的值。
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

    /** 时间选择器；[cb] 在用户确认后回调选中的小时 / 分钟。 */
    fun pickTime(activity: AppCompatActivity, h: Int, m: Int, cb: (Int, Int) -> Unit) {
        val dialog = android.app.TimePickerDialog(
            activity,
            { _: TimePicker, hh, mm -> cb(hh, mm) },
            h, m, true
        )
        dialog.show()
    }
}
