package app.lockmein

import android.media.AudioManager
import androidx.test.platform.app.InstrumentationRegistry
import app.lockmein.core.EventKind
import app.lockmein.core.PlannedTask
import app.lockmein.core.TaskAnswer
import app.lockmein.core.TaskReason
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.FileInputStream

/**
 * The task prompt (spec of 2026-12-06), on the real screen filter: the anchor's prompt over Instagram, two laters then only a
 * reason, Done, a window nobody answered, the 2-hour pause, and nothing during a call.
 */
class TaskPromptTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val min = 60_000L
    private var clock = 0L
    // A fixed 10:00 today, whatever the time on the runner: before 21:30, when only bedtime asks.
    private val start = java.time.LocalDate.now().atTime(10, 0).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
    private val anchor get() = PlannedTask(9001, "Tester list: 15 names", start, 5, listOf("home"), "Steps:\n1. Floor, 10 min: write 5 names.\n2. 15 min: more")

    private fun shell(cmd: String): String {
        val ui = runCatching { instrumentation.getUiAutomation(android.app.UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES) }.getOrElse { instrumentation.uiAutomation }
        repeat(3) { attempt ->
            try {
                return FileInputStream(ui.executeShellCommand(cmd).fileDescriptor).bufferedReader().use { it.readText() }
            } catch (e: java.io.InterruptedIOException) {
                Thread.interrupted()
                if (attempt == 2) throw e
            }
        }
        error("unreachable")
    }

    private fun service(): FilterService {
        val t = System.currentTimeMillis()
        while (FilterService.instance?.taskOverlay == null && System.currentTimeMillis() - t < 15_000) Thread.sleep(200)
        return requireNotNull(FilterService.instance) { "the screen filter did not start" }
    }

    private fun overlay() = requireNotNull(service().taskOverlay)

    private fun waitShowing(showing: Boolean) {
        val t = System.currentTimeMillis()
        while (overlay().isShowing != showing && System.currentTimeMillis() - t < 5_000) Thread.sleep(50)
        assertEquals("prompt on screen", showing, overlay().isShowing)
    }

    private fun tap(label: String) {
        var ok = false
        instrumentation.runOnMainSync { ok = overlay().clickForTesting(label) }
        assertTrue("no button \"$label\"", ok)
        Thread.sleep(300) // the answer is saved on the prompt's own thread
    }

    private fun hold(label: String) {
        var ok = false
        instrumentation.runOnMainSync { ok = overlay().holdForTesting(label) }
        assertTrue("no hold button \"$label\"", ok)
        Thread.sleep(300)
    }

    private fun reveal() = hold("Hold to reveal")

    private fun has(label: String): Boolean {
        var ok = false
        instrumentation.runOnMainSync { ok = overlay().hasButton(label) }
        return ok
    }

    private fun step(at: Long) {
        clock = at
        TaskPrompter.stepForTesting(context)
        Thread.sleep(300)
    }

    private fun record() = TaskPromptHistory.all(context).single { it.taskId == 9001L }

    @Before
    fun setUp() {
        shell("input keyevent KEYCODE_WAKEUP")
        shell("wm dismiss-keyguard")
        Thread.sleep(3_500) // the prompt waits 3 s after an unlock
        val me = "app.lockmein/.FilterService:app.lockmein/app.lockmein.FilterService"
        shell("settings put secure enabled_accessibility_services $me")
        shell("settings put secure accessibility_enabled 1")
        TaskPrompter.testMode = true
        TaskPrompter.clockForTesting = { clock }
        TaskPrompter.clearForTesting(context)
        EventLog(context).clear()
        instrumentation.runOnMainSync { service().taskOverlay?.dismiss() }
        service().onForegroundAppChangedForTesting("com.instagram.android")
        TaskPrompter.setTasksForTesting(context, listOf(anchor))
    }

    @After
    fun tearDown() {
        instrumentation.runOnMainSync { FilterService.instance?.taskOverlay?.dismiss() }
        context.getSystemService(AudioManager::class.java).mode = AudioManager.MODE_NORMAL
        TaskPrompter.clockForTesting = null
        TaskPrompter.testMode = false
    }

    @Test
    fun theAnchorAsksOverInstagram_twoLatersThenOnlyAReason() {
        step(start + min)
        waitShowing(true)
        assertEquals(9001L, overlay().showing?.taskId)
        // Discreet first: only the time and "Task due"; the task and its answers after holding.
        assertFalse(has("Start now"))
        reveal()
        assertTrue(has("Start now"))
        tap("5 min")
        waitShowing(false)
        step(start + 4 * min)
        waitShowing(false)
        step(start + 6 * min)
        waitShowing(true)
        reveal()
        tap("15 min")
        step(start + 22 * min)
        waitShowing(true)
        reveal()
        assertFalse("both snoozes used", has("5 min") || has("15 min") || has("30 min"))
        tap("Not today…")
        tap("No time")
        assertFalse("the anchor's skip is a hold, not a tap", has("Skip for today"))
        hold("Hold: skip for today")
        waitShowing(false)
        val r = record()
        assertEquals(TaskAnswer.NOT_NOW, r.answer)
        assertEquals(TaskReason.NO_TIME, r.reason)
        assertEquals(3, r.prompts)
        assertEquals(2, r.snoozes)
        step(start + 25 * min)
        waitShowing(false)
    }

    @Test
    fun doneAndFloorDoneCloseTheWindowAndTickTheTask() {
        step(start + min)
        waitShowing(true)
        reveal()
        assertTrue(has("Floor done"))
        tap("Done")
        waitShowing(false)
        assertEquals(TaskAnswer.DONE, record().answer)
        step(start + 20 * min)
        waitShowing(false)
        assertTrue("the tick reached the task app (or waits for it)", context.getSharedPreferences("lock_task_prompt", 0).getStringSet("pending_done", emptySet())!!.isEmpty())
    }

    @Test
    fun aWindowNobodyAnsweredIsLoggedAsNeverAnswered() {
        step(start + min)
        waitShowing(true)
        reveal()
        tap("15 min")
        step(start + 31 * min)
        val logged = TaskPromptLog(context).read().single { it.taskId == 9001L }
        assertEquals(TaskAnswer.NEVER_ANSWERED, logged.answer)
        assertEquals(1, logged.prompts)
        assertEquals(1, logged.snoozes)
        step(start + 32 * min)
        assertEquals("logged once", 1, TaskPromptLog(context).read().count { it.taskId == 9001L })
    }

    @Test
    fun theTwoHourPauseIsOnceADayAndLogged() {
        clock = start + min
        assertTrue(TaskPrompter.pause(context, "family visit"))
        assertFalse("once a day", TaskPrompter.pause(context, "again"))
        val e = EventLog(context).read().single { it.kind == EventKind.TASK_PROMPT_PAUSED }
        assertTrue(e.detail.contains("family visit"))
        step(start + 2 * min)
        waitShowing(false)
    }

    @Test
    fun nothingShowsDuringACall() {
        val audio = context.getSystemService(AudioManager::class.java)
        audio.mode = AudioManager.MODE_IN_COMMUNICATION
        assertEquals(AudioManager.MODE_IN_COMMUNICATION, audio.mode)
        step(start + min)
        waitShowing(false)
        audio.mode = AudioManager.MODE_NORMAL
        step(start + 2 * min)
        waitShowing(true)
        assertNotNull(overlay().showing)
    }

    @Test
    fun notNowHidesAtOnceAndAsksAgainInThirtyMinutesWithoutASkip() {
        step(start + min)
        waitShowing(true)
        tap("Not now")
        waitShowing(false)
        step(start + 20 * min)
        waitShowing(false)
        step(start + 32 * min)
        waitShowing(true)
        val r = TaskPrompter.records(context).single { it.taskId == 9001L }
        assertEquals(1, r.hides)
        assertEquals(0, r.snoozes)
        assertEquals(null, r.answer)
    }

    @Test
    fun aPrivateTaskNeverShowsItsTitle() {
        TaskPrompter.setTasksForTesting(context, listOf(anchor.copy(labels = listOf("private"))))
        step(start + min)
        waitShowing(true)
        reveal()
        var titleShown = true
        instrumentation.runOnMainSync { titleShown = overlay().textShownForTesting(anchor.title) }
        assertFalse(titleShown)
        assertTrue(has("Start now"))
    }
}
