package pl.jardol.e2stream

import android.app.Activity
import android.graphics.Color
import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView

internal class UpdateProgress(private val activity: Activity) {
    private val root = activity.findViewById<FrameLayout>(android.R.id.content)
    private val label = TextView(activity).apply {
        tag = "update-progress"
        text = activity.getString(R.string.update_downloading_unknown)
        textSize = 17f
        setTextColor(Color.WHITE)
        setBackgroundResource(R.drawable.overlay_bg)
        val padding = (14 * resources.displayMetrics.density).toInt()
        setPadding(padding, padding, padding, padding)
    }

    init {
        root.addView(label, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            bottomMargin = (32 * activity.resources.displayMetrics.density).toInt()
        })
    }

    fun update(percent: Int?) {
        if (label.parent == null) return
        label.text = if (percent == null) activity.getString(R.string.update_downloading_unknown)
            else activity.getString(R.string.update_downloading, percent.coerceIn(0, 100))
    }

    fun close() {
        root.removeView(label)
    }
}
