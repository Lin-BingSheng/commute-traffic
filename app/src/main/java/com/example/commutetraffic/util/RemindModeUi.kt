package com.example.commutetraffic.util

import android.app.Activity
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.example.commutetraffic.R
import com.example.commutetraffic.model.RemindMode
import com.example.commutetraffic.net.HolidayClient
import com.example.commutetraffic.util.HolidayStore
import com.example.commutetraffic.util.Prefs
import com.example.commutetraffic.util.RemindPolicy
import java.time.LocalDate

/**
 * 提醒日编辑逻辑的单点：RadioGroup（三模式）+ 星期多选 + 过期黄字 + 保存。
 * 从 MainActivity.openRemindModeDialog 抽出，供 [com.example.commutetraffic.ReminderDayActivity] 复用，
 * 避免「提醒日」逻辑在多处重复（设计风险 R1）。
 *
 * 保存**只持久化、不 reschedule**：提醒日模式只决定「今天响不响」，不改闹钟触发时刻
 * （触发时刻由 ScheduleUtils 管，只有上班/下班时间改了才需要 reschedule）。
 */
object RemindModeUi {

    /** dialog_remind_mode.xml 里的全部控件句柄。 */
    data class Handles(
        val rgMode: RadioGroup,
        val rbStatutory: RadioButton,
        val rbCustom: RadioButton,
        val rbEvery: RadioButton,
        val weekdaysRow: LinearLayout,
        val tvWeekdaysTitle: TextView,
        val tvExpired: TextView,
        val btnUpdate: Button,
        /** 顺序固定：周一..周日（位序 0..6 对应周一..周日）。 */
        val checkBoxes: Array<CheckBox>
    )

    /** 从（被 <include> 进页面的）根视图里取出全部句柄。 */
    fun findHandles(root: View): Handles = Handles(
        rgMode = root.findViewById(R.id.rgMode),
        rbStatutory = root.findViewById(R.id.rbStatutory),
        rbCustom = root.findViewById(R.id.rbCustom),
        rbEvery = root.findViewById(R.id.rbEvery),
        weekdaysRow = root.findViewById(R.id.weekdaysRow),
        tvWeekdaysTitle = root.findViewById(R.id.tvWeekdaysTitle),
        tvExpired = root.findViewById(R.id.tvExpired),
        btnUpdate = root.findViewById(R.id.btnUpdate),
        checkBoxes = arrayOf(
            root.findViewById(R.id.cbMon),
            root.findViewById(R.id.cbTue),
            root.findViewById(R.id.cbWed),
            root.findViewById(R.id.cbThu),
            root.findViewById(R.id.cbFri),
            root.findViewById(R.id.cbSat),
            root.findViewById(R.id.cbSun)
        )
    )

    /**
     * 回填当前选择与可见性，并绑定交互。
     * 含「放假表过期」黄字提示 + 更新按钮（仅法定工作日模式有意义）。
     */
    fun bind(activity: AppCompatActivity, h: Handles) {
        // 回显当前选择（存的是枚举名字符串，解析失败兜底法定工作日）
        val currentMode = runCatching { RemindMode.valueOf(Prefs.getRemindMode(activity)) }
            .getOrDefault(RemindMode.STATUTORY_WORKDAY)
        when (currentMode) {
            RemindMode.STATUTORY_WORKDAY -> h.rbStatutory.isChecked = true
            RemindMode.CUSTOM_WEEKDAYS -> h.rbCustom.isChecked = true
            RemindMode.EVERY_DAY -> h.rbEvery.isChecked = true
        }

        // 位掩码 → 勾选框：位序 0..6 对应周一..周日（与 RemindPolicy 的 (dayOfWeek.value-1) 一致）
        val mask = Prefs.getWeekdaysMask(activity)
        fun setMaskToCheckboxes(m: Int) {
            h.checkBoxes[0].isChecked = (m and (1 shl 0)) != 0
            h.checkBoxes[1].isChecked = (m and (1 shl 1)) != 0
            h.checkBoxes[2].isChecked = (m and (1 shl 2)) != 0
            h.checkBoxes[3].isChecked = (m and (1 shl 3)) != 0
            h.checkBoxes[4].isChecked = (m and (1 shl 4)) != 0
            h.checkBoxes[5].isChecked = (m and (1 shl 5)) != 0
            h.checkBoxes[6].isChecked = (m and (1 shl 6)) != 0
        }
        setMaskToCheckboxes(mask)

        fun selectedMode(): RemindMode = when (h.rgMode.checkedRadioButtonId) {
            R.id.rbCustom -> RemindMode.CUSTOM_WEEKDAYS
            R.id.rbEvery -> RemindMode.EVERY_DAY
            else -> RemindMode.STATUTORY_WORKDAY
        }

        // 选「自选星期」才显示 7 个勾选框
        fun refreshCustomVisibility() {
            val show = selectedMode() == RemindMode.CUSTOM_WEEKDAYS
            h.weekdaysRow.visibility = if (show) View.VISIBLE else View.GONE
            h.tvWeekdaysTitle.visibility = if (show) View.VISIBLE else View.GONE
        }

        // 放假表过期黄字提示：仅法定工作日模式有意义（另两种模式不依赖表）
        fun refreshExpiredHint() {
            val table = HolidayStore.load(activity)
            val expired = selectedMode() == RemindMode.STATUTORY_WORKDAY &&
                RemindPolicy.shouldRemind(
                    LocalDate.now(),
                    RemindMode.STATUTORY_WORKDAY,
                    Prefs.getWeekdaysMask(activity),
                    table
                ).second
            if (expired) {
                val missingYear = if (table != null)
                    LocalDate.parse(table.coveredThrough).year + 1 else LocalDate.now().year
                h.tvExpired.text = activity.getString(R.string.remind_expired_hint, missingYear)
                h.tvExpired.visibility = View.VISIBLE
                h.btnUpdate.visibility = View.VISIBLE
                // 记一笔「已经提示过用户放假表过期」，供其它入口判断是否还要重复提示。
                Prefs.setHolidayExpiredShown(activity, true)
            } else {
                h.tvExpired.visibility = View.GONE
                h.btnUpdate.visibility = View.GONE
            }
        }

        refreshCustomVisibility()
        refreshExpiredHint()
        h.rgMode.setOnCheckedChangeListener { _, _ ->
            refreshCustomVisibility()
            refreshExpiredHint()
        }

        // 更新按钮：手动触发一次联网校验（force=true，不受"本月已校验过"阻挡）。在子线程跑，
        // 完成后回主线程按 checkFreshness 的返回值区分真/假成功，再刷新黄字。
        h.btnUpdate.setOnClickListener {
            Toast.makeText(activity, R.string.remind_updating, Toast.LENGTH_SHORT).show()
            Thread {
                val ok = HolidayClient.checkFreshness(activity, force = true)
                activity.runOnUiThread {
                    Toast.makeText(
                        activity,
                        if (ok) R.string.remind_updated else R.string.remind_update_failed,
                        Toast.LENGTH_SHORT
                    ).show()
                    refreshExpiredHint()
                }
            }.start()
        }
    }

    /**
     * 保存：写 Prefs（模式 + 自选星期掩码）。**仅持久化、不 reschedule**。
     * 提醒日模式不改变闹钟触发时刻，与历史 openRemindModeDialog 行为一致。
     */
    fun save(activity: Activity, h: Handles) {
        val mode = when (h.rgMode.checkedRadioButtonId) {
            R.id.rbCustom -> RemindMode.CUSTOM_WEEKDAYS
            R.id.rbEvery -> RemindMode.EVERY_DAY
            else -> RemindMode.STATUTORY_WORKDAY
        }
        Prefs.setRemindMode(activity, mode.name)
        if (mode == RemindMode.CUSTOM_WEEKDAYS) {
            var m = 0
            for (i in 0..6) if (h.checkBoxes[i].isChecked) m = m or (1 shl i)
            Prefs.setWeekdaysMask(activity, m)
        }
        // 仅持久化、不 reschedule（见类注释）
    }
}
