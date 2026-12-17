package app.lockmein.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import app.lockmein.AccessSwitch
import app.lockmein.BankPauses
import app.lockmein.DeviceInventory

/**
 * Accessibility switch: other apps' accessibility services go off while chosen apps are open, and come back when you leave.
 * Two tabs (2026-12-17, after his test): Services, and Apps. On Apps the search field is fixed above the list, outside it,
 * and the list takes the room left above the keyboard, so what is typed and what it finds are both always in sight; nothing
 * hides the keyboard. Each service row says what its switch means and whether it runs now, read again when the page returns.
 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun AccessSwitchScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    var version by remember { mutableIntStateOf(0) }
    var search by rememberSaveable { mutableStateOf("") }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val obs = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) version++ }
        lifecycle.addObserver(obs)
        onDispose { lifecycle.removeObserver(obs) }
    }
    val services = remember(version) { runCatching { AccessSwitch.services(context) }.getOrDefault(emptyList()) }
    val chosen = remember(version) { AccessSwitch.apps(context) }
    val grant = remember(version) { BankPauses.canSwitchBackOn(context) }
    val apps = remember { runCatching { DeviceInventory(context).launchableApps() }.getOrDefault(emptyList()).filter { it.packageName != context.packageName } }
    // Chosen apps first, in the order they were when the page opened, so a row does not jump away under the finger when switched.
    val chosenAtOpen = remember { chosen }
    val shown = remember(search, apps) {
        apps.filter { search.isBlank() || it.label.contains(search.trim(), ignoreCase = true) || it.packageName.contains(search.trim(), ignoreCase = true) }
            .sortedWith(compareBy({ it.packageName !in chosenAtOpen }, { it.label.lowercase() }))
    }
    val tracked = services.count { it.tracked }

    Page("Accessibility switch", onBack, scroll = false) {
        Text(
            "Some apps refuse to work while another app's accessibility is on. Opening a chosen app switches the tracked services " +
                "off; leaving it switches them back on.",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (!grant) Text("Needs the adb grant the filter uses (WRITE_SECURE_SETTINGS). Without it nothing is switched.",
            style = MaterialTheme.typography.bodyMedium, color = Palette.Attention)
        androidx.compose.material3.PrimaryTabRow(selectedTabIndex = tab, containerColor = MaterialTheme.colorScheme.background) {
            androidx.compose.material3.Tab(tab == 0, { tab = 0 }, text = { Text("Services ($tracked of ${services.size} tracked)", maxLines = 1) },
                selectedContentColor = MaterialTheme.colorScheme.primary, unselectedContentColor = MaterialTheme.colorScheme.onSurfaceVariant)
            androidx.compose.material3.Tab(tab == 1, { tab = 1 }, text = { Text("Apps (${chosen.size} chosen)", maxLines = 1) },
                selectedContentColor = MaterialTheme.colorScheme.primary, unselectedContentColor = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (tab == 0) {
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (services.isEmpty()) item(key = "none") { Note("No other app has an accessibility service.") }
                items(services, key = { "s:" + it.component }) { s ->
                    Card {
                        SwitchRow(
                            s.app,
                            (if (s.tracked) "Switched off in the chosen apps" else "Left alone") + " · " + (if (s.on) "running now" else "not running now"),
                            s.tracked, "Switch off ${s.app} in the chosen apps",
                        ) { AccessSwitch.setTracked(context, s.component, it); version++ }
                    }
                }
                item(key = "end") { Note("Only services that were running come back on when you leave.") }
            }
        } else {
            OutlinedTextField(
                search, { search = it.take(40) },
                placeholder = { Text("Find an app") }, singleLine = true, leadingIcon = { Icon(Icons.Filled.Search, null) },
                trailingIcon = { if (search.isNotEmpty()) androidx.compose.material3.IconButton(onClick = { search = "" }) {
                    Icon(androidx.compose.material.icons.Icons.Filled.Clear, contentDescription = "Clear the search") } },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                modifier = Modifier.fillMaxWidth(),
            )
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (shown.isEmpty()) item(key = "nomatch") { Note("No app matches \"$search\".") }
                items(shown, key = { "a:" + it.packageName }) { a ->
                    Card {
                        SwitchRow(a.label.ifBlank { a.packageName }, if (a.packageName in chosen) "Services off while it is open" else null,
                            a.packageName in chosen, "Switch services off in ${a.label}") { AccessSwitch.setApp(context, a.packageName, it); version++ }
                    }
                }
            }
        }
    }
}

@Composable
private fun Card(content: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth().clip(CardShape).background(MaterialTheme.colorScheme.surfaceContainer)) { content() }
}

@Composable
private fun SwitchRow(title: String, sub: String?, checked: Boolean, description: String, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (sub != null) Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onChange, modifier = Modifier.semantics { contentDescription = description })
    }
}
