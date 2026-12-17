package app.lockmein.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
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
 * 2026-12-17 fixes: the search field is pinned above the list and the page makes room for the keyboard; the list is a lazy
 * list with stable keys, so typing does not rebuild every row; the keyboard hides on scroll; each service row says plainly
 * what its switch means and whether the service is running, read again from Android when the page comes back.
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun AccessSwitchScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    var version by remember { mutableIntStateOf(0) }
    var search by rememberSaveable { mutableStateOf("") }
    // Read again whenever the page comes back (from Android's Accessibility settings, say).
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
    val shown = remember(search, chosen, apps) {
        apps.filter { search.isBlank() || it.label.contains(search.trim(), ignoreCase = true) || it.packageName.contains(search.trim(), ignoreCase = true) }
            .sortedWith(compareBy({ it.packageName !in chosen }, { it.label.lowercase() }))
    }
    val list = rememberLazyListState()
    LaunchedEffect(list.isScrollInProgress) { if (list.isScrollInProgress) { keyboard?.hide(); focus.clearFocus() } }

    Page("Accessibility switch", onBack, scroll = false) {
        LazyColumn(state = list, modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item(key = "info") {
                InfoCard {
                    Text("Some apps refuse to work while another app's accessibility is on", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "1. Turn on the services to switch off. 2. Pick the apps that need them off. Opening one of those apps " +
                            "switches the services off; leaving it switches them back on. Bank apps also do this during their pause.",
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (!grant) Text("Needs the adb grant the filter uses to come back on (WRITE_SECURE_SETTINGS). Without it nothing is switched.",
                        style = MaterialTheme.typography.bodyMedium, color = Palette.Attention)
                }
            }
            item(key = "h1") { Heading("1. Services to switch off") }
            if (services.isEmpty()) item(key = "none") { Note("No other app has an accessibility service.") }
            items(services, key = { "s:" + it.component }) { s ->
                Card {
                    SwitchRow(
                        s.app,
                        (if (s.tracked) "Switched off in the apps below" else "Left alone") + " · " + (if (s.on) "running now" else "not running now"),
                        s.tracked, "Switch off ${s.app} in the chosen apps",
                    ) { AccessSwitch.setTracked(context, s.component, it); version++ }
                }
            }
            item(key = "h2") { Heading(if (chosen.isEmpty()) "2. Apps that need them off" else "2. Apps that need them off (${chosen.size} chosen)") }
            stickyHeader(key = "search") {
                OutlinedTextField(
                    search, { search = it.take(40) },
                    label = { Text("Find an app") }, singleLine = true, leadingIcon = { Icon(Icons.Filled.Search, null) },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
                    modifier = Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background).padding(vertical = 4.dp),
                )
            }
            if (shown.isEmpty()) item(key = "nomatch") { Note("No app matches.") }
            items(shown, key = { "a:" + it.packageName }) { a ->
                Card {
                    SwitchRow(a.label.ifBlank { a.packageName }, if (a.packageName in chosen) "Services off while it is open" else null,
                        a.packageName in chosen, "Switch services off in ${a.label}") { AccessSwitch.setApp(context, a.packageName, it); version++ }
                }
            }
            item(key = "end") { Note("A tracked service that was not running stays off; only the ones that were running come back.") }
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
