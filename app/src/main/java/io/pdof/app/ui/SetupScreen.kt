package io.pdof.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.pdof.app.Prefs
import io.pdof.app.net.RootfsStore
import io.pdof.app.vm.HostCheckResult
import io.pdof.app.vm.Vm
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun SetupScreen(
    prefs: Prefs,
    onBack: () -> Unit,
    onRequestBatteryExemption: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val checks by Vm.hostChecks.collectAsState()
    val progress by RootfsStore.progress.collectAsState()
    var url by rememberSaveable { mutableStateOf(prefs.rootfsUrl) }
    var ram by remember { mutableStateOf(prefs.ramMb.toFloat()) }
    var cpus by remember { mutableStateOf(prefs.cpus.toFloat()) }
    var dpi by remember { mutableStateOf(prefs.dpi.toFloat()) }
    var startOnBoot by remember { mutableStateOf(prefs.startOnBoot) }
    var autoRestart by remember { mutableStateOf(prefs.autoRestart) }
    var clipboard by remember { mutableStateOf(prefs.clipboardSync) }
    var share by remember { mutableStateOf(prefs.shareDownloads) }
    var fps by remember { mutableStateOf(prefs.maxFps.toFloat()) }
    var rotation by remember { mutableStateOf(prefs.rotation) }
    var keepAwake by remember { mutableStateOf(prefs.keepAwake) }
    val installed = RootfsStore.isInstalled(context.filesDir)

    Scaffold { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onBack) { Text("Back") }
                Text("Setup", style = MaterialTheme.typography.headlineSmall)
            }

            // ── Host check ──────────────────────────────────────────────────
            Card {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Host check", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "These are the host features UML needs. The first failing line is the reason a boot cannot work.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    val list: List<HostCheckResult>? = checks
                    if (list == null) {
                        Text("Not run yet", style = MaterialTheme.typography.bodySmall)
                    } else {
                        list.forEach { c ->
                            Text(
                                "${if (c.ok) "OK" else "FAIL"}  ${c.name}: ${c.detail}",
                                style = MaterialTheme.typography.bodySmall,
                                color = if (c.ok) MaterialTheme.colorScheme.onSurface
                                else MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                    OutlinedButton(onClick = { Vm.checkHost(context) }) { Text("Run again") }
                }
            }

            // ── Root filesystem ────────────────────────────────────────────
            Card {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Root filesystem", style = MaterialTheme.typography.titleMedium)
                    Text(
                        if (installed) {
                            "Installed: ${RootfsStore.installedBytes(context.filesDir) / (1024 * 1024)} MiB"
                        } else {
                            "Not installed. The image carries Arch Linux ARM, Hyprland and the ii shell."
                        },
                        style = MaterialTheme.typography.bodySmall,
                    )
                    OutlinedTextField(
                        value = url,
                        onValueChange = { url = it },
                        label = { Text("Image URL") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                    )
                    when (val p = progress) {
                        is RootfsStore.Progress.Downloading -> {
                            val fraction = if (p.total > 0) (p.bytes.toFloat() / p.total) else 0f
                            LinearProgressIndicator(
                                progress = { fraction },
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Text(
                                "${p.bytes / (1024 * 1024)} / ${p.total / (1024 * 1024)} MiB",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        is RootfsStore.Progress.Verifying ->
                            Text("Verifying ${p.name}...", style = MaterialTheme.typography.bodySmall)
                        is RootfsStore.Progress.Failed ->
                            Text(p.message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                        else -> {}
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = {
                            prefs.rootfsUrl = url
                            scope.launch {
                                val shaUrl = url.removeSuffix(".ext4") + ".ext4.sha256"
                                val sha = RootfsStore.fetchChecksum(shaUrl)
                                RootfsStore.download(context.filesDir, url, sha)
                            }
                        }) { Text(if (installed) "Re-download" else "Download") }
                        if (installed) {
                            OutlinedButton(onClick = {
                                scope.launch(Dispatchers.IO) {
                                    RootfsStore.ensureSize(context.filesDir, 8L * 1024 * 1024 * 1024)
                                }
                            }) { Text("Grow to 8 GiB") }
                        }
                    }
                    Text(
                        "Downloads resume after a drop, and the checksum is checked when the release publishes one. " +
                            "The guest grows its filesystem on the next boot.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }

            // ── Machine settings ───────────────────────────────────────────
            Card {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Machine", style = MaterialTheme.typography.titleMedium)
                    Text("RAM: ${ram.toInt()} MB (guest swap comes from zram)", style = MaterialTheme.typography.bodySmall)
                    Slider(value = ram, onValueChange = { ram = it }, valueRange = 768f..6144f, steps = 20,
                        onValueChangeFinished = { prefs.ramMb = ram.toInt() })
                    Text("CPUs: ${cpus.toInt()}", style = MaterialTheme.typography.bodySmall)
                    Slider(value = cpus, onValueChange = { cpus = it }, valueRange = 1f..8f, steps = 6,
                        onValueChangeFinished = { prefs.cpus = cpus.toInt() })
                    Text("DPI: ${dpi.toInt()}", style = MaterialTheme.typography.bodySmall)
                    Slider(value = dpi, onValueChange = { dpi = it }, valueRange = 120f..640f, steps = 12,
                        onValueChangeFinished = { prefs.dpi = dpi.toInt() })
                    Text("Frame cap: ${fps.toInt()} fps", style = MaterialTheme.typography.bodySmall)
                    Slider(value = fps, onValueChange = { fps = it }, valueRange = 10f..60f, steps = 9,
                        onValueChangeFinished = { prefs.maxFps = fps.toInt() })
                }
            }

            // ── Display ───────────────────────────────────────────────────
            Card {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Display", style = MaterialTheme.typography.titleMedium)
                    Text("Rotation", style = MaterialTheme.typography.bodySmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(
                            0 to "Auto", 1 to "Land", 2 to "Port", 3 to "Land rev", 4 to "Port rev",
                        ).forEach { (value, label) ->
                            androidx.compose.material3.FilterChip(
                                selected = rotation == value,
                                onClick = {
                                    rotation = value
                                    prefs.rotation = value
                                    (context as? android.app.Activity)?.recreate()
                                },
                                label = { Text(label) },
                            )
                        }
                    }
                    Text(
                        "The guest desktop runs at 720x1600@30 and is scaled to fit. DPI is set under Machine.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }

            // ── Behaviour ─────────────────────────────────────────────────
            Card {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Behaviour", style = MaterialTheme.typography.titleMedium)
                    ToggleRow("Keep the CPU awake while running", keepAwake) {
                        keepAwake = it
                        prefs.keepAwake = it
                    }
                    ToggleRow("Start after phone boot", startOnBoot) {
                        startOnBoot = it
                        prefs.startOnBoot = it
                        if (it) onRequestBatteryExemption()
                    }
                    ToggleRow("Restart the VM after a crash", autoRestart) {
                        autoRestart = it
                        prefs.autoRestart = it
                    }
                    ToggleRow("Clipboard sync", clipboard) {
                        clipboard = it
                        prefs.clipboardSync = it
                    }
                    ToggleRow("Share a folder with the guest", share) {
                        share = it
                        prefs.shareDownloads = it
                    }
                    Text(
                        "Shared folder: ${prefs.sharedDir(context)}",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    if (share) {
                        Text(
                            "The guest mounts it at /mnt/pdof-share. The kernel confines hostfs to this one directory.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    OutlinedButton(onClick = onRequestBatteryExemption) {
                        Text("Allow background running")
                    }
                }
            }

            // ── Known gaps, stated where the settings are ─────────────────
            Card {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Not in this version", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Audio: the guest has ALSA and PipeWire, but UML exposes no sound card, so there is " +
                            "no guest-to-phone audio path yet.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Text(
                        "Network: the guest has loopback only. The desktop works (wayvnc and D-Bus are local), " +
                            "but the guest cannot reach the internet. See DECISIONS.md D2.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }

            Text(
                "Android 12 and later limit how many processes an app may create. UML runs one host process per " +
                    "guest process, so a heavy desktop can hit that limit. The README explains what the phone does " +
                    "and how to check it.",
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

@Composable
private fun ToggleRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium)
        Switch(checked = checked, onCheckedChange = onChange)
    }
}
