package com.bydassistantng.wake

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.bydassistantng.R
import com.bydassistantng.util.AppLanguage
import com.bydassistantng.util.AppLogger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** What the wake word is doing right now, for the settings page and anything else that wants to show it. */
data class WakeStatus(
    val state: WakeState = WakeState.OFF,
    val reason: PauseReason? = null,
    val phrases: List<String> = emptyList(),
    val counters: WakeCounters = WakeCounters(),
)

/** A process-wide place the controller publishes to (it lives in the accessibility service, the screens in the activity). */
object WakeStatusBus {
    private val _status = MutableStateFlow(WakeStatus())
    val status: StateFlow<WakeStatus> = _status

    fun publish(status: WakeStatus) {
        _status.value = status
    }
}

/**
 * The on-screen sign that the microphone is open for the wake word: a small, dim pill in the top corner with a
 * microphone and the word, there exactly while the wake word is listening and gone the moment it is not.
 *
 * Like the status banner it is an accessibility overlay (no "display over other apps" permission) that can be neither
 * touched nor focused, so it never gets in the way of the screen underneath. It sits at the end corner; the banner is
 * in the middle and is only up while the wake word is paused, so the two are never on screen together.
 */
class WakeIndicator(private val context: Context) {
    private val handler = Handler(Looper.getMainLooper())
    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private var pill: LinearLayout? = null
    private var label: TextView? = null
    private var shownText: String? = null

    fun show(text: String) {
        handler.post { showNow(text) }
    }

    fun hide() {
        handler.post { hideNow() }
    }

    private fun showNow(text: String) {
        if (pill != null && shownText == text) return
        if (pill == null) {
            val view = build()
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.TOP or Gravity.END
                x = dp(18)
                y = dp(66) // level with the status banner, just under the head unit's status bar
            }
            try {
                windowManager.addView(view, params)
                pill = view
            } catch (t: Throwable) {
                AppLogger.logError("WakeWord", "Could not show the wake-word sign", t)
                label = null
                return
            }
        }
        pill?.layoutDirection = TextUtils.getLayoutDirectionFromLocale(AppLanguage.locale(context))
        label?.text = text
        shownText = text
    }

    private fun hideNow() {
        val view = pill ?: return
        runCatching { windowManager.removeView(view) }
        pill = null
        label = null
        shownText = null
    }

    private fun build(): LinearLayout {
        val accent = Color.parseColor("#4FD1FF")
        val icon = ImageView(context).apply {
            layoutParams = LinearLayout.LayoutParams(dp(18), dp(18)).apply { marginEnd = dp(8) }
            setImageResource(R.drawable.ic_banner_mic)
            imageTintList = ColorStateList.valueOf(accent)
        }
        val text = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(Color.parseColor("#D9E6F2"))
            maxLines = 1
        }
        label = text
        return LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(6), dp(14), dp(6))
            background = GradientDrawable().apply {
                cornerRadius = dp(20).toFloat()
                setColor(Color.parseColor("#B00A1A2F"))
                setStroke(dp(1), (accent and 0x00FFFFFF) or (0x66 shl 24))
            }
            alpha = 0.85f
            addView(icon)
            addView(text)
        }
    }

    private fun dp(value: Int): Int = (value * context.resources.displayMetrics.density).toInt()
}
