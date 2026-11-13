package com.example.commutetraffic

import android.os.Bundle
import android.view.View
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

/**
 * 关于页：可滚动隐私说明（复用 privacy_message）+ 版本号（BuildConfig.VERSION_NAME，勿硬编码）。
 */
class AboutActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_about)

        findViewById<View>(R.id.btnBack).setOnClickListener { finish() }

        // privacy_message 复用现有字符串（含换行 \n\n），可滚动 TextView 展示
        findViewById<TextView>(R.id.tvAboutContent).text = getString(R.string.privacy_message)
        // 版本号取编译期注入的 BuildConfig.VERSION_NAME，绝不硬编码
        findViewById<TextView>(R.id.tvAboutVersion).text = BuildConfig.VERSION_NAME
    }
}
