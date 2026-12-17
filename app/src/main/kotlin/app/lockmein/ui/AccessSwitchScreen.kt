package app.lockmein.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.lockmein.AccessSwitch
import app.lockmein.BankPauses
import app.lockmein.DeviceInventory
import kotlinx.coroutines.delay

/** Accessibility switch: other apps' accessibility services go off while chosen apps are open, and come back when you leave. */
@Composable
fun AccessSwitchScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    var version by remember { mutableIntStateOf(0) }
    var search by remember { mutableStateOf("") }
    // Services are switched on and off in Android's settings too: refreshed every few seconds while the page is open.
    LaunchedEffect(Unit) { while (true) { delay(3_000); version++ } }
    val services = remember(version) { runCatching { AccessSwitch.services(context) }.getOrDefault(emptyList()) }
    val chosen = remember(version) { AccessSwitch.apps(context) }
    val grant = remember(version) { BankPauses.canSwitchBackOn(context) }
    val apps = remember { runCatching { DeviceInventory(context).launchableApps() }.getOrDefault(emptyList()).filter { it.packageName != context.packageName } }
    Page("Accessibility switch", onBack) {
        InfoCard {
            Text("Some apps refuse to work while another app's accessibility is on", style = MaterialTheme.typography.titleMedium)
            Text(
                "Pick the services to switch off, then the apps that need them off. Opening one of those apps switches the services " +
                    "off; leaving it switches them back on. Bank apps also do this during their pause.",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (!grant) Text("Needs the adb grant the filter uses to come back on (WRITE_SECURE_SETTINGS). Without it nothing is switched.",
                style = MaterialTheme.typography.bodyMedium, color = Palette.Attention)
        }
        Heading("1. Services to switch off")
        if (services.isEmpty()) Note("No other app has an accessibility service.")
        else AppCard {
            services.forEachIndexed { i, s ->
                if (i > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                SwitchRow(s.app, (if (s.on) "On now" else "Off now") + " · " + s.component.substringAfterLast('.').substringAfterLast('/'),
                    s.tracked, "Switch off ${s.app}") { AccessSwitch.setTracked(context, s.component, it); version++ }
            }
        }
        Heading(if (chosen.isEmpty()) "2. Apps that switch them off" else "2. Apps that switch them off (${chosen.size} chosen)")
        OutlinedTextField(search, { search = it.take(40) }, label = { Text("Find an app") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        val shown = apps.filter { search.isBlank() || it.label.contains(search, ignoreCase = true) || it.packageName.contains(search, ignoreCase = true) }
            .sortedWith(compareBy({ it.packageName !in chosen }, { it.label.lowercase() }))
        AppCard {
            shown.forEachIndexed { i, a ->
                if (i > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                SwitchRow(a.label.ifBlank { a.packageName }, null, a.packageName in chosen, "Switch off services in ${a.label}") {
                    AccessSwitch.setApp(context, a.packageName, it); version++
                }
            }
        }
        Note("A tracked service that was already off stays off; only the ones that were on come back.")
    }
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
