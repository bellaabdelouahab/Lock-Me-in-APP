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
import android.widget.ScrollView
import android.widget.TextView
import app.lockmein.core.TaskReason
import app.lockmein.core.TaskWindow

/**
 * The task prompt (spec of 2026-12-06, redone 2026-12-17 from his brief), full screen, drawn by the screen filter as an
 * accessibility overlay: back and home do not close it, only an answer does. It never locks the phone.
 *
 * Discreet first: the first screen shows only the due time and "Task due". The task shows after holding "Hold to reveal" for
 * 1 s. "Not now", on both screens, hides it at once and asks again in 30 min: not a skip, not one of the two snoozes, and it
 * says nothing about why. A task labelled `private` never shows its title here. "Not today" asks why, then "Skip for today"
 * (held 1 s for the anchor and bedtime). Typing a reason opens [TaskReasonActivity], which puts the prompt back when left.
 */
class TaskOverlay(private val context: Context) {
    interface Answers {
        fun doing()
        fun done(floorOnly: Boolean)
        fun later(minutes: Int)
        fun hide()
        fun notNow(reason: String)
        fun other()
        fun pause()
    }

    private val windowManager = context.getSystemService(WindowManager::class.java)
    private var view: View? = null
    private val holds = mutableMapOf<String, () -> Unit>()
    private var revealNow: () -> Unit = {}

    /** The window on screen now, if any. */
    @Volatile var showing: TaskWindow? = null
        private set

    val isShowing: Boolean get() = view != null

    fun show(w: TaskWindow, minutesLeft: Long, snoozesUsed: Int, canPause: Boolean, answers: Answers) {
        dismiss()
        holds.clear()
        val canSnooze = snoozesUsed < app.lockmein.core.TaskPromptRules.MAX_SNOOZES
        val density = context.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()
        fun text(s: String, size: Float, color: String, bold: Boolean = false) = TextView(context).apply {
            text = s
            textSize = size
            setTextColor(Color.parseColor(color))
            if (bold) setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) }
        }
        fun styled(v: TextView, label: String, primary: Boolean) = v.apply {
            text = label
            textSize = 16f
            gravity = Gravity.CENTER
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor(if (primary) "#1C1B1F" else "#FFFFFF"))
            setPadding(dp(16), dp(14), dp(16), dp(14))
            background = GradientDrawable().apply {
                cornerRadius = density * 14f
                if (primary) setColor(Color.parseColor("#F2B8A0")) else { setColor(Color.parseColor("#2B2930")); setStroke(dp(1), Color.parseColor("#49454F")) }
            }
            contentDescription = label
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) }
        }
        fun button(label: String, primary: Boolean = false, onClick: () -> Unit) = styled(TextView(context), label, primary).apply { setOnClickListener { onClick() } }

        /** A button that acts only after being held for 1 s (a tap does nothing but say so). */
        @android.annotation.SuppressLint("ClickableViewAccessibility")
        fun holdButton(label: String, primary: Boolean = false, onHeld: () -> Unit) = styled(TextView(context), label, primary).apply {
            holds[label] = onHeld
            val handler = android.os.Handler(android.os.Looper.getMainLooper())
            var fired = false
            val fire = Runnable { fired = true; performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS); onHeld() }
            setOnTouchListener { v, e ->
                when (e.actionMasked) {
                    android.view.MotionEvent.ACTION_DOWN -> { fired = false; (v as TextView).text = "Keep holding…"; handler.postDelayed(fire, 1_000) }
                    android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                        handler.removeCallbacks(fire); if (!fired) (v as TextView).text = label
                    }
                }
                true
            }
        }
        fun row(vararg items: View) = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            items.forEachIndexed { i, v ->
                v.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { topMargin = dp(10); if (i > 0) leftMargin = dp(8) }
                addView(v)
            }
        }
        fun quiet(label: String, onClick: () -> Unit) = text(label, 14f, "#938F99").apply {
            setPadding(dp(8), dp(16), dp(8), dp(8)); contentDescription = label; setOnClickListener { onClick() }
        }

        val column = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(24), dp(56), dp(24), dp(32))
        }
        val due = java.time.format.DateTimeFormatter.ofPattern("HH:mm").format(java.time.Instant.ofEpochMilli(w.startMs).atZone(java.time.ZoneId.systemDefault()))

        fun discreet() {
            column.removeAllViews()
            column.addView(ClockMark(context).apply { layoutParams = LinearLayout.LayoutParams(dp(72), dp(72)).apply { topMargin = dp(48) } })
            column.addView(text(due, 44f, "#FFFFFF", bold = true))
            column.addView(text("Task due", 16f, "#CAC4D0"))
            column.addView(android.widget.Space(context).apply { layoutParams = LinearLayout.LayoutParams(1, dp(40)) })
            column.addView(holdButton("Hold to reveal", primary = true) { revealNow() })
            column.addView(button("Not now") { answers.hide() })
        }

        fun revealed() {
            column.removeAllViews()
            // Two dots that fill as the snoozes are used.
            column.addView(text((1..app.lockmein.core.TaskPromptRules.MAX_SNOOZES).joinToString("  ") { if (it <= snoozesUsed) "●" else "○" }, 14f, "#F2B8A0").apply {
                contentDescription = "$snoozesUsed of ${app.lockmein.core.TaskPromptRules.MAX_SNOOZES} snoozes used"
            })
            column.addView(text(if (w.bedtime) "Bedtime · $due" else if (w.anchor) "Your anchor · $due" else "Task · $due", 14f, "#F2B8A0", bold = true))
            column.addView(text(if (w.private) "Private task" else w.title, 26f, "#FFFFFF", bold = true))
            if (w.private) column.addView(text("Open Lock Me In to see it.", 15f, "#CAC4D0"))
            else w.floor?.let { column.addView(text(if (it.startsWith("floor", true)) it else "Floor: $it", 15f, "#CAC4D0")) }
            column.addView(text("$minutesLeft min left in this window", 14f, "#938F99"))
            column.addView(button("Start now", primary = true) { answers.doing() })
            if (w.floor != null) column.addView(row(button("Done") { answers.done(false) }, button("Floor done") { answers.done(true) }))
            else column.addView(button("Done") { answers.done(false) })
            if (canSnooze) {
                column.addView(text("Remind me in", 13f, "#938F99"))
                column.addView(row(button("5 min") { answers.later(5) }, button("15 min") { answers.later(15) }, button("30 min") { answers.later(30) }))
            } else column.addView(text("Both snoozes used. Start it, mark it done, or give a reason.", 14f, "#CAC4D0"))
            column.addView(button("Not today…") { showReasons() })
            column.addView(button("Not now") { answers.hide() })
            if (canPause) column.addView(quiet("Pause prompts for 2 h") { answers.pause() })
        }

        fun reasonsView() {
            column.removeAllViews()
            column.addView(text("Not today: why?", 22f, "#FFFFFF", bold = true))
            if (!w.private) column.addView(text(w.title, 15f, "#CAC4D0"))
            var picked: String? = null
            val chips = listOf(TaskReason.NO_TIME to "No time", TaskReason.BLOCKED to "Blocked", TaskReason.DONT_WANT to "Don't want")
            val views = mutableListOf<TextView>()
            chips.forEach { (reason, label) ->
                val b = button(label) {}
                b.setOnClickListener {
                    picked = if (picked == reason) null else reason
                    views.forEachIndexed { i, v -> (v.background as GradientDrawable).setColor(Color.parseColor(if (chips[i].first == picked) "#5B4A43" else "#2B2930")) }
                }
                views += b
                column.addView(b)
            }
            column.addView(button("Other (type or speak)") { answers.other() })
            column.addView(text("Optional: skipping works without a reason.", 13f, "#938F99"))
            val skip = { answers.notNow(picked ?: TaskReason.NOT_TODAY) }
            // The anchor and bedtime are the day's spine: skipping them takes a 1 s hold, not a tap.
            column.addView(if (w.anchor || w.bedtime) holdButton("Hold: skip for today", primary = true) { skip() } else button("Skip for today", primary = true) { skip() })
            column.addView(quiet("Back") { revealed() })
        }
        showReasons = ::reasonsView
        revealNow = ::revealed
        discreet()
        val root = ScrollView(context).apply {
            setBackgroundColor(Color.parseColor("#F21C1B1F"))
            isFillViewport = true
            addView(column, android.widget.FrameLayout.LayoutParams(android.widget.FrameLayout.LayoutParams.MATCH_PARENT, android.widget.FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        }
        val params = WindowManager.LayoutParams().apply {
            type = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
            format = PixelFormat.TRANSLUCENT
            // Takes every touch on the screen (no NOT_TOUCH_MODAL) but no keys: back goes to the app below, and the prompt stays.
            flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
            width = WindowManager.LayoutParams.MATCH_PARENT
            height = WindowManager.LayoutParams.MATCH_PARENT
        }
        runCatching {
            windowManager.addView(root, params)
            view = root
            showing = w
        }
    }

    private var showReasons: () -> Unit = {}

    /** Emulator tests: taps the button with this label, as a finger would. False when there is none. */
    @androidx.annotation.VisibleForTesting
    fun clickForTesting(label: String): Boolean {
        val target = find(view, label) ?: return false
        target.performClick()
        return true
    }

    @androidx.annotation.VisibleForTesting
    fun hasButton(label: String): Boolean = find(view, label) != null || (view != null && label in holds)

    /** Emulator tests: whether any text on the prompt reads [s]. */
    @androidx.annotation.VisibleForTesting
    fun textShownForTesting(s: String): Boolean {
        fun walk(v: View?): Boolean = when (v) {
            null -> false
            is TextView -> v.text?.toString() == s
            is android.view.ViewGroup -> (0 until v.childCount).any { walk(v.getChildAt(it)) }
            else -> false
        }
        return walk(view)
    }

    /** Emulator tests: holds a hold button for its full second. False when there is none. */
    @androidx.annotation.VisibleForTesting
    fun holdForTesting(label: String): Boolean = holds[label]?.let { it(); true } ?: false

    private fun find(v: View?, label: String): View? {
        if (v == null) return null
        if (v is TextView && (v.contentDescription == label || v.text?.toString() == label) && v.hasOnClickListeners()) return v
        if (v is android.view.ViewGroup) for (i in 0 until v.childCount) find(v.getChildAt(i), label)?.let { return it }
        return null
    }

    fun dismiss() {
        holds.clear()
        val current = view ?: return
        runCatching { windowManager.removeView(current) }
        view = null
        showing = null
    }
}

/** A plain clock face (no emoji): a ring and two hands. */
private class ClockMark(context: Context) : View(context) {
    private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        style = android.graphics.Paint.Style.STROKE; color = Color.parseColor("#F2B8A0"); strokeCap = android.graphics.Paint.Cap.ROUND
    }
    override fun onDraw(canvas: android.graphics.Canvas) {
        val r = minOf(width, height) / 2f
        paint.strokeWidth = r * 0.1f
        canvas.drawCircle(width / 2f, height / 2f, r * 0.85f, paint)
        canvas.drawLine(width / 2f, height / 2f, width / 2f, height / 2f - r * 0.5f, paint)
        canvas.drawLine(width / 2f, height / 2f, width / 2f + r * 0.35f, height / 2f, paint)
    }
}
