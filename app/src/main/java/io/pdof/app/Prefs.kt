package io.pdof.app

import android.content.Context
import androidx.core.content.edit

/**
 * User settings. DataStore would be nicer, but PDOF has no database needs and
 * the service and the UI both read these synchronously on start.
 */
class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("pdof", Context.MODE_PRIVATE)

    var ramMb: Int
        get() = sp.getInt("ram_mb", 2048)
        set(v) = sp.edit { putInt("ram_mb", v.coerceIn(768, 6144)) }

    var cpus: Int
        get() = sp.getInt("cpus", defaultCpus())
        set(v) = sp.edit { putInt("cpus", v.coerceIn(1, 8)) }

    var dpi: Int
        get() = sp.getInt("dpi", 420)
        set(v) = sp.edit { putInt("dpi", v.coerceIn(120, 800)) }

    /** 0 = locked to the current orientation, 1..4 = Surface.ROTATION_* */
    var rotation: Int
        get() = sp.getInt("rotation", 0)
        set(v) = sp.edit { putInt("rotation", v) }

    var startOnBoot: Boolean
        get() = sp.getBoolean("start_on_boot", false)
        set(v) = sp.edit { putBoolean("start_on_boot", v) }

    var autoRestart: Boolean
        get() = sp.getBoolean("auto_restart", true)
        set(v) = sp.edit { putBoolean("auto_restart", v) }

    /** Hold a partial wake lock while the VM runs (default: yes). */
    var keepAwake: Boolean
        get() = sp.getBoolean("keep_awake", true)
        set(v) = sp.edit { putBoolean("keep_awake", v) }

    var clipboardSync: Boolean
        get() = sp.getBoolean("clipboard_sync", true)
        set(v) = sp.edit { putBoolean("clipboard_sync", v) }

    var maxFps: Int
        get() = sp.getInt("max_fps", 30)
        set(v) = sp.edit { putInt("max_fps", v.coerceIn(10, 60)) }

    var shareDownloads: Boolean
        get() = sp.getBoolean("share_downloads", true)
        set(v) = sp.edit { putBoolean("share_downloads", v) }

    var rootfsUrl: String
        get() = sp.getString("rootfs_url", DEFAULT_ROOTFS_URL) ?: DEFAULT_ROOTFS_URL
        set(v) = sp.edit { putString("rootfs_url", v.trim()) }

    val rootfsShaUrl: String
        get() = sp.getString("rootfs_sha_url", "") ?: ""

    /** The hostfs directory shown to the guest, and where diagnostics logs land. */
    fun sharedDir(context: Context): String =
        (context.getExternalFilesDir(null) ?: context.filesDir).absolutePath + "/share"

    private fun defaultCpus(): Int =
        (Runtime.getRuntime().availableProcessors() / 2).coerceIn(2, 4)

    companion object {
        const val DEFAULT_ROOTFS_URL =
            "https://github.com/whaltermc/PDOF/releases/latest/download/pdof-root.ext4"
    }
}
