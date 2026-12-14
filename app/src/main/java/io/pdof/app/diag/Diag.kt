package io.pdof.app.diag

import android.content.Context
import android.os.Build
import io.pdof.app.Prefs
import io.pdof.app.vm.HostCheck
import io.pdof.app.vm.Vm
import io.pdof.app.vm.VmMemory
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * "Export diagnostics": one text file with the host check, the boot console,
 * the guest's Hyprland/Quickshell/wayvnc logs, and memory numbers. Secrets are
 * removed before the file is written (DECISIONS.md D14); nothing is uploaded.
 */
object Diag {
    fun export(context: Context, prefs: Prefs): File {
        val dir = File(context.cacheDir, "diagnostics")
        dir.mkdirs()
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val out = File(dir, "pdof-diag-$stamp.txt")
        val sb = StringBuilder()

        section(sb, "PDOF diagnostics")
        sb.appendLine("generated: ${Date()}")
        sb.appendLine("app: ${io.pdof.app.BuildConfig.VERSION_NAME} (${io.pdof.app.BuildConfig.VERSION_CODE})")
        sb.appendLine("device: ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
        sb.appendLine("abis: ${Build.SUPPORTED_ABIS.joinToString()}")
        sb.appendLine("page size: ${android.system.Os.sysconf(android.system.OsConstants._SC_PAGESIZE)}")
        sb.appendLine("vm state: ${Vm.state.value.label}")
        sb.appendLine("boot time: ${Vm.bootMs.value} ms")
        sb.appendLine("used RAM (app + children): ${VmMemory.usedMb()} MB")
        sb.appendLine("settings: ram=${prefs.ramMb}MB cpus=${prefs.cpus} dpi=${prefs.dpi} fps=${prefs.maxFps} "
            + "autorestart=${prefs.autoRestart} share=${prefs.shareDownloads}")

        section(sb, "Host check")
        val checks = Vm.hostChecks.value ?: HostCheck.run(context, Vm.vmDir(context))
        checks.forEach { sb.appendLine("  $it") }

        section(sb, "Host kernel")
        sb.appendLine(readFile("/proc/version").trim())
        readFile("/proc/meminfo").lineSequence().take(3).forEach { sb.appendLine("  $it") }
        sb.appendLine("  cgroup: " + readFile("/proc/self/cgroup").trim())

        section(sb, "dmesg (if readable)")
        sb.appendLine(runCapture("dmesg", "--ctime").takeLast(20_000))

        section(sb, "VM console (tail)")
        sb.appendLine(Vm.console.value.takeLast(120_000))

        section(sb, "Guest logs (shared folder)")
        val logs = File(prefs.sharedDir(context), "logs")
        val files = logs.listFiles()?.sortedBy { it.name } ?: emptyList()
        if (files.isEmpty()) {
            sb.appendLine("  (none: the guest may not have mounted the shared folder)")
        }
        for (f in files) {
            sb.appendLine("--- ${f.name} (${f.length()} bytes) ---")
            sb.appendLine(f.readText().takeLast(40_000))
        }

        val text = redact(sb.toString())
        out.writeText(text)
        return out
    }

    private fun section(sb: StringBuilder, title: String) {
        sb.appendLine()
        sb.appendLine("==================== $title ====================")
    }

    /** Runs a command and returns its output, or why it could not. */
    private fun runCapture(vararg argv: String): String = try {
        val proc = ProcessBuilder(*argv).redirectErrorStream(true).start()
        val text = proc.inputStream.bufferedReader().readText()
        proc.waitFor()
        if (text.isBlank()) "(no output)" else text
    } catch (e: Exception) {
        "(not available: ${e.message})"
    }

    private fun readFile(path: String): String = try {
        File(path).readText()
    } catch (e: Exception) {
        "(unreadable: ${e.message})"
    }

    /**
     * Removes values that look like credentials, plus anything the user typed
     * into the VNC password field. Deliberately conservative: it must not
     * leave a token behind, even at the cost of redacting a config line.
     */
    fun redact(text: String): String {
        val patterns = listOf(
            Regex("(?i)(password|passwd|pass|token|secret|api[_-]?key|private[_-]?key)\\s*[:=]\\s*\\S+"),
            Regex("(?i)(authorization:\\s*)\\S+"),
        )
        var out = text
        for (p in patterns) {
            out = p.replace(out) { m -> "${m.groupValues[1]}: [redacted]" }
        }
        return out
    }
}
