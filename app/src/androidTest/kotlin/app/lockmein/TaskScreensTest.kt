package app.lockmein

import android.content.Intent
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import app.lockmein.core.Today
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime

/** The task screens (docs/PLAN-TASKS.md) on sample data, with no network: answers show at once and are sent in one shape. */
class TaskScreensTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val today = LocalDate.now(TaskDemo.zone)

    @Before
    fun setUp() {
        TaskRepo.clockForTesting = { ZonedDateTime.of(today, LocalTime.of(18, 13), TaskDemo.zone) }
        TaskRepo.setForTesting(context, TaskDemo.day(today))
        synchronized(TaskRepo.sentForTesting) { TaskRepo.sentForTesting.clear() }
    }

    @After
    fun tearDown() {
        TaskRepo.setForTesting(context, null)
        TaskRepo.clockForTesting = null
        TaskRepo.offlineForTesting = false
    }

    @Test
    fun doneOnTheNowItemTakesItOffAndIsSent() {
        val now = TaskRepo.now(TaskDemo.zone)
        val before = Today.plan(TaskRepo.day.value!!, now).now!!.task
        TaskRepo.act(context, before.id, "done")
        val after = Today.plan(TaskRepo.day.value!!, now)
        assertFalse(after.now?.task?.id == before.id)
        assertFalse(after.line.any { it.first.id == before.id })
        val (path, body) = TaskRepo.sentForTesting.single()
        assertEquals("/phone/act", path)
        assertTrue(body.contains("\"task_id\":${before.id}") && body.contains("\"action\":\"done\""))
    }

    @Test
    fun aNewTimeMovesADecisionIntoToday() {
        val now = TaskRepo.now(TaskDemo.zone)
        val decision = Today.plan(TaskRepo.day.value!!, now).decisions.first().first
        TaskRepo.act(context, decision.id, "retime", time = "20:30")
        val plan = Today.plan(TaskRepo.day.value!!, now)
        assertFalse(plan.decisions.any { it.first.id == decision.id })
        assertTrue(plan.line.any { it.first.id == decision.id && it.second.toLocalTime() == LocalTime.of(20, 30) })
    }

    @Test
    fun theTaskTabsOpen() {
        for (screen in listOf("TODAY", "ROUTINES", "PLAN")) {
            val intent = Intent(context, MainActivity::class.java).putExtra("screen", screen)
            ActivityScenario.launch<MainActivity>(intent).use { scenario ->
                scenario.onActivity { check(!it.isFinishing) }
            }
        }
    }
}
