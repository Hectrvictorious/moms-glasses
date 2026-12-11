package com.hectrvictorious.screenhelper

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.roundToInt

/** What this is, in her words, and for Josh during setup, where to turn it on. */
class AboutActivity : Activity() {
    private lateinit var state: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val density = resources.displayMetrics.density
        fun dp(v: Int) = (v * density).roundToInt()
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(48), dp(24), dp(24))
        }
        column.addView(TextView(this).apply {
            text = getString(R.string.about_title)
            textSize = 26f
        })
        column.addView(TextView(this).apply {
            text = getString(R.string.about_body)
            textSize = 19f
            setPadding(0, dp(16), 0, dp(16))
        })
        state = TextView(this).apply {
            textSize = 15f
            setPadding(0, dp(8), 0, dp(16))
        }
        column.addView(state)
        column.addView(Button(this).apply {
            text = getString(R.string.open_accessibility)
            setOnClickListener { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        })
        column.addView(Button(this).apply {
            text = getString(R.string.open_app_info)
            gravity = Gravity.CENTER
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            }
        })
        setContentView(ScrollView(this).apply { addView(column) })
    }

    override fun onResume() {
        super.onResume()
        state.text = getString(if (ScreenHelper.running != null) R.string.about_on else R.string.about_off)
    }
}
