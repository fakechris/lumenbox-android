package com.lumenopen.lumenbox.app.health

import android.app.Activity
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.doOnPreDraw
import com.lumenopen.lumenbox.app.R

/** No session, intent processing, or Compose dependency on the recovery path. */
internal fun Activity.showRecovery(): Boolean {
    val health = (application as? HealthApplication)?.health ?: return false
    if (!runCatching { health.begin() }.getOrDefault(false)) {
        window.decorView.doOnPreDraw { view ->
            view.post { if (!isDestroyed && !isFinishing) health.drawn() }
        }
        return false
    }
    val panel = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        val inset = (24 * resources.displayMetrics.density).toInt()
        setPadding(inset, inset, inset, inset)
        addView(TextView(context).apply {
            textSize = 22f
            setText(R.string.health_safe_title)
        })
        addView(TextView(context).apply {
            textSize = 16f
            setPadding(0, inset / 2, 0, inset)
            setText(R.string.health_safe_detail)
        })
        addView(Button(context).apply {
            setText(R.string.health_retry)
            setOnClickListener {
                isEnabled = false
                health.retry()
                recreate()
            }
        })
    }
    setContentView(ScrollView(this).apply {
        isFillViewport = true
        val background = android.util.TypedValue()
        if (theme.resolveAttribute(android.R.attr.colorBackground, background, true)) {
            setBackgroundColor(background.data)
        }
        addView(panel)
    })
    return true
}
