package app.lockmein

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Shown on the home screen right after the filter closed an app: "closed for 30 s", and whether the screen was saved for review.
 * "Wrong?" is on the warning ([FilterOverlay]) and, for a close he had no time to answer, here too (his ask, 2026-12-16): it saves
 * the closed screen for the 19:30 review and changes nothing else (the app stays closed for its 30 s). Goes away on its own
 * after [SHOW_MS].
 */
class BlockCard(private val context: Context) {
    private val windowManager = context.getSystemService(WindowManager::class.java)
    private var view: View? = null

    val isShowing: Boolean get() = view != null

    /** [onWrong] saves the block for review and calls back with the word to show ("Saved" or "Not saved"), on any thread. */
    fun show(appLabel: String, note: String, onWrong: ((done: (String) -> Unit) -> Unit)? = null) {
        dismiss()
        val density = context.resources.displayMetrics.density
        val dp = { v: Int -> (v * density).toInt() }

        val title = TextView(context).apply {
            text = "$appLabel closed for 30 s"
            setTextColor(Color.WHITE)
            textSize = 14f
            setTypeface(null, Typeface.BOLD)
        }
        val body = TextView(context).apply {
            text = note
            setTextColor(Color.parseColor("#CAC4D0"))
            textSize = 12f
        }
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(12))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#1C1B1F"))
                setStroke(dp(1), Color.parseColor("#49454F"))
                cornerRadius = density * 12f
            }
            addView(title); addView(body)
            if (onWrong != null) {
                val wrong = TextView(context).apply {
                    text = "Wrong? Save it for review"
                    setTextColor(Color.WHITE)
                    textSize = 14f
                    setTypeface(null, Typeface.BOLD)
                    setPadding(dp(14), dp(10), dp(14), dp(10))
                    background = GradientDrawable().apply {
                        setStroke(dp(1), Color.parseColor("#938F99"))
                        cornerRadius = density * 20f
                    }
                    layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) }
                    contentDescription = "Wrong? Save this block for review"
                }
                wrong.setOnClickListener {
                    wrong.isClickable = false
                    wrong.text = "Saving…"
                    // Keep the card up long enough to show the answer.
                    view?.removeCallbacks(autoDismiss)
                    onWrong { word ->
                        wrong.post {
                            wrong.text = word
                            wrong.background = null
                            wrong.setTextColor(Color.parseColor("#CAC4D0"))
                            view?.postDelayed(autoDismiss, 2_500)
                        }
                    }
                }
                addView(wrong)
            }
        }

        val params = WindowManager.LayoutParams().apply {
            type = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
            format = PixelFormat.TRANSLUCENT
            flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
            gravity = Gravity.BOTTOM or Gravity.FILL_HORIZONTAL
            width = WindowManager.LayoutParams.MATCH_PARENT
            height = WindowManager.LayoutParams.WRAP_CONTENT
            y = dp(96)
        }
        val frame = android.widget.FrameLayout(context).apply { setPadding(dp(16), 0, dp(16), 0); addView(root) }
        runCatching {
            windowManager.addView(frame, params)
            view = frame
            frame.postDelayed(autoDismiss, SHOW_MS)
        }
    }

    private val autoDismiss = Runnable { dismiss() }

    /** Emulator tests: taps "Wrong?" as a finger would. False when the card has none. */
    @androidx.annotation.VisibleForTesting
    fun tapWrongForTesting(): Boolean {
        fun find(v: View?): View? = when {
            v == null -> null
            v.contentDescription == "Wrong? Save this block for review" -> v
            v is android.view.ViewGroup -> (0 until v.childCount).firstNotNullOfOrNull { find(v.getChildAt(it)) }
            else -> null
        }
        return find(view)?.performClick() ?: false
    }

    fun dismiss() {
        val current = view ?: return
        current.removeCallbacks(autoDismiss)
        runCatching { windowManager.removeView(current) }
        view = null
    }

    companion object {
        /** Long enough to read it and tap "Wrong?". */
        const val SHOW_MS = 10_000L
    }
}
