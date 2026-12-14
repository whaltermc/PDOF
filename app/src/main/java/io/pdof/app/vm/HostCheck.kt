package io.pdof.app.vm

import android.content.Context
import android.os.Build
import android.system.Os
import android.system.OsConstants
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Checks the host features UML needs, before the first boot, and reports the
 * exact failing feature.
 *
 * Most checks live in libpdof-probe.so because they need real syscalls:
 * memfd_create and ptrace cannot be tested from Kotlin. The probe prints one
 * "ok <name> ..." or "fail <name> ..." line per feature; this class parses
 * them and adds the checks it can do itself.
 */
data class HostCheckResult(val name: String, val ok: Boolean, val detail: String) {
    override fun toString(): String = "${if (ok) "ok" else "FAIL"} $name: $detail"
}

object HostCheck {
    fun run(context: Context, workDir: File): List<HostCheckResult> {
        val results = mutableListOf<HostCheckResult>()
        val lib = File(context.applicationInfo.nativeLibraryDir)

        results += HostCheckResult(
            "app",
            true,
            "${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
        )
        results += HostCheckResult(
            "abi",
            Build.SUPPORTED_ABIS.contains("arm64-v8a"),
            Build.SUPPORTED_ABIS.joinToString(),
        )

        val pageSize = try {
            Os.sysconf(OsConstants._SC_PAGESIZE)
        } catch (e: Exception) {
            0L
        }
        val kernel = UmlCommand.kernelFor(pageSize)
        results += HostCheckResult(
            "pagesize",
            kernel != null,
            if (kernel != null) {
                "$pageSize bytes; $kernel ships"
            } else {
                "$pageSize bytes; only 4096 and 16384 kernels are built"
            },
        )

        val release = try {
            Os.uname().release
        } catch (e: Exception) {
            "unknown"
        }
        val versionCode = parseVersionCode(release)
        results += HostCheckResult(
            "kernel",
            versionCode >= vcode(3, 17, 0),
            "$release (memfd_create needs 3.17; this is ${if (versionCode >= vcode(3, 17, 0)) "new enough" else "too old"})",
        )

        // Binaries must be executable from the extracted native library dir.
        val supervisor = File(lib, UmlCommand.SUPERVISOR)
        val probe = File(lib, UmlCommand.PROBE)
        results += HostCheckResult(
            "binaries",
            supervisor.canExecute() && probe.canExecute() && kernel?.let { File(lib, it).canExecute() } == true,
            if (supervisor.canExecute()) "executables in ${lib.absolutePath}" else "not executable: ${lib.absolutePath}",
        )

        if (!probe.canExecute()) {
            results += HostCheckResult(
                "probe",
                false,
                "libpdof-probe.so is missing; the kernel, stub and supervisor were not built (see README: Build)",
            )
            return results
        }

        workDir.mkdirs()
        try {
            val proc = ProcessBuilder(probe.absolutePath, workDir.absolutePath)
                .redirectErrorStream(true)
                .start()
            val output = proc.inputStream.bufferedReader().readText()
            proc.waitFor(20, TimeUnit.SECONDS)
            results += parseProbe(output)
            if (results.none { it.name == "probe" }) {
                results += HostCheckResult("probe", false, "probe produced no parseable output:\n$output")
            }
        } catch (e: Exception) {
            results += HostCheckResult("probe", false, "cannot run the probe: ${e.message}")
        }
        return results
    }

    private fun parseProbe(output: String): List<HostCheckResult> =
        output.lineSequence().mapNotNull { line ->
            val parts = line.trim().split(' ', limit = 3)
            if (parts.size < 2) return@mapNotNull null
            when (parts[0]) {
                "ok" -> HostCheckResult(parts[1], true, parts.getOrElse(2) { "" })
                "fail" -> HostCheckResult(parts[1], false, parts.getOrElse(2) { "" })
                else -> null
            }
        }.toList()

    private fun parseVersionCode(release: String): Long {
        val nums = release.takeWhile { it.isDigit() || it == '.' }
            .split('.').filter { it.isNotEmpty() }.mapNotNull { it.toIntOrNull() }
        val a = nums.getOrElse(0) { 0 }
        val b = nums.getOrElse(1) { 0 }
        val c = nums.getOrElse(2) { 0 }
        return vcode(a, b, c)
    }

    private fun vcode(a: Int, b: Int, c: Int): Long = a * 65536L + b * 256L + c
}
