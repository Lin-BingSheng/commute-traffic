package com.example.commutetraffic

import android.os.Bundle
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

/**
 * 关于页：可滚动隐私说明（复用 privacy_message）+ 随缘打赏入口 + 版本号（BuildConfig.VERSION_NAME，勿硬编码）。
 * 打赏图是可选资源：放入 res/drawable/sponsor_qr 后自动显示，没有则只显示文案。
 */
class AboutActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_about)

        findViewById<View>(R.id.btnBack).setOnClickListener { finish() }

        // privacy_message 复用现有字符串（含换行 \n\n），可滚动 TextView 展示
        findViewById<TextView>(R.id.tvAboutContent).text = getString(R.string.privacy_message)
        // 打赏图可选：放进去才显示，没有就读不到资源、保持隐藏
        val qr = findViewById<ImageView>(R.id.ivSponsorQr)
        val qrId = resources.getIdentifier("sponsor_qr", "drawable", packageName)
        if (qrId != 0) {
            qr.setImageResource(qrId)
            qr.visibility = View.VISIBLE
        }
        // 版本号取编译期注入的 BuildConfig.VERSION_NAME，绝不硬编码
        findViewById<TextView>(R.id.tvAboutVersion).text = BuildConfig.VERSION_NAME
    }
}
