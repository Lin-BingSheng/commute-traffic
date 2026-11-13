package com.example.commutetraffic

import android.os.Bundle
import android.view.View
import android.widget.Button
import androidx.appcompat.app.AppCompatActivity
import com.example.commutetraffic.util.RemindModeUi

/**
 * 提醒日子页：复用 dialog_remind_mode.xml 的控件，保存写 Prefs（仅持久化，不 reschedule）。
 * 提醒日模式只决定「今天响不响」，不改闹钟触发时刻，故保存时不调 reschedule。
 */
class ReminderDayActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_reminder_day)

        findViewById<View>(R.id.btnBack).setOnClickListener { finish() }

        // dialog_remind_mode 通过 <include> 进入本页，其控件 id 直接可在本页 findViewById 取到
        val root = findViewById<View>(R.id.remindModeInclude)
        val handles = RemindModeUi.findHandles(root)
        RemindModeUi.bind(this, handles)

        findViewById<Button>(R.id.btnSave).setOnClickListener {
            RemindModeUi.save(this, handles)
            finish()
        }
    }
}
