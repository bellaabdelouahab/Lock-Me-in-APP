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
 * Calm warning banner displayed as a TYPE_ACCESSIBILITY_OVERLAY window.
 * Does NOT block touch input (FLAG_NOT_FOCUSABLE | FLAG_NOT_TOUCH_MODAL),
 * allowing the user to scroll away or switch apps during the 5-second window.
 */
class FilterOverlay(private val context: Context) {
    private val windowManager = context.getSystemService(WindowManager::class.java)
    private var view: View? = null

    val isShowing: Boolean get() = view != null

    /**
     * Shows the warning with a countdown to the second check: leave the content before it reaches 0. [onWrong] backs the
     * "Wrong?" button (spec v3.1 F3, moved here from the card after the close at his request, 2026-11-24): one tap saves the
     * screen for the 19:30 review and answers the word to show. It changes nothing else: the countdown and the close go on.
     */
    fun show(seconds: Int = 5, onWrong: (() -> String)? = null) {
        if (view != null) return
        val density = context.resources.displayMetrics.density
        val dp = { value: Int -> (value * density).toInt() }
        val accent = Color.parseColor("#E06A3B") // Palette.Attention

        // The seconds left, big, in a ring on the left.
        val count = TextView(context).apply {
            text = "$seconds"
            setTextColor(Color.WHITE)
            textSize = 22f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#2B1D18"))
                setStroke(dp(2), accent)
            }
            layoutParams = LinearLayout.LayoutParams(dp(52), dp(52)).apply { rightMargin = dp(14) }
        }

        val textCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.0f)
            addView(TextView(context).apply {
                text = "Screen filter"
                setTextColor(Color.WHITE)
                textSize = 16f
                setTypeface(null, Typeface.BOLD)
            })
            addView(TextView(context).apply {
                text = "Sexual or revealing content. Leave it, or the app closes for 30 s."
                setTextColor(Color.parseColor("#E6E0E9"))
                textSize = 14f
                setPadding(0, dp(4), 0, 0)
            })
        }

        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(76)
            addView(count)
            addView(textCol)
            if (onWrong != null) {
                val wrong = TextView(context).apply {
                    text = "Wrong?"
                    setTextColor(Color.WHITE)
                    textSize = 15f
                    setTypeface(null, Typeface.BOLD)
                    setPadding(dp(16), dp(12), dp(16), dp(12))
                    background = GradientDrawable().apply {
                        setStroke(dp(1), Color.parseColor("#938F99"))
                        cornerRadius = density * 22f
                    }
                    layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { leftMargin = dp(10) }
                    contentDescription = "Wrong? Save this screen for review"
                }
                wrong.setOnClickListener {
                    wrong.isClickable = false
                    wrong.text = onWrong()
                    wrong.background = null
                    wrong.setTextColor(Color.parseColor("#CAC4D0"))
                }
                addView(wrong)
            }
        }

        // A bar along the bottom that empties over the countdown.
        val bar = View(context).apply {
            background = GradientDrawable().apply { setColor(accent); cornerRadius = density * 2f }
            pivotX = 0f
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(4)).apply { topMargin = dp(12) }
        }

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(18), dp(18), dp(14))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#F21C1B1F"))
                setStroke(dp(2), accent)
                cornerRadius = density * 20f
            }
            elevation = density * 8f
            addView(row)
            addView(bar)
        }
        val frame = android.widget.FrameLayout(context).apply {
            setPadding(dp(12), 0, dp(12), 0)
            addView(root, android.widget.FrameLayout.LayoutParams(android.widget.FrameLayout.LayoutParams.MATCH_PARENT, android.widget.FrameLayout.LayoutParams.WRAP_CONTENT))
        }

        // Counts down once a second while the banner is up.
        var left = seconds
        val tick = object : Runnable {
            override fun run() {
                if (view == null || left <= 1) return
                left--
                count.text = "$left"
                count.postDelayed(this, 1000)
            }
        }
        count.postDelayed(tick, 1000)
        // Fixed 2026-12-17 (stuck at 1 over the home screen): the banner removes itself 2 s after its countdown, whatever the
        // filter's second check did or did not do; the check itself acts at 0. Tied to this banner, so a newer one is not touched.
        frame.postDelayed({ if (view === frame) dismiss() }, seconds * 1000L + 2_000L)
        bar.animate().scaleX(0f).setDuration(seconds * 1000L).setInterpolator(android.view.animation.LinearInterpolator()).start()

        // Non-blocking, pinned near the top: he can still scroll away or switch apps during the countdown.
        val params = WindowManager.LayoutParams().apply {
            type = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
            format = PixelFormat.TRANSLUCENT
            flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
            gravity = Gravity.TOP or Gravity.FILL_HORIZONTAL
            width = WindowManager.LayoutParams.MATCH_PARENT
            height = WindowManager.LayoutParams.WRAP_CONTENT
            y = dp(40) // Below status bar
        }

        runCatching {
            windowManager.addView(frame, params)
            view = frame
        }
    }

    fun dismiss() {
        val current = view ?: return
        runCatching {
            windowManager.removeView(current)
        }
        view = null
    }
}
