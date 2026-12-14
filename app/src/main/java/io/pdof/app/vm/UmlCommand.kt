/*
 * PDOF - construction of the User-Mode Linux launch. Pure: no Android types,
 * no I/O, so the guest contract is unit-testable.
 *
 * Shape (borrowed from Podroid's UML backend, GPLv2):
 *
 *   libpdof-uml.so <workdir> -- <kernel> mem=..M ncpus=.. ubd0=.. <params>
 *
 * The supervisor creates the console and serial sockets inside <workdir>,
 * opens them onto the kernel's con0/ssl0..2 channels, and execs the kernel.
 */
package io.pdof.app.vm

import java.io.File

data class UmlConfig(
    val pageSize: Long,
    val ramMb: Int,
    val cpus: Int,
    val dpi: Int,
    val extraCmdline: String = "",
    /** Host directory exposed through hostfs, or null to disable sharing. */
    val hostfsRoot: String? = null,
)

data class UmlLaunch(
    val argv: List<String>,
    val env: Map<String, String>,
    val workDir: File,
    val consoleSocket: File,
    val vncSocket: File,
    val shellSocket: File,
)

object UmlCommand {
    const val SUPERVISOR = "libpdof-uml.so"
    const val PROBE = "libpdof-probe.so"
    const val KERNEL_4K = "libpdof-uml-4k.so"
    const val KERNEL_16K = "libpdof-uml-16k.so"
    const val STUB_4K = "libpdof-stub-4k.so"
    const val STUB_16K = "libpdof-stub-16k.so"

    const val ROOT_IMAGE = "root.img"
    const val CONSOLE_LOG = "console.log"
    const val VNC_SOCKET = "vnc.sock"
    const val SHELL_SOCKET = "shell.sock"
    const val CONSOLE_SOCKET = "serial.sock"

    const val BOOT_MARKER = "PDOF_DESKTOP_READY"

    /** UML kernel for the host page size, or null when the host is unsupported. */
    fun kernelFor(pageSize: Long): String? = when (pageSize) {
        4096L -> KERNEL_4K
        16384L -> KERNEL_16K
        else -> null
    }

    fun stubFor(pageSize: Long): String? = when (pageSize) {
        4096L -> STUB_4K
        16384L -> STUB_16K
        else -> null
    }

    /**
     * @param stubFallback false when the supervisor is talking to a Linux host
     *   kernel that has UML's own stub (CI smoke test); true on Android, where
     *   the bionic-built kernel needs the shipped stub.
     */
    fun build(
        nativeLibDir: File,
        filesDir: File,
        config: UmlConfig,
        pageSize: Long = config.pageSize,
        stubFallback: Boolean = true,
    ): UmlLaunch {
        val kernelName = requireNotNull(kernelFor(pageSize)) {
            "No UML kernel for page size $pageSize (4 KiB and 16 KiB are built)"
        }
        val stubName = requireNotNull(stubFor(pageSize))

        val workDir = File(filesDir, "vm")
        val console = File(workDir, CONSOLE_SOCKET)
        val vnc = File(workDir, VNC_SOCKET)
        val shell = File(workDir, SHELL_SOCKET)

        val params = mutableListOf<String>()
        params += "mem=${config.ramMb}M"
        params += "ncpus=${config.cpus.coerceIn(1, 8)}"
        params += "seccomp=on"
        params += "ubd0=${File(filesDir, ROOT_IMAGE).absolutePath}"
        params += "root=/dev/ubda"
        params += "rootfstype=ext4"
        params += "rw"
        params += "init=/usr/lib/pdof/pdof-init"
        params += "pdof=1"
        params += "pdof.ram=${config.ramMb}"
        params += "pdof.cpus=${config.cpus}"
        params += "pdof.dpi=${config.dpi}"
        params += "hostfs=${config.hostfsRoot ?: File(filesDir, "hostfs-disabled").absolutePath}"
        val extra = config.extraCmdline.trim()
        if (extra.isNotEmpty()) params += extra.split(Regex("\\s+"))

        val argv = buildList {
            add(File(nativeLibDir, SUPERVISOR).absolutePath)
            add(workDir.absolutePath)
            add("--")
            add(File(nativeLibDir, kernelName).absolutePath)
            addAll(params)
        }

        val env = buildMap {
            put("TMPDIR", File(filesDir, "uml-tmp").absolutePath)
            put("HOME", File(filesDir, "uml-tmp").absolutePath)
            if (stubFallback) put("PDOF_UML_STUB", File(nativeLibDir, stubName).absolutePath)
        }

        return UmlLaunch(argv, env, workDir, console, vnc, shell)
    }
}
