package io.pdof.app.net

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Downloads the root filesystem image with HTTP range resume, verifies its
 * SHA-256, then moves it into place. The image is 1.5-2.5 GiB, so a phone
 * network drops it regularly; resuming is not optional.
 */
object RootfsStore {
    private const val TAG = "PdofRootfs"

    sealed interface Progress {
        data object Idle : Progress
        data class Downloading(val bytes: Long, val total: Long) : Progress
        data class Verifying(val name: String) : Progress
        data object Ready : Progress
        data class Failed(val message: String, val resumable: Boolean) : Progress
    }

    private val _progress = MutableStateFlow<Progress>(Progress.Idle)
    val progress: StateFlow<Progress> = _progress.asStateFlow()

    fun imageFile(filesDir: File): File = File(filesDir, "root.img")
    private fun partFile(filesDir: File): File = File(filesDir, "root.img.part")

    fun isInstalled(filesDir: File): Boolean = imageFile(filesDir).let { it.isFile && it.length() > 64L * 1024 * 1024 }

    fun installedBytes(filesDir: File): Long = imageFile(filesDir).length()

    /**
     * @param sha256 expected checksum, or null to trust the server
     * @param resumeBytes keep an existing .part file and ask for the rest
     */
    suspend fun download(
        filesDir: File,
        url: String,
        sha256: String?,
        resumeBytes: Boolean = true,
    ) = withContext(Dispatchers.IO) {
        val part = partFile(filesDir)
        val dest = imageFile(filesDir)
        try {
            if (!resumeBytes) part.delete()
            val existing = if (part.isFile) part.length() else 0L
            _progress.value = Progress.Downloading(existing, 0)

            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 30_000
                readTimeout = 60_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "PDOF")
                if (existing > 0) setRequestProperty("Range", "bytes=$existing-")
            }
            if (conn.responseCode == 416) {
                // The part file is already the whole thing.
                conn.disconnect()
            } else if (conn.responseCode !in 200..299) {
                throw IllegalStateException("HTTP ${conn.responseCode} for $url")
            } else {
                val append = existing > 0 && conn.responseCode == 206
                val total = existing + conn.contentLengthLong.coerceAtLeast(0)
                RandomAccessFile(part, "rw").use { raf ->
                    if (!append) {
                        raf.setLength(0)
                        raf.seek(0)
                    } else {
                        raf.seek(existing)
                    }
                    conn.inputStream.use { input ->
                        val buf = ByteArray(256 * 1024)
                        var done = if (append) existing else 0L
                        var lastUpdate = 0L
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            raf.write(buf, 0, n)
                            done += n
                            val now = System.currentTimeMillis()
                            if (now - lastUpdate > 250 || done == total) {
                                _progress.value = Progress.Downloading(done, total)
                                lastUpdate = now
                            }
                        }
                    }
                }
                conn.disconnect()
            }

            if (sha256 != null) {
                _progress.value = Progress.Verifying("kernel and root filesystem")
                val actual = sha256(part)
                if (!actual.equals(sha256.trim(), ignoreCase = true)) {
                    part.delete()
                    _progress.value = Progress.Failed("Checksum mismatch: expected $sha256, got $actual", false)
                    return@withContext
                }
            }

            if (dest.exists()) dest.delete()
            if (!part.renameTo(dest)) throw IllegalStateException("cannot move ${part.name} into place")
            _progress.value = Progress.Ready
        } catch (e: Exception) {
            Log.w(TAG, "download failed", e)
            val resumable = part.isFile && part.length() > 0
            _progress.value = Progress.Failed(e.message ?: e.javaClass.simpleName, resumable)
        }
    }

    /** Fetches a published .sha256 file (first token of the first line). */
    suspend fun fetchChecksum(url: String): String? = withContext(Dispatchers.IO) {
        try {
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 15_000
                setRequestProperty("User-Agent", "PDOF")
            }
            if (conn.responseCode !in 200..299) return@withContext null
            conn.inputStream.bufferedReader().readLine()?.trim()?.split(' ')?.firstOrNull()
                ?.takeIf { it.matches(Regex("[0-9a-fA-F]{64}")) }
        } catch (e: Exception) {
            Log.i(TAG, "no checksum at $url: ${e.message}")
            null
        }
    }

    fun delete(filesDir: File) {
        imageFile(filesDir).delete()
        partFile(filesDir).delete()
        _progress.value = Progress.Idle
    }

    /** Grows the image file so the guest's resize2fs has room (ext4 online grow). */
    fun ensureSize(filesDir: File, minBytes: Long): Long {
        val image = imageFile(filesDir)
        if (!image.isFile) return 0
        if (image.length() >= minBytes) return image.length()
        RandomAccessFile(image, "rw").use { it.setLength(minBytes) }
        return image.length()
    }

    private fun sha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(1 shl 20)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}
