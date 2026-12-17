package app.lockmein

import android.Manifest
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import app.lockmein.core.DayData
import app.lockmein.core.Today
import java.time.ZoneId

/**
 * Rings for the day's timed items on the phone (decision O3): an exact alarm at each item's time and a notification with Done,
 * Floor done and Later 15 min. Items marked "insist" (the anchor, bedtime) get the full-screen task prompt instead, so they are
 * not rung twice. The laptop keeps My Day's Web Push.
 */
object TaskAlarms {
    const val CHANNEL = "tasks"
    private const val PREFS = "lock_task_alarms"
    const val ACTION_RING = "app.lockmein.action.TASK_RING"
    const val ACTION_ANSWER = "app.lockmein.action.TASK_ANSWER"
    const val EXTRA_ID = "task_id"
    const val EXTRA_TITLE = "title"
    const val EXTRA_LINE = "line"
    const val EXTRA_FLOOR = "floor"
    const val EXTRA_ACTION = "action"

    fun schedule(context: Context, d: DayData) {
        val zone = ZoneId.of(d.zone)
        val now = TaskRepo.now(zone)
        val plan = Today.plan(d, now)
        val wanted = plan.line.filter { (t, at) -> !t.insist && at.isAfter(now) }
        val alarms = context.getSystemService(AlarmManager::class.java)
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val before = prefs.getStringSet("ids", emptySet()).orEmpty()
        val keep = wanted.map { it.first.id.toString() }.toSet()
        (before - keep).forEach { id -> alarms.cancel(pending(context, id.toLong(), ringIntent(context, id.toLong(), "", "", ""))) }
        wanted.forEach { (t, at) ->
            val line = listOfNotNull("%02d:%02d".format(at.hour, at.minute), t.place.ifBlank { null }).joinToString(" · ")
            val intent = pending(context, t.id, ringIntent(context, t.id, Today.shortTitle(t), line, t.floor))
            val ms = at.toInstant().toEpochMilli()
            if (alarms.canScheduleExactAlarms()) alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, ms, intent)
            else alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, ms, intent)
        }
        prefs.edit().putStringSet("ids", keep).apply()
    }

    fun later(context: Context, id: Long, title: String, line: String, floor: String, minutes: Int = 15) {
        val alarms = context.getSystemService(AlarmManager::class.java)
        val ms = System.currentTimeMillis() + minutes * 60_000L
        val intent = pending(context, id, ringIntent(context, id, title, line, floor))
        if (alarms.canScheduleExactAlarms()) alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, ms, intent)
        else alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, ms, intent)
    }

    private fun ringIntent(context: Context, id: Long, title: String, line: String, floor: String) =
        Intent(context, TaskAlarmReceiver::class.java).setAction(ACTION_RING)
            .putExtra(EXTRA_ID, id).putExtra(EXTRA_TITLE, title).putExtra(EXTRA_LINE, line).putExtra(EXTRA_FLOOR, floor)

    private fun pending(context: Context, id: Long, intent: Intent) =
        PendingIntent.getBroadcast(context, (id % Int.MAX_VALUE).toInt(), intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    fun notificationId(id: Long) = 40_000 + (id % 10_000).toInt()

    @android.annotation.SuppressLint("MissingPermission") // checked first
    fun ring(context: Context, id: Long, title: String, line: String, floor: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Tasks at their time", NotificationManager.IMPORTANCE_HIGH))
        fun answer(action: String, code: Int) = PendingIntent.getBroadcast(
            context, notificationId(id) * 4 + code,
            Intent(context, TaskAlarmReceiver::class.java).setAction(ACTION_ANSWER)
                .putExtra(EXTRA_ID, id).putExtra(EXTRA_ACTION, action).putExtra(EXTRA_TITLE, title).putExtra(EXTRA_LINE, line).putExtra(EXTRA_FLOOR, floor),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val open = PendingIntent.getActivity(
            context, notificationId(id),
            Intent(context, MainActivity::class.java).putExtra("screen", "TODAY").putExtra("task", id)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val b = Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(if (floor.isNotBlank()) "$line · Floor: $floor" else line)
            .setContentIntent(open)
            .setAutoCancel(true)
            .setCategory(Notification.CATEGORY_REMINDER)
            .addAction(Notification.Action.Builder(null, "Done", answer("done", 0)).build())
        if (floor.isNotBlank()) b.addAction(Notification.Action.Builder(null, "Floor done", answer("floor_done", 1)).build())
        b.addAction(Notification.Action.Builder(null, "Later 15 min", answer("later", 2)).build())
        runCatching { nm.notify(notificationId(id), b.build()) }
    }
}

class TaskAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getLongExtra(TaskAlarms.EXTRA_ID, 0)
        if (id == 0L) return
        val title = intent.getStringExtra(TaskAlarms.EXTRA_TITLE).orEmpty()
        val line = intent.getStringExtra(TaskAlarms.EXTRA_LINE).orEmpty()
        val floor = intent.getStringExtra(TaskAlarms.EXTRA_FLOOR).orEmpty()
        when (intent.action) {
            TaskAlarms.ACTION_RING -> {
                // Not if it was answered meanwhile (on the laptop, the prompt or the screen).
                val d = TaskRepo.load(context)
                val answered = d?.answersToday?.any { it.taskId == id && it.action in setOf("done", "floor_done", "drop") } == true
                val gone = d != null && d.tasks.none { it.id == id && !it.done }
                if (!answered && !gone) TaskAlarms.ring(context, id, title, line, floor)
            }
            TaskAlarms.ACTION_ANSWER -> {
                context.getSystemService(android.app.NotificationManager::class.java).cancel(TaskAlarms.notificationId(id))
                val action = intent.getStringExtra(TaskAlarms.EXTRA_ACTION) ?: return
                TaskRepo.load(context)
                if (action == "later") TaskAlarms.later(context, id, title, line, floor)
                TaskRepo.act(context, id, action, source = "notification")
            }
        }
    }
}
