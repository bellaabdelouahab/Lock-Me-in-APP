package app.lockmein.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.IconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.lockmein.DeviceInventory
import app.lockmein.NightBanks
import app.lockmein.TrustedClock
import app.lockmein.core.LockConfig
import app.lockmein.core.NightBank
import app.lockmein.core.NightBankConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.ZoneId

/**
 * The Saturday night bank on Home (spec of 2026-12-19): only on a bank night. Before it starts, "Use Saturday bank"; while it
 * runs, the minutes left and a way into the app; after, how it ended. Nothing on any other night.
 */
@Composable
fun NightBankCard(config: LockConfig) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var tick by remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) { while (true) { delay(10_000); tick++ } }
    val now = remember(tick) { TrustedClock(context).now() }
    val zone = ZoneId.systemDefault()
    val night = NightBank.nightAt(config, zone, now) ?: return
    val state = remember(tick) { NightBanks.state(context) }?.takeIf { it.night == night.date.toString() }
    val names = remember(config) { config.nightBank.apps.joinToString(", ") { DeviceInventory(context).label(it).ifBlank { it } } }
    var busy by remember { mutableStateOf(false) }
    var said by remember { mutableStateOf<String?>(null) }
    val end = config.nightBank.hardEnd
    TintedCard(Modifier, Color.Unspecified, quiet = true, padding = 16.dp) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Saturday bank", style = MaterialTheme.typography.titleMedium)
            when {
                state == null -> {
                    Text(
                        "${config.nightBank.minutes} min of $names until $end, counted only while it is on screen. Unused minutes are lost at $end.",
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    PrimaryButton(
                        label = if (busy) "Opening..." else "Use Saturday bank",
                        onClick = {
                            busy = true
                            scope.launch {
                                said = withContext(Dispatchers.IO) { NightBanks.start(context) }
                                busy = false; tick++
                            }
                        },
                        modifier = Modifier.fillMaxWidth().height(44.dp),
                    )
                }
                !state.ended -> {
                    Text(
                        "${NightBank.minutesLeft(config, state)} min left, until $end at the latest. Counting " +
                            (if (state.inFront) "now." else "only while $names is open."),
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    TextButton(onClick = {
                        config.nightBank.apps.firstNotNullOfOrNull { context.packageManager.getLaunchIntentForPackage(it) }
                            ?.let { runCatching { context.startActivity(it) } }
                    }) { Text("Open $names") }
                }
                else -> Text(
                    if (state.endReason == NightBank.EXHAUSTED) "Saturday bank used. Closed for the night." else "Saturday bank ended at $end. Closed for the night.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            said?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }
}

/** Settings, "Saturday night bank": on or off, minutes, hard end, nights and apps. Looser is a request; stricter is at once. */
@Composable
fun NightBankDialog(current: LockConfig, onDismiss: () -> Unit, onSave: (LockConfig) -> Unit) {
    val context = LocalContext.current
    val b = current.nightBank
    var enabled by remember { mutableStateOf(b.enabled) }
    var minutes by remember { mutableStateOf(b.minutes.toString()) }
    var hardEnd by remember { mutableStateOf(b.hardEnd) }
    var days by remember { mutableStateOf(b.days) }
    var apps by remember { mutableStateOf(b.apps) }
    var picking by remember { mutableStateOf(false) }
    val inventory = remember { DeviceInventory(context) }
    val updated = current.copy(nightBank = NightBankConfig(enabled, days, minutes.toIntOrNull() ?: -1, apps, hardEnd, b.warnAtMinutesLeft))
    val problem = NightBank.problems(updated).firstOrNull()
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = CardShape,
        containerColor = MaterialTheme.colorScheme.surfaceVariant,
        title = { Text("Saturday night bank", style = MaterialTheme.typography.titleMedium) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "After the night starts (${current.nightStart}), a few minutes of chosen apps, counted only while one is on screen. " +
                        "Turning it on, more minutes, a later end, more nights or apps wait for the change gate; the reverse is at once.",
                    style = MaterialTheme.typography.bodySmall,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("On", Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                    Switch(checked = enabled, onCheckedChange = { enabled = it })
                }
                OutlinedTextField(
                    minutes, { minutes = it.filter(Char::isDigit).take(3) }, label = { Text("Minutes") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done), modifier = Modifier.fillMaxWidth(),
                )
                TimeField("Hard end", hardEnd, hint = "Everything closes here, whatever is left") { hardEnd = it }
                Text("Nights (the evening it starts):", style = MaterialTheme.typography.bodySmall)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    NightBank.DAYS.forEach { d ->
                        FilterChip(
                            selected = d in days,
                            onClick = { days = if (d in days) days - d else NightBank.DAYS.filter { it in days || it == d } },
                            label = { Text(d.take(1)) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
                Text("Apps:", style = MaterialTheme.typography.bodySmall)
                apps.forEach { pkg ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(inventory.label(pkg).ifBlank { pkg }, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                        IconButton(onClick = { apps = apps - pkg }) { Icon(Icons.Filled.Close, contentDescription = "Remove") }
                    }
                }
                TextButton(onClick = { picking = true }) { Text("Add an app") }
                Text("Never allowed: browsers, video players, galleries, YouTube, Instagram, Facebook, TikTok, Telegram, Claude, window apps.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                problem?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Palette.Closed) }
            }
        },
        confirmButton = { TextButton(onClick = { onDismiss(); onSave(updated) }, enabled = problem == null && updated != current) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
    if (picking) {
        val refused = remember { NightBanks.deviceRefused(context) }
        val choices = remember { inventory.launchableApps().filter { it.packageName !in apps && NightBank.refused(it.packageName, current, refused) == null } }
        AppPicker(choices, onDismiss = { picking = false }) { apps = apps + it.packageName; picking = false }
    }
}
