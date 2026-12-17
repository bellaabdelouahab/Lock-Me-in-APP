package app.lockmein.ui

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.lockmein.TaskRepo
import app.lockmein.core.DayData
import app.lockmein.core.DayTask
import app.lockmein.core.Today
import java.time.LocalTime
import java.time.ZonedDateTime

/** Shared pieces of the task screens (Today, Routines, Plan): rows, the NOW card, the sheets. */

fun hhmm(t: LocalTime): String = "%02d:%02d".format(t.hour, t.minute)
fun hhmm(t: ZonedDateTime): String = hhmm(t.toLocalTime())

/** What sheet is open on a task screen. */
sealed interface TaskSheet {
    data class Details(val id: Long) : TaskSheet
    data class NewTime(val id: Long) : TaskSheet
    data class NotNow(val id: Long) : TaskSheet
    data class Drop(val id: Long) : TaskSheet
    data class Add(val title: String = "", val inbox: Boolean = false, val pickId: Long? = null) : TaskSheet
}

@Composable
fun SectionTitle(text: String, count: String? = null) {
    Row(
        Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, top = 14.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text.uppercase(), style = MaterialTheme.typography.labelMedium.copy(letterSpacing = 1.2.sp),
            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
        if (count != null) Text(count, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/**
 * The one bright surface of the app: what to do at this minute, readable at a glance (2026-12-17 redesign).
 * - Short name big, then the full action in words: the "what" and the "when/where" make the plan (implementation intentions).
 * - One primary answer, Done, full width; the others smaller and equal underneath, so there is one obvious tap (fewer choices).
 */
@Composable
fun NowCard(item: Today.NowItem, now: ZonedDateTime, started: Boolean, floorDone: Boolean, onOpen: () -> Unit, onStart: () -> Unit,
            onFloor: () -> Unit, onDone: () -> Unit, onNotNow: () -> Unit) {
    val t = item.task
    val fired = item.kind == Today.NowKind.FIRED || item.at?.isAfter(now) == false
    val short = Today.shortTitle(t)
    val detail = when {
        t.title.contains(':') -> t.title.substringAfter(':').trim()
        t.title.trim().startsWith(short) -> t.title.trim().removePrefix(short).trimStart(',', ';', '-', ' ', '.')
        t.title.trim() != short -> t.title.trim()
        else -> ""
    }.replaceFirstChar { it.uppercase() }
    val tag = when {
        t.isAnchor && started -> "ANCHOR · ON IT"
        t.isAnchor -> "ANCHOR"
        started -> "ON IT"
        fired -> "STILL ON IT?"
        else -> "NOW"
    }
    val whenText = item.at?.let { at ->
        val mins = java.time.Duration.between(at, now).toMinutes()
        when {
            mins >= 1 -> "${hhmm(at)} · ${ago(mins)} ago"
            mins <= -1 -> "${hhmm(at)} · in ${ago(-mins)}"
            else -> "${hhmm(at)} · now"
        }
    }
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(28.dp))
            .background(Brush.linearGradient(listOf(Palette.NowStart, Palette.NowEnd)))
            .clickable(onClick = onOpen)
            .semantics { contentDescription = "Now: $short" }
            .padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(
                Modifier.clip(PillShape).background(Color.White.copy(alpha = 0.18f)).padding(horizontal = 10.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (t.isAnchor) Icon(Icons.Filled.Flag, null, tint = Color.White, modifier = Modifier.size(14.dp))
                if (t.isAnchor) Spacer(Modifier.width(5.dp))
                Text(tag, color = Color.White, style = MaterialTheme.typography.labelMedium.copy(letterSpacing = 1.2.sp, fontWeight = FontWeight.SemiBold))
            }
            Spacer(Modifier.weight(1f))
            whenText?.let { Text(it, color = Color.White.copy(alpha = 0.92f), style = MaterialTheme.typography.labelLarge) }
        }
        Text(short, color = Color.White, style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Bold),
            maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (detail.isNotBlank()) Text(detail, color = Color.White.copy(alpha = 0.92f), style = MaterialTheme.typography.bodyLarge,
            maxLines = 3, overflow = TextOverflow.Ellipsis)
        val facts = listOfNotNull(
            t.why?.ifBlank { null }?.let { "For $it" },
            t.place.ifBlank { null }?.replaceFirstChar { it.uppercase() },
            t.floor.ifBlank { null }?.let { if (floorDone) "Floor done" else "Floor: $it" },
        )
        if (facts.isNotEmpty()) Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Color.White.copy(alpha = 0.14f))
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            facts.forEach { Text(it, color = Color.White, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis) }
        }
        Spacer(Modifier.height(2.dp))
        NowButton("Done", Modifier.fillMaxWidth(), main = true, onClick = onDone)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            if (!started) NowButton(if (fired) "On it" else "Start", Modifier.weight(1f), onClick = onStart)
            if (t.floor.isNotBlank() && !floorDone) NowButton("Floor done", Modifier.weight(1f), onClick = onFloor)
            NowButton("Not now", Modifier.weight(1f), onClick = onNotNow)
        }
    }
}

private fun ago(mins: Long): String = if (mins < 60) "$mins min" else "${mins / 60} h${if (mins % 60 >= 5) " ${mins % 60}" else ""}"

@Composable
private fun NowButton(label: String, modifier: Modifier, main: Boolean = false, onClick: () -> Unit) {
    Row(
        modifier
            .heightIn(min = if (main) 54.dp else 44.dp)
            .clip(PillShape)
            .background(if (main) Color.White else Color.White.copy(alpha = 0.18f))
            .clickable(onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (main) Icon(Icons.Filled.Check, null, tint = Palette.NowStart, modifier = Modifier.size(20.dp))
        if (main) Spacer(Modifier.width(8.dp))
        Text(label, color = if (main) Palette.NowStart else Color.White,
            style = if (main) MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold) else MaterialTheme.typography.labelLarge,
            maxLines = 1, softWrap = false)
    }
}

/** One line of the day: time, flag for the anchor, short title, place. */
@Composable
fun LineRow(t: DayTask, at: ZonedDateTime?, isNow: Boolean, late: Boolean, timeText: String? = null, full: Boolean = false, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .clip(CardShape)
            .background(if (isNow) scheme.primaryContainer.copy(alpha = 0.55f) else scheme.surfaceContainer)
            .then(if (isNow) Modifier.border(1.dp, scheme.primary.copy(alpha = 0.6f), CardShape) else Modifier)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(timeText ?: at?.let(::hhmm) ?: "", style = MaterialTheme.typography.titleSmall,
            color = if (late) scheme.onSurfaceVariant.copy(alpha = 0.6f) else if (isNow) scheme.primary else scheme.onSurfaceVariant,
            modifier = Modifier.width(52.dp))
        if (t.isAnchor) Icon(Icons.Filled.Flag, "Anchor", tint = scheme.primary, modifier = Modifier.size(16.dp).padding(end = 2.dp))
        if (t.isAnchor) Spacer(Modifier.width(6.dp))
        Text(if (full) t.title else Today.shortTitle(t), style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
            color = if (late) scheme.onSurfaceVariant else scheme.onSurface, modifier = Modifier.weight(1f))
        val trail = if (late) "late" else t.place
        if (trail.isNotBlank()) Text(trail, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 8.dp))
    }
}

/** A grey row: a prayer, work hours. Not tappable. */
@Composable
fun ContextLine(at: LocalTime, label: String) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(hhmm(at), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
            modifier = Modifier.width(52.dp))
        Box(Modifier.size(5.dp).clip(CircleShape).background(MaterialTheme.colorScheme.outline))
        Spacer(Modifier.width(10.dp))
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f))
    }
}

/** An item left from an earlier day, one compact row: the round check is the one tap; New time and Drop sit behind the menu. */
@Composable
fun DecisionCard(t: DayTask, was: String, onOpen: () -> Unit, onDone: () -> Unit, onNewTime: () -> Unit, onDrop: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    var menu by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().clip(CardShape).background(scheme.surfaceContainer).clickable(onClick = onOpen)
            .padding(start = 8.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onDone, modifier = Modifier.semantics { contentDescription = "Done: ${t.title}" }) {
            Box(Modifier.size(26.dp).clip(CircleShape).border(2.dp, scheme.primary, CircleShape), contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.Check, null, tint = scheme.primary.copy(alpha = 0.35f), modifier = Modifier.size(16.dp))
            }
        }
        Column(Modifier.weight(1f).padding(start = 4.dp)) {
            Text(t.title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(was, style = MaterialTheme.typography.bodySmall, color = Palette.Closed)
        }
        Box {
            IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, "More for ${t.title}", tint = scheme.onSurfaceVariant) }
            androidx.compose.material3.DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                androidx.compose.material3.DropdownMenuItem(text = { Text("New time") }, onClick = { menu = false; onNewTime() })
                androidx.compose.material3.DropdownMenuItem(text = { Text("Drop") }, onClick = { menu = false; onDrop() })
            }
        }
    }
}

/** Seven days, two dots each: in bed by 22:00 (from the phone) and the anchor done or its floor (decisions O8, week strip). */
@Composable
fun WeekStrip(data: DayData, objectives: List<DayTask>) {
    val scheme = MaterialTheme.colorScheme
    val today = data.date
    Column(
        Modifier.fillMaxWidth().clip(CardShape).background(scheme.surfaceContainer).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(Modifier.fillMaxWidth()) {
            Spacer(Modifier.width(56.dp))
            data.week.days.forEach { d ->
                val name = runCatching { java.time.LocalDate.parse(d).dayOfWeek.getDisplayName(java.time.format.TextStyle.NARROW, java.util.Locale.ENGLISH) }.getOrDefault("")
                Text(name, style = MaterialTheme.typography.labelMedium, modifier = Modifier.weight(1f), textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    color = if (d == today) scheme.primary else scheme.onSurfaceVariant)
            }
        }
        @Composable
        fun DotRow(label: String, values: Map<String, Boolean>) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(label, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant, modifier = Modifier.width(56.dp))
                data.week.days.forEach { d ->
                    Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                        val v = values[d]
                        val future = d > today
                        Box(
                            Modifier.size(12.dp).clip(CircleShape)
                                .background(when { v == true -> scheme.primary; future || d == today -> Color.Transparent; else -> Palette.Closed.copy(alpha = 0.25f) })
                                .border(1.dp, if (v == true) scheme.primary else scheme.outline, CircleShape),
                        )
                    }
                }
            }
        }
        DotRow("Bed", data.week.bed)
        DotRow("Anchor", data.week.anchor)
        val bed = data.week.bed.values.count { it }
        val anchor = data.week.anchor.values.count { it }
        Text("In bed $bed of ${data.week.days.count { it < today }} · anchor $anchor", style = MaterialTheme.typography.bodySmall,
            color = scheme.onSurfaceVariant)
        objectives.sortedBy { it.title }.forEach { o ->
            Text(o.title, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** "Add to my day" / "Add a task": a field and a round button. */
@Composable
fun QuickAdd(placeholder: String, onAdd: (String) -> Unit) {
    var text by remember { mutableStateOf("") }
    val scheme = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().clip(PillShape).background(scheme.surfaceContainer).padding(start = 18.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        androidx.compose.foundation.text.BasicTextField(
            value = text,
            onValueChange = { text = it.take(250) },
            singleLine = true,
            textStyle = MaterialTheme.typography.bodyLarge.copy(color = scheme.onSurface),
            cursorBrush = androidx.compose.ui.graphics.SolidColor(scheme.primary),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done, capitalization = androidx.compose.ui.text.input.KeyboardCapitalization.Sentences),
            keyboardActions = KeyboardActions(onDone = { if (text.isNotBlank()) { onAdd(text.trim()); text = "" } }),
            modifier = Modifier.weight(1f).semantics { contentDescription = placeholder },
            decorationBox = { inner ->
                if (text.isEmpty()) Text(placeholder, style = MaterialTheme.typography.bodyLarge, color = scheme.onSurfaceVariant)
                inner()
            },
        )
        IconButton(
            onClick = { if (text.isNotBlank()) { onAdd(text.trim()); text = "" } },
            modifier = Modifier.size(44.dp).clip(CircleShape).background(scheme.primary),
        ) { Icon(Icons.Filled.Add, "Add", tint = scheme.onPrimary) }
    }
}

/** A plain task row for lists (Plan, Suggested): title, a quiet line under it, an optional action. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun TaskListRow(t: DayTask, sub: String?, action: String? = null, onAction: (() -> Unit)? = null, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().clip(CardShape).background(scheme.surfaceContainer).clickable(onClick = onClick)
            .padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(t.title, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (!sub.isNullOrBlank()) Text(sub, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant, maxLines = 1,
                overflow = TextOverflow.Ellipsis)
        }
        if (action != null && onAction != null) TextButton(onClick = onAction) { Text(action) }
    }
}

// --------------------------------------------------------------------------------------------------------------- sheets

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun TaskSheets(sheet: TaskSheet?, data: DayData?, now: ZonedDateTime, onClose: () -> Unit, open: (TaskSheet) -> Unit) {
    if (sheet == null || data == null) return
    val context = LocalContext.current
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val task = when (sheet) {
        is TaskSheet.Details -> data.tasks.firstOrNull { it.id == sheet.id }
        is TaskSheet.NewTime -> data.tasks.firstOrNull { it.id == sheet.id }
        is TaskSheet.NotNow -> data.tasks.firstOrNull { it.id == sheet.id }
        is TaskSheet.Drop -> data.tasks.firstOrNull { it.id == sheet.id }
        is TaskSheet.Add -> sheet.pickId?.let { id -> data.tasks.firstOrNull { it.id == id } }
    }
    if (sheet !is TaskSheet.Add && task == null) { androidx.compose.runtime.LaunchedEffect(sheet) { onClose() }; return }
    val plan = remember(data, now) { Today.plan(data, now) }
    val slots = remember(plan, now) { Today.freeSlots(plan.line.map { it.second }, now) }
    ModalBottomSheet(onDismissRequest = onClose, sheetState = state, containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
        // Scrolls, and rises above the keyboard: the field being typed in and the Save under it stay in sight (2026-12-17).
        Column(Modifier.fillMaxWidth().imePadding().verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            when (sheet) {
                is TaskSheet.Details -> DetailsSheet(task!!, data, now, onClose, open)
                is TaskSheet.NewTime -> {
                    Text("New time today", style = MaterialTheme.typography.titleLarge)
                    Text(Today.shortTitle(task!!), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    TimePick(slots) { time -> TaskRepo.act(context, task.id, "retime", time = time); onClose() }
                }
                is TaskSheet.NotNow -> NotNowSheet(task!!, slots, onClose, open)
                is TaskSheet.Drop -> {
                    var why by remember { mutableStateOf("") }
                    Text("Drop it", style = MaterialTheme.typography.titleLarge)
                    Text(Today.shortTitle(task!!), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    OutlinedTextField(why, { why = it.take(200) }, label = { Text("Why drop it? One line") }, singleLine = true, modifier = Modifier.fillMaxWidth(), keyboardOptions = sentences)
                    Note(if (task.isDaily) "A daily item is skipped for today only." else "It is marked done with this note. Nothing is deleted.")
                    PrimaryButton("Drop it", enabled = why.isNotBlank()) { TaskRepo.act(context, task.id, "drop", words = why.trim()); onClose() }
                }
                is TaskSheet.Add -> AddSheet(sheet, task, slots, onClose)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TimePick(slots: List<LocalTime>, label: String = "Move to", onPick: (String) -> Unit) {
    // Always something to tap (fixed 2026-12-17: at 20:40 there were no free slots and the typed field took "58478"):
    // in 15, 30, 60 and 120 minutes, rounded up to 5, then the day's free slots; any other time from Android's clock picker.
    val now = remember { TaskRepo.now().toLocalTime() }
    val quick = remember(now) {
        listOf(15L, 30L, 60L, 120L).mapNotNull { m ->
            val t = now.plusMinutes(m).let { it.withMinute(0).plusMinutes(((it.minute + 4) / 5 * 5).toLong()).withSecond(0).withNano(0) }
            if (t.isAfter(now) && t.isBefore(LocalTime.of(23, 56))) t to (if (m < 60) "in $m min" else "in ${m / 60} h") else null
        }
    }
    val choices = remember(quick, slots) {
        (quick + slots.filter { s -> s.isAfter(now) && quick.none { it.first == s } }.map { it to null }).distinctBy { it.first }.sortedBy { it.first }
    }
    var picked by remember { mutableStateOf(choices.firstOrNull()?.first) }
    var clock by remember { mutableStateOf(false) }
    Text("It will ring then.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        choices.forEach { (t, hint) ->
            val on = picked == t
            Text(if (hint != null) "${hhmm(t)} · $hint" else hhmm(t), style = MaterialTheme.typography.labelLarge,
                color = if (on) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.clip(PillShape).background(if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHigh)
                    .clickable { picked = t }.padding(horizontal = 14.dp, vertical = 10.dp))
        }
        val custom = picked != null && choices.none { it.first == picked }
        Text(if (custom) "${hhmm(picked!!)} · change" else "Another time…", style = MaterialTheme.typography.labelLarge,
            color = if (custom) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.primary,
            modifier = Modifier.clip(PillShape).background(if (custom) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHigh)
                .clickable { clock = true }.padding(horizontal = 14.dp, vertical = 10.dp))
    }
    if (clock) ClockDialog(picked ?: now.plusHours(1).withMinute(0), onDismiss = { clock = false }) { picked = it; clock = false }
    PrimaryButton(picked?.let { "$label ${hhmm(it)}" } ?: "Pick a time", enabled = picked != null) { picked?.let { onPick(hhmm(it)) } }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NotNowSheet(task: DayTask, slots: List<LocalTime>, onClose: () -> Unit, open: (TaskSheet) -> Unit) {
    // 2026-12-17, after his test: the reason is optional and never decides the time; "when" is its own question (a time later
    // today, or tomorrow at the same time); not wanting it any more is a Drop, not a Not now.
    val context = LocalContext.current
    var reason by remember { mutableStateOf<String?>(null) }
    var words by remember { mutableStateOf("") }
    val reasons = listOf("no_time" to "No time now", "blocked" to "Blocked", "other" to "Other")
    Text("Not now", style = MaterialTheme.typography.titleLarge)
    Text(Today.shortTitle(task), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Text("Why? (optional)", style = MaterialTheme.typography.titleSmall)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        reasons.forEach { (key, label) ->
            val on = reason == key
            Text(label, style = MaterialTheme.typography.labelLarge,
                color = if (on) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.clip(PillShape).background(if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHigh)
                    .clickable { reason = if (on) null else key }.padding(horizontal = 14.dp, vertical = 10.dp))
        }
    }
    if (reason != null) OutlinedTextField(words, { words = it.take(300) },
        label = { Text(if (reason == "other") "In your words" else "In your words (optional)") }, modifier = Modifier.fillMaxWidth(), keyboardOptions = sentences)
    val ok = reason != "other" || words.isNotBlank()
    if (!ok) { Note("Write a few words for Other."); return }
    Text("When then?", style = MaterialTheme.typography.titleSmall)
    TimePick(slots, "Ring me at") { time ->
        TaskRepo.act(context, task.id, "not_now", reason = reason, words = words.ifBlank { null }, time = time); onClose()
    }
    SecondaryButton(if (task.isDaily) "Skip it today" else "Tomorrow, same time", onClick = {
        TaskRepo.act(context, task.id, "not_now", reason = reason ?: "not_today", words = words.ifBlank { null }, tomorrow = true); onClose()
    })
    if (!task.isDaily) TextButton(onClick = { open(TaskSheet.Drop(task.id)) }) {
        Text("I don't want it any more: drop it", color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AddSheet(sheet: TaskSheet.Add, pick: DayTask?, slots: List<LocalTime>, onClose: () -> Unit) {
    val context = LocalContext.current
    var title by remember { mutableStateOf(pick?.title ?: sheet.title) }
    var place by remember { mutableStateOf(pick?.place ?: "") }
    Text(if (pick != null) "Add to my day" else if (sheet.inbox) "Add a task" else "Add to my day", style = MaterialTheme.typography.titleLarge)
    if (pick == null) OutlinedTextField(title, { title = it.take(250) }, label = { Text("What") }, singleLine = true, modifier = Modifier.fillMaxWidth(), keyboardOptions = sentences)
    else Text(pick.title, style = MaterialTheme.typography.bodyLarge)
    if (pick == null) PlaceChips(place) { place = it }
    if (sheet.inbox) {
        PrimaryButton("Add to the inbox", enabled = title.isNotBlank()) { TaskRepo.add(context, title.trim(), null, inbox = true, place.ifBlank { null }); onClose() }
    } else {
        TimePick(slots, "Add at") { time ->
            if (pick != null) TaskRepo.act(context, pick.id, "retime", time = time)
            else if (title.isNotBlank()) TaskRepo.add(context, title.trim(), time, inbox = false, place.ifBlank { null })
            onClose()
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PlaceChips(place: String, onPick: (String) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Today.PLACES.forEach { p ->
            val on = place == p
            Text(p, style = MaterialTheme.typography.labelLarge,
                color = if (on) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.clip(PillShape).background(if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHigh)
                    .clickable { onPick(if (on) "" else p) }.padding(horizontal = 14.dp, vertical = 9.dp))
        }
    }
}

@Composable
private fun DetailsSheet(task: DayTask, data: DayData, now: ZonedDateTime, onClose: () -> Unit, open: (TaskSheet) -> Unit) {
    val context = LocalContext.current
    var title by remember(task.id) { mutableStateOf(task.title) }
    val notesShown = remember(task.id, task.notes) { task.notes.replace(Regex("<[^>]+>"), "\n").replace(Regex("\n{3,}"), "\n\n").trim() }
    var notes by remember(task.id) { mutableStateOf(notesShown) }
    var floor by remember(task.id) { mutableStateOf(task.floor) }
    var place by remember(task.id) { mutableStateOf(task.place) }
    var insist by remember(task.id) { mutableStateOf(task.insist) }
    val zone = now.zone
    val due = Today.due(task, zone)
    val kind = when { task.isAnchor -> "Anchor"; task.isDaily -> "Daily item"; task.isObjective -> "Objective"; task.isMilestone -> "Milestone"; else -> "Task" }
    Text(kind.uppercase(), style = MaterialTheme.typography.labelMedium.copy(letterSpacing = 1.2.sp), color = MaterialTheme.colorScheme.primary)
    OutlinedTextField(title, { title = it.take(250) }, label = { Text("Title") }, modifier = Modifier.fillMaxWidth(), keyboardOptions = sentences)
    Text(
        due?.let { if (Today.hasTime(it)) "${it.toLocalDate()} at ${hhmm(it)}" else "${it.toLocalDate()}, no time" } ?: "No date",
        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    if (task.isDaily) {
        val last = (1..7).map { now.toLocalDate().minusDays(it.toLong()).toString() }.reversed()
        Text("Last 7 days: " + last.joinToString(" ") { d ->
            when (Today.dailyState(data, task.id, d)) { "done" -> "●"; "floor" -> "◐"; "missed" -> "○"; "skipped" -> "–"; else -> "·" }
        }, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    PlaceChips(place) { place = it }
    OutlinedTextField(floor, { floor = it.take(120) }, label = { Text("Floor (the 10-minute version)") }, singleLine = true, modifier = Modifier.fillMaxWidth(), keyboardOptions = sentences)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Full-screen prompt", style = MaterialTheme.typography.bodyLarge)
            Text("Asks over any app in its window, like the anchor.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        // The anchor and bedtime always ask (the prompt's own rule): the switch shows it and cannot turn it off.
        Switch(insist || task.isAnchor || task.bedtime, { insist = it }, enabled = !task.isAnchor && !task.bedtime)
    }
    OutlinedTextField(notes, { notes = it.take(4000) }, label = { Text("Notes") }, minLines = 2, maxLines = 6, modifier = Modifier.fillMaxWidth(), keyboardOptions = sentences)
    // Notes were editable but never sent before 2026-12-17: now they are saved like the rest.
    val changed = title != task.title || floor != task.floor || place != task.place || insist != task.insist || notes.trim() != notesShown
    if (changed) PrimaryButton("Save") {
        TaskRepo.edit(context, task.id, buildMap {
            if (title != task.title && title.isNotBlank()) put("title", title.trim())
            if (floor != task.floor) put("floor", floor.trim())
            if (place != task.place) put("place", place)
            if (insist != task.insist) put("insist", insist)
            if (notes.trim() != notesShown) put("notes", notes.trim())
        })
        onClose()
    }
    if (!task.isObjective && !task.isMilestone) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SecondaryButton("Done", onClick = { TaskRepo.act(context, task.id, "done"); onClose() }, modifier = Modifier.weight(1f).height(48.dp))
            if (task.floor.isNotBlank()) SecondaryButton("Floor done", onClick = { TaskRepo.act(context, task.id, "floor_done"); onClose() },
                modifier = Modifier.weight(1f).height(48.dp))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextButton(onClick = { open(TaskSheet.NewTime(task.id)) }) { Text("New time") }
            TextButton(onClick = { open(TaskSheet.NotNow(task.id)) }) { Text("Not now") }
            TextButton(onClick = { open(TaskSheet.Drop(task.id)) }) { Text("Drop", color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }
}

@Composable
fun ArrowLink(text: String, onClick: () -> Unit) {
    Row(Modifier.clip(PillShape).clickable(onClick = onClick).padding(horizontal = 8.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.width(4.dp))
        Icon(Icons.AutoMirrored.Filled.ArrowForward, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(16.dp))
    }
}

@OptIn(ExperimentalFoundationApi::class)
fun Modifier.longPress(onLong: () -> Unit): Modifier = this.combinedClickable(onClick = {}, onLongClick = onLong)

/** Task words start with a capital, like a sentence. */
private val sentences = KeyboardOptions(capitalization = androidx.compose.ui.text.input.KeyboardCapitalization.Sentences)
