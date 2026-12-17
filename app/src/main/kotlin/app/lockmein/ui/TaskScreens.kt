package app.lockmein.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.lockmein.ConfigStore
import app.lockmein.RemoteLink
import app.lockmein.TaskRepo
import app.lockmein.core.DayData
import app.lockmein.core.DayTask
import app.lockmein.core.FajrConfig
import app.lockmein.core.PrayerTimes
import app.lockmein.core.Today
import kotlinx.coroutines.delay
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** The day, kept fresh: read from the phone's copy at once, then from the relay; the clock ticks every 30 s. */
@Composable
private fun rememberDay(): Pair<DayData?, ZonedDateTime> {
    val context = LocalContext.current
    val day by TaskRepo.day.collectAsState()
    var now by remember { mutableStateOf(TaskRepo.now()) }
    LaunchedEffect(Unit) {
        TaskRepo.load(context)
        TaskRepo.refresh(context)
        while (true) {
            delay(30_000)
            now = TaskRepo.now(day?.zone?.let(ZoneId::of) ?: ZoneId.of("Africa/Casablanca"))
        }
    }
    val zone = day?.zone?.let { runCatching { ZoneId.of(it) }.getOrNull() } ?: ZoneId.of("Africa/Casablanca")
    return day to now.withZoneSameInstant(zone)
}

@Composable
private fun SyncAction() {
    val context = LocalContext.current
    val sync by TaskRepo.sync.collectAsState()
    val (icon, label) = when {
        sync.busy -> Icons.Filled.Sync to "Syncing"
        sync.offline || sync.pending > 0 -> Icons.Filled.CloudOff to if (sync.pending > 0) "${sync.pending} changes waiting" else "Offline"
        else -> Icons.Filled.CloudDone to "Synced"
    }
    IconButton(onClick = { TaskRepo.refresh(context) }) {
        Icon(icon, label, tint = if (sync.offline) Palette.Attention else MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private val dateTitle = DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH)

/** What was said today on a task: started, floor done. */
private fun answered(d: DayData, id: Long, action: String) = d.answersToday.any { it.taskId == id && it.action == action }

private fun was(due: ZonedDateTime, today: LocalDate): String {
    val day = when (due.toLocalDate()) {
        today -> "today"
        today.minusDays(1) -> "yesterday"
        else -> due.format(DateTimeFormatter.ofPattern("EEE d", Locale.ENGLISH))
    }
    return if (Today.hasTime(due)) "was $day ${hhmm(due)}" else "was $day"
}

@Composable
fun TodayScreen(openTask: Long? = null) {
    val context = LocalContext.current
    val (data, now) = rememberDay()
    var sheet by remember { mutableStateOf<TaskSheet?>(openTask?.let { TaskSheet.Details(it) }) }
    val config = remember { ConfigStore(context).load() }
    val zone = now.zone
    val prayers = remember(now.toLocalDate()) {
        runCatching { PrayerTimes(config?.fajrConfig() ?: FajrConfig(), zone).on(now.toLocalDate()) }.getOrNull()
    }
    val morning = prayers?.fajr ?: LocalTime.of(5, 0)
    Page(title = now.format(dateTitle), actions = { SyncAction() }, bottomBar = { UndoBar() }) {
        if (data == null) {
            NoDay()
            return@Page
        }
        val plan = remember(data, now) { Today.plan(data, now, morning) }
        val open: (Long) -> Unit = { sheet = TaskSheet.Details(it) }
        if (plan.evening != null) {
            Evening(plan, now, open)
            DoneList(doneTasks(data))
        } else {
            plan.now?.let { item ->
                NowCard(
                    item,
                    now = now,
                    started = answered(data, item.task.id, "start"),
                    floorDone = answered(data, item.task.id, "floor_done"),
                    onOpen = { open(item.task.id) },
                    onStart = { TaskRepo.act(context, item.task.id, "start") },
                    onFloor = { TaskRepo.act(context, item.task.id, "floor_done") },
                    onDone = { TaskRepo.act(context, item.task.id, "done") },
                    onNotNow = { sheet = TaskSheet.NotNow(item.task.id) },
                )
            } ?: EmptyNow(anchorSet = plan.anchors.isNotEmpty())
            plan.next?.let { (t, at) ->
                Row(Modifier.fillMaxWidth().clip(PillShape).clickable { open(t.id) }.padding(horizontal = 8.dp, vertical = 4.dp)) {
                    Text("Next ", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(hhmm(at) + " ", style = MaterialTheme.typography.titleMedium)
                    Text(Today.shortTitle(t) + (t.place.takeIf { it.isNotBlank() }?.let { " · $it" } ?: ""), style = MaterialTheme.typography.bodyLarge,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Decisions(plan, now, onOpen = open, onSheet = { sheet = it })
            DayLine(data, plan, now, prayers, open)
            plan.untimedAnchors.forEach { a -> LineRow(a, null, isNow = false, late = false, timeText = "today") { open(a.id) } }
            if (plan.suggested.isNotEmpty()) {
                SectionTitle("Suggested", "${plan.suggested.size}")
                plan.suggested.forEach { t ->
                    TaskListRow(t, listOfNotNull(t.place.ifBlank { null }, t.floor.ifBlank { null }?.let { "floor: $it" }).joinToString(" · "),
                        action = "Add", onAction = { sheet = TaskSheet.Add(pickId = t.id) }) { open(t.id) }
                }
            }
            SectionTitle("This week")
            WeekStrip(data, plan.objectives)
            Spacer(Modifier.height(4.dp))
            QuickAdd("Add to my day") { sheet = TaskSheet.Add(title = it) }
        }
    }
    TaskSheets(sheet, data, now, onClose = { sheet = null }, open = { sheet = it })
}

@Composable
private fun NoDay() {
    val context = LocalContext.current
    val sync by TaskRepo.sync.collectAsState()
    InfoCard {
        Text("Your day is not here yet", style = MaterialTheme.typography.titleMedium)
        Text(
            if (!RemoteLink.isPaired(context)) "Connect to your server first (Settings, Connect Claude): the tasks come from it."
            else sync.error?.let { "The server did not answer: $it. It tries again on its own." } ?: "Reading your tasks...",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun EmptyNow(anchorSet: Boolean) {
    Column(
        Modifier.fillMaxWidth().clip(CardShape).background(MaterialTheme.colorScheme.surfaceContainer).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text("NOW", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text("Nothing timed now", style = MaterialTheme.typography.titleLarge)
        if (!anchorSet) Text("No anchor set for today. Ask Claude in the morning session.", style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun Decisions(plan: Today.Plan, now: ZonedDateTime, onOpen: (Long) -> Unit, onSheet: (TaskSheet) -> Unit) {
    val context = LocalContext.current
    if (plan.decisions.isEmpty()) return
    var more by remember { mutableStateOf(false) }
    SectionTitle("Needs a decision", "${plan.decisions.size}")
    val shown = if (more) plan.decisions else plan.decisions.take(Today.MAX_DECISIONS)
    shown.forEach { (t, due) ->
        DecisionCard(t, was(due, plan.day),
            onOpen = { onOpen(t.id) },
            onDone = { TaskRepo.act(context, t.id, "done") },
            onNewTime = { onSheet(TaskSheet.NewTime(t.id)) },
            onDrop = { onSheet(TaskSheet.Drop(t.id)) })
    }
    if (plan.decisions.size > Today.MAX_DECISIONS) {
        TextButton(onClick = { more = !more }) { Text(if (more) "Show fewer" else "${plan.decisions.size - Today.MAX_DECISIONS} more") }
    }
}

/** The day as one line in time order, with grey rows for prayers and work (O6) and what was done earlier folded into one line. */
@Composable
private fun DayLine(data: DayData, plan: Today.Plan, now: ZonedDateTime, prayers: PrayerTimes.Day?, open: (Long) -> Unit) {
    val doneTasks = doneTasks(data)
    // Visible progress pulls him (vault State, 2026-12-06): done out of what today holds, as a number and a bar.
    val total = doneTasks.size + plan.line.size + plan.untimedAnchors.size
    SectionTitle("Today", if (total > 0) "${doneTasks.size} of $total done" else null)
    if (total > 0) Box(Modifier.fillMaxWidth().padding(horizontal = 4.dp).height(6.dp).clip(PillShape).background(MaterialTheme.colorScheme.surfaceContainerHigh)) {
        Box(Modifier.fillMaxWidth(doneTasks.size.toFloat() / total).height(6.dp).clip(PillShape).background(MaterialTheme.colorScheme.primary))
    }
    DoneList(doneTasks)
    val context0 = remember(plan.day, prayers) { Today.contextRows(plan.day, prayers) }
    data class Entry(val at: LocalTime, val task: Pair<DayTask, ZonedDateTime>?, val label: String?)
    val entries = (plan.line.map { Entry(it.second.toLocalTime(), it, null) } + context0.map { Entry(it.at, null, it.label) })
        .sortedWith(compareBy({ it.at }, { if (it.task == null) 0 else 1 }))
    if (plan.line.isEmpty()) Note("Nothing else timed today.")
    entries.forEach { e ->
        if (e.task == null) ContextLine(e.at, e.label!!)
        else {
            val (t, at) = e.task
            LineRow(t, at, isNow = t.id == plan.now?.task?.id, late = t.isDaily && at.isBefore(now) && t.id != plan.now?.task?.id) { open(t.id) }
        }
    }
}

/** Tasks done today: what was done or dropped, folded into one line; each can be reopened (2026-12-17: a mis-tick could not be found). */
internal fun doneTasks(data: DayData): List<DayTask> {
    val doneIds = data.answersToday.filter { it.action in setOf("done", "floor_done", "drop") }.map { it.taskId }.distinct()
    return data.doneToday + doneIds.mapNotNull { id ->
        if (data.doneToday.any { it.id == id }) null
        else data.tasks.firstOrNull { it.id == id }
    }
}

@Composable
private fun DoneList(doneTasks: List<DayTask>) {
    val context = LocalContext.current
    var showDone by remember { mutableStateOf(false) }
    if (doneTasks.isEmpty()) return
    Row(
        Modifier.fillMaxWidth().clip(CardShape).clickable { showDone = !showDone }.padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("✓", color = Palette.Ok, modifier = Modifier.width(52.dp))
        Text("Done today: ${doneTasks.size}", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f))
        Text(if (showDone) "Hide" else "Show", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
    }
    if (showDone) doneTasks.forEach { t ->
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(Today.shortTitle(t), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f).padding(start = 52.dp))
            TextButton(onClick = { TaskRepo.act(context, t.id, "undo") }) { Text("Reopen") }
        }
    }
}

/** 21:30 to fajr: tonight and tomorrow's first move. Nothing else (O5). */
@Composable
private fun Evening(plan: Today.Plan, now: ZonedDateTime, open: (Long) -> Unit) {
    val e = plan.evening!!
    Column(
        Modifier.fillMaxWidth().clip(androidx.compose.foundation.shape.RoundedCornerShape(28.dp))
            .background(androidx.compose.ui.graphics.Brush.linearGradient(listOf(Palette.NowStart.copy(alpha = 0.85f), Palette.NowEnd.copy(alpha = 0.85f))))
            .padding(22.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text("GOOD NIGHT", style = MaterialTheme.typography.labelLarge, color = Color.White.copy(alpha = 0.85f))
        Text("Phone away by 22:00", style = MaterialTheme.typography.headlineSmall, color = Color.White)
        Text("Night starts at 22:00, the day at fajr.", style = MaterialTheme.typography.bodyMedium, color = Color.White.copy(alpha = 0.85f))
    }
    SectionTitle("Tonight")
    if (e.tonight.isEmpty()) Note("Nothing left tonight. Bed.")
    e.tonight.forEach { (t, at) -> LineRow(t, at, isNow = false, late = false) { open(t.id) } }
    SectionTitle("Tomorrow's first move")
    e.firstMove?.let { (t, at) -> LineRow(t, at, isNow = false, late = false, timeText = hhmm(at)) { open(t.id) } }
        ?: Note("Not set yet. Ask Claude in the night session.")
}

// ------------------------------------------------------------------------------------------------------------- Routines

@Composable
fun RoutinesScreen() {
    val context = LocalContext.current
    val (data, now) = rememberDay()
    var sheet by remember { mutableStateOf<TaskSheet?>(null) }
    var confirmBreak by remember { mutableStateOf<String?>(null) }
    Page(title = "Routines", actions = { SyncAction() }) {
        if (data == null) { NoDay(); return@Page }
        val doRoutines = data.routines.filter { !it.isBreakOnly }
        val breakOnly = data.routines.filter { it.isBreakOnly }
        doRoutines.forEach { r ->
            val doneToday = r.today?.done == true || r.levelToday != null
            val scheduled = r.today?.kind == "scheduled"
            Column(
                Modifier.fillMaxWidth().clip(CardShape).background(MaterialTheme.colorScheme.surfaceContainer).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(r.name, style = MaterialTheme.typography.titleMedium)
                        val week = r.week
                        Text(if (week?.target != null) "This week ${week.score ?: 0} of ${week.target}" else "This week ${week?.score ?: 0}",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Dots(r.history.takeLast(7).map { it.state })
                }
                r.floorNote?.let { Text("Floor: $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                if (doneToday) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        StatusBadge(StatusKind.OK, if (r.levelToday == "floor") "Floor done today" else "Done today")
                        Spacer(Modifier.weight(1f))
                        TextButton(onClick = { TaskRepo.routine(context, r.id, done = false) }) { Text("Undo") }
                    }
                } else if (scheduled) {
                    ButtonRow {
                        MenuButtonSmall("Done") { TaskRepo.routine(context, r.id, done = true) }
                        if (r.floorNote != null) SecondaryButtonSmall("Floor done") { TaskRepo.routine(context, r.id, done = true, level = "floor") }
                    }
                } else Text("Not today", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (breakOnly.isNotEmpty()) SectionTitle("Clean runs")
        breakOnly.forEach { r ->
            Row(
                Modifier.fillMaxWidth().clip(CardShape).background(MaterialTheme.colorScheme.surfaceContainer)
                    .longPress { confirmBreak = r.id }.padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(r.name, style = MaterialTheme.typography.titleMedium)
                    Text("Best ${r.best ?: 0} days · hold to log a break", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Text("Day ${r.day ?: 0}", style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.primary)
            }
        }
        val daily = data.tasks.filter { it.isDaily }.sortedBy { Today.due(it, now.zone)?.toLocalTime() ?: LocalTime.MAX }
        if (daily.isNotEmpty()) {
            SectionTitle("Daily items", "last 7 days")
            Note("A missed day closes itself at night. It never waits as a decision.")
            val days = (1..7).map { now.toLocalDate().minusDays(it.toLong()).toString() }.reversed()
            daily.forEach { t ->
                Row(
                    Modifier.fillMaxWidth().clip(CardShape).background(MaterialTheme.colorScheme.surfaceContainer).clickable { sheet = TaskSheet.Details(t.id) }
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(Today.due(t, now.zone)?.takeIf { Today.hasTime(it) }?.let(::hhmm) ?: "", style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(52.dp))
                    Text(Today.shortTitle(t), style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    Dots(days.map { d -> when (Today.dailyState(data, t.id, d)) { "done" -> "full"; "floor" -> "floor"; "missed" -> "missed"; "skipped" -> "off"; else -> null } })
                }
            }
        }
    }
    confirmBreak?.let { id ->
        val r = data?.routines?.firstOrNull { it.id == id }
        AlertDialog(
            onDismissRequest = { confirmBreak = null },
            title = { Text("Log a break in ${r?.name ?: id}?") },
            text = { Text("The count goes back to 0 today. A break logged today can be taken back.") },
            confirmButton = { TextButton(onClick = { TaskRepo.routine(context, id, done = false, isBreak = true); confirmBreak = null }) { Text("Log the break") } },
            dismissButton = { TextButton(onClick = { confirmBreak = null }) { Text("Cancel") } },
        )
    }
    TaskSheets(sheet, data, now, onClose = { sheet = null }, open = { sheet = it })
}

/** Seven small dots: full, floor (half), missed (red ring), off or open (empty). */
@Composable
fun Dots(states: List<String?>) {
    val scheme = MaterialTheme.colorScheme
    Row(horizontalArrangement = Arrangement.spacedBy(5.dp), modifier = Modifier.semantics {
        contentDescription = states.joinToString(", ") { it ?: "open" }
    }) {
        states.forEach { s ->
            val fill = when (s) { "full", "repaired" -> scheme.primary; "floor" -> scheme.primary.copy(alpha = 0.45f); else -> Color.Transparent }
            val edge = when (s) { "missed" -> Palette.Closed; "full", "repaired", "floor" -> scheme.primary; else -> scheme.outline }
            Box(Modifier.size(10.dp).clip(CircleShape).background(fill).border(1.dp, edge, CircleShape))
        }
    }
}

// ----------------------------------------------------------------------------------------------------------------- Plan

@Composable
fun PlanScreen() {
    val (data, now) = rememberDay()
    var sheet by remember { mutableStateOf<TaskSheet?>(null) }
    Page(title = "Plan", actions = { SyncAction() }, bottomBar = { UndoBar() }) {
        if (data == null) { NoDay(); return@Page }
        val zone = now.zone
        val today = now.toLocalDate()
        val open = data.tasks.filter { !it.done }
        val open1: (Long) -> Unit = { sheet = TaskSheet.Details(it) }
        QuickAdd("Add a task to the inbox") { sheet = TaskSheet.Add(title = it, inbox = true) }
        val objectives = open.filter { it.isObjective }
        if (objectives.isNotEmpty()) {
            SectionTitle("This week's objectives")
            objectives.sortedBy { it.title }.forEach { t -> TaskListRow(t, Today.due(t, zone)?.let { "by ${it.format(DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH))}" }) { open1(t.id) } }
        }
        val tasks = open.filter { !it.isObjective && !it.isMilestone && !it.isDaily }
        val dated = tasks.mapNotNull { t -> Today.due(t, zone)?.let { t to it } }
        val next7 = dated.filter { (_, d) -> d.toLocalDate().isAfter(today) && !d.toLocalDate().isAfter(today.plusDays(7)) }.sortedBy { it.second }
        if (next7.isNotEmpty()) {
            SectionTitle("Next 7 days", "${next7.size}")
            next7.groupBy { it.second.toLocalDate() }.forEach { (d, items) ->
                Text(d.format(DateTimeFormatter.ofPattern("EEEE d MMM", Locale.ENGLISH)), style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 4.dp, top = 4.dp))
                items.forEach { (t, at) -> LineRow(t, at, isNow = false, late = false, timeText = if (Today.hasTime(at)) hhmm(at) else "", full = true) { open1(t.id) } }
            }
        }
        val later = dated.filter { (_, d) -> d.toLocalDate().isAfter(today.plusDays(7)) }.sortedBy { it.second }
        val inbox = tasks.filter { it.due == null && it.priority >= 2 }.sortedByDescending { it.priority }
        if (inbox.isNotEmpty()) {
            SectionTitle("Inbox", "${inbox.size}")
            inbox.forEach { t -> TaskListRow(t, listOfNotNull(if (t.priority >= 3) "on the menu" else "standing", t.place.ifBlank { null }).joinToString(" · ")) { open1(t.id) } }
        }
        if (later.isNotEmpty()) {
            SectionTitle("Later", "${later.size}")
            later.forEach { (t, at) -> TaskListRow(t, at.format(DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH))) { open1(t.id) } }
        }
        val milestones = open.filter { it.isMilestone }
        if (milestones.isNotEmpty()) {
            SectionTitle("Milestones")
            milestones.forEach { t -> TaskListRow(t, Today.due(t, zone)?.format(DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH))) { open1(t.id) } }
        }
        val parked = tasks.filter { it.due == null && it.priority <= 1 }
        if (parked.isNotEmpty()) {
            SectionTitle("Parked", "${parked.size}")
            parked.forEach { t -> TaskListRow(t, t.place.ifBlank { null }) { open1(t.id) } }
        }
    }
    TaskSheets(sheet, data, now, onClose = { sheet = null }, open = { sheet = it })
}

/**
 * For 6 s after a task is marked done, floor done or dropped: "Undo" puts it back (2026-12-17: a weekly task ticked by mistake
 * had moved a week on and could not be found). Undo on the server restores the due date and reminders too.
 */
@Composable
internal fun UndoBar() {
    val context = LocalContext.current
    val last by TaskRepo.lastFinished.collectAsState()
    val item = last ?: return
    LaunchedEffect(item) { kotlinx.coroutines.delay(6_000); TaskRepo.clearLastFinished(item) }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp).clip(CardShape)
            .background(MaterialTheme.colorScheme.inverseSurface).padding(start = 16.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(item.label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.inverseOnSurface,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        TextButton(onClick = { TaskRepo.act(context, item.taskId, "undo"); TaskRepo.clearLastFinished(item) }) {
            Text("Undo", color = MaterialTheme.colorScheme.inversePrimary)
        }
    }
}
