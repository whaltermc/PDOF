package io.pdof.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.pdof.app.Prefs
import io.pdof.app.diag.Diag
import io.pdof.app.vm.Vm
import io.pdof.app.vm.VmState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.ui.platform.LocalContext

@Composable
fun HomeScreen(
    prefs: Prefs,
    onOpenSetup: () -> Unit,
    onOpenDesktop: () -> Unit,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onRestart: () -> Unit,
    onShareFile: (java.io.File) -> Unit,
) {
    val context = LocalContext.current
    val state by Vm.state.collectAsState()
    val console by Vm.console.collectAsState()
    val bootMs by Vm.bootMs.collectAsState()
    val usedMb by Vm.usedMb.collectAsState()
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val lines = console.lineSequence().filter { it.isNotBlank() }.toList()

    LaunchedEffect(lines.size) {
        if (lines.isNotEmpty()) listState.scrollToItem(lines.size - 1)
    }

    Scaffold { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("PDOF", style = MaterialTheme.typography.headlineMedium)
            Text(
                "A real arm64 Linux kernel as User-Mode Linux, with the Hyprland desktop.",
                style = MaterialTheme.typography.bodyMedium,
            )

            Card {
                Column(Modifier.fillMaxWidth().padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (state.isBusy) {
                            CircularProgressIndicator(Modifier.width(18.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(12.dp))
                        }
                        Text(state.label, style = MaterialTheme.typography.titleMedium)
                    }
                    val detail = (state as? VmState.Error)?.detail
                    if (detail != null) {
                        Spacer(Modifier.height(6.dp))
                        Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                    Spacer(Modifier.height(8.dp))
                    val stats = buildString {
                        if (bootMs > 0) append("boot ${bootMs / 1000.0}s  ")
                        if (usedMb > 0) append("RAM ${usedMb} MB")
                    }
                    if (stats.isNotBlank()) {
                        Text(stats, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                when {
                    state is VmState.Running -> {
                        Button(onClick = onOpenDesktop) { Text("Desktop") }
                        OutlinedButton(onClick = onStop) { Text("Stop") }
                        OutlinedButton(onClick = onRestart) { Text("Restart") }
                    }
                    state.isBusy -> OutlinedButton(onClick = onStop) { Text("Stop") }
                    else -> {
                        Button(onClick = onStart) { Text("Start") }
                        OutlinedButton(onClick = onOpenSetup) { Text("Setup") }
                    }
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = {
                    scope.launch {
                        val file = withContext(Dispatchers.IO) {
                            Diag.export(context, prefs)
                        }
                        onShareFile(file)
                    }
                }) { Text("Export diagnostics") }
            }

            Text("Console", style = MaterialTheme.typography.titleSmall)
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .padding(8.dp),
            ) {
                items(lines.size) { i ->
                    Text(
                        lines[i],
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}
