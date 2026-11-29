package com.israk.ftptv.ui

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.israk.ftptv.FtpTvApp

/**
 * TV opens straight into live TV (like switching a TV on); phones get the channel grid first.
 * If the app crashed last time, the report is shown first (with Share), and on a phone whose home screen
 * crashed it goes straight to the player instead.
 */
class LauncherActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val crash = runCatching { FtpTvApp.crashFile(this).takeIf { it.exists() }?.readText() }.getOrNull()
        if (crash.isNullOrBlank()) { go(crash = null); return }
        showReport(crash)
    }

    private fun go(crash: String?) {
        val isTv = FtpTvApp.isTv(this)
        val homeBroke = crash?.contains("PhoneHomeActivity") == true
        val target = if (isTv || homeBroke) PlayerActivity::class.java else PhoneHomeActivity::class.java
        startActivity(Intent(this, target))
        overridePendingTransition(0, 0)
        finish()
    }

    private fun showReport(text: String) {
        val d = resources.displayMetrics.density
        fun px(v: Int) = (v * d).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xFF0B0B10.toInt())
            setPadding(px(24), px(24), px(24), px(16))
        }
        root.addView(TextView(this).apply {
            this.text = "FTP TV closed unexpectedly last time"
            textSize = 22f; setTextColor(Color.WHITE)
        })
        root.addView(TextView(this).apply {
            this.text = "Please tap Share and send this to Israk (or take a screenshot), so it can be fixed."
            textSize = 15f; setTextColor(0xFF9A9AA8.toInt()); setPadding(0, px(8), 0, px(12))
        })
        val scroll = ScrollView(this)
        scroll.addView(TextView(this).apply {
            this.text = text; textSize = 12f; setTextColor(0xFFDDDDDD.toInt()); setTextIsSelectable(true)
            typeface = android.graphics.Typeface.MONOSPACE
        })
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.END }
        buttons.addView(Button(this).apply {
            this.text = "Share"
            setOnClickListener {
                startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), "Send crash report"))
            }
        })
        buttons.addView(Button(this).apply {
            this.text = "Continue"
            setOnClickListener { FtpTvApp.crashFile(this@LauncherActivity).delete(); go(text) }
            requestFocus()
        })
        root.addView(buttons)
        setContentView(root)
    }
}
