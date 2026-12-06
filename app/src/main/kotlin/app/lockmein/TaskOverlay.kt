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
 * The task prompt (spec of 2026-12-06), full screen, drawn by the screen filter as an accessibility overlay: back and home do
 * not close it, only an answer does. It never locks the phone: "Not now" with a reason always closes it, and "Pause 2 h"
 * (once a day, with a reason) stops the prompts. Typing a reason opens [TaskReasonActivity], which puts the prompt back when
 * left without saving.
 */
class TaskOverlay(private val context: Context) {
    interface Answers {
        fun doing()
        fun done(floorOnly: Boolean)
        fun later(minutes: Int)
        fun notNow(reason: String)
        fun other()
        fun pause()
    }

    private val windowManager = context.getSystemService(WindowManager::class.java)
    private var view: View? = null

    /** The window on screen now, if any. */
    @Volatile var showing: TaskWindow? = null
        private set

    val isShowing: Boolean get() = view != null

    fun show(w: TaskWindow, minutesLeft: Long, canSnooze: Boolean, canPause: Boolean, answers: Answers) {
        dismiss()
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
        fun button(label: String, primary: Boolean = false, onClick: () -> Unit) = TextView(context).apply {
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
            setOnClickListener { onClick() }
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) }
        }
        fun row(vararg items: View) = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            items.forEachIndexed { i, v ->
                v.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { topMargin = dp(10); if (i > 0) leftMargin = dp(10) }
                addView(v)
            }
        }

        val column = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(24), dp(56), dp(24), dp(32))
        }

        fun main() {
            column.removeAllViews()
            column.addView(text(if (w.bedtime) "Bedtime" else if (w.anchor) "Your anchor, now" else "Task, now", 14f, "#F2B8A0", bold = true))
            column.addView(text(w.title, 26f, "#FFFFFF", bold = true))
            w.floor?.let { column.addView(text(if (it.startsWith("floor", true)) it else "Floor: $it", 15f, "#CAC4D0")) }
            column.addView(text("$minutesLeft min left in this window", 14f, "#938F99"))
            column.addView(button("Doing it now", primary = true) { answers.doing() })
            if (w.floor != null) column.addView(row(button("Done") { answers.done(false) }, button("Floor done") { answers.done(true) }))
            else column.addView(button("Done") { answers.done(false) })
            if (canSnooze) column.addView(row(button("Later 5 min") { answers.later(5) }, button("Later 15 min") { answers.later(15) }))
            column.addView(button("Not now…") { showReasons() })
            if (!canSnooze) column.addView(text("Both laters are used: answer, or say why not now.", 13f, "#938F99"))
            if (canPause) column.addView(text("Pause prompts for 2 h", 13f, "#938F99").apply {
                setPadding(dp(8), dp(18), dp(8), dp(8))
                contentDescription = "Pause prompts for 2 h"
                setOnClickListener { answers.pause() }
            })
        }

        fun reasonsView() {
            column.removeAllViews()
            column.addView(text("Not now: why?", 22f, "#FFFFFF", bold = true))
            column.addView(text(w.title, 15f, "#CAC4D0"))
            listOf(TaskReason.NOT_TODAY to "Not today", TaskReason.NO_TIME to "No time", TaskReason.BLOCKED to "Blocked", TaskReason.DONT_WANT to "Don't want to")
                .forEach { (reason, label) -> column.addView(button(label) { answers.notNow(reason) }) }
            column.addView(button("Other (type or speak)") { answers.other() })
            column.addView(text("Back", 14f, "#938F99").apply { setPadding(dp(8), dp(18), dp(8), dp(8)); setOnClickListener { main() } })
        }
        showReasons = ::reasonsView
        main()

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
    fun hasButton(label: String): Boolean = find(view, label) != null

    private fun find(v: View?, label: String): View? {
        if (v == null) return null
        if (v is TextView && (v.contentDescription == label || v.text?.toString() == label) && v.hasOnClickListeners()) return v
        if (v is android.view.ViewGroup) for (i in 0 until v.childCount) find(v.getChildAt(i), label)?.let { return it }
        return null
    }

    fun dismiss() {
        val current = view ?: return
        runCatching { windowManager.removeView(current) }
        view = null
        showing = null
    }
}
