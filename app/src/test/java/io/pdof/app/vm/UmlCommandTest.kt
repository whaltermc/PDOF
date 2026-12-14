package io.pdof.app.vm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class UmlCommandTest {
    private val lib = File("/data/app/lib/arm64")
    private val files = File("/data/user/0/io.pdof.app/files")

    private fun build(config: UmlConfig, stubFallback: Boolean = true) =
        UmlCommand.build(lib, files, config, stubFallback = stubFallback)

    @Test
    fun kernelAndStubFollowHostPageSize() {
        assertEquals("libpdof-uml-4k.so", UmlCommand.kernelFor(4096))
        assertEquals("libpdof-uml-16k.so", UmlCommand.kernelFor(16384))
        assertEquals("libpdof-stub-16k.so", UmlCommand.stubFor(16384))
        assertNull(UmlCommand.kernelFor(8192))
        assertThrows(IllegalArgumentException::class.java) {
            build(UmlConfig(pageSize = 8192, ramMb = 1024, cpus = 2, dpi = 400))
        }
    }

    @Test
    fun argvCarriesTheGuestContract() {
        val launch = build(
            UmlConfig(pageSize = 4096, ramMb = 1536, cpus = 3, dpi = 420, hostfsRoot = "/sdcard/share"),
        )
        val argv = launch.argv
        assertEquals("$lib/libpdof-uml.so", argv[0])
        assertEquals("${files.path}/vm", argv[1])
        assertEquals("--", argv[2])
        assertEquals("$lib/libpdof-uml-4k.so", argv[3])
        assertTrue(argv.contains("mem=1536M"))
        assertTrue(argv.contains("ncpus=3"))
        assertTrue(argv.contains("ubd0=${files.path}/root.img"))
        assertTrue(argv.contains("init=/usr/lib/pdof/pdof-init"))
        assertTrue(argv.contains("pdof.dpi=420"))
        assertTrue(argv.contains("hostfs=/sdcard/share"))
        // The hostfs root is last so a user-supplied hostfs= cannot replace it.
        assertEquals("hostfs=/sdcard/share", argv.last())
    }

    @Test
    fun sharingOffPointsHostfsAtAMissingPath() {
        val launch = build(UmlConfig(pageSize = 4096, ramMb = 1024, cpus = 2, dpi = 400))
        assertEquals("hostfs=${files.path}/hostfs-disabled", launch.argv.last())
    }

    @Test
    fun envStubOnlyOnAndroid() {
        val onAndroid = build(UmlConfig(pageSize = 4096, ramMb = 1024, cpus = 2, dpi = 400))
        assertEquals("$lib/libpdof-stub-4k.so", onAndroid.env["PDOF_UML_STUB"])
        val onLinux = build(UmlConfig(pageSize = 4096, ramMb = 1024, cpus = 2, dpi = 400), stubFallback = false)
        assertFalse(onLinux.env.containsKey("PDOF_UML_STUB"))
        assertEquals("${files.path}/uml-tmp", onLinux.env["TMPDIR"])
    }

    @Test
    fun cpusAreClamped() {
        val launch = build(UmlConfig(pageSize = 4096, ramMb = 1024, cpus = 99, dpi = 400))
        assertTrue(launch.argv.contains("ncpus=8"))
    }
}
