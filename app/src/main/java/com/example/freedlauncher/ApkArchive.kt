package com.example.freedlauncher

import java.io.InputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.CancellationException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Small, platform-independent policy and streaming helpers for the export. */
internal object ApkArchive {
    fun suggested(packageName: String, label: String, isHome: Boolean, launchable: Boolean): Boolean {
        val pkg = packageName.lowercase(Locale.ROOT)
        val name = label.lowercase(Locale.ROOT)
        // HOME queries can include OS setup/Google services rather than real launcher apps.
        if (pkg in setOf("android", "com.android.managedprovisioning", "com.google.android.gms",
                "com.android.systemui", "com.android.settings", "com.android.bluetooth")) return false
        if (pkg in setOf("com.nwd.kernel", "com.nwd.setting.service", "com.nwd.android.phone",
                "com.bt.bc03", "com.nwd.android.music.ui", "com.android.car.setting",
                "com.nwd.radio", "com.nwd.radio.service")) return true
        val vendorBluetooth = pkg.contains(".bt.music") || pkg.contains(".btmusic") ||
            pkg.contains(".btaudio") || pkg.startsWith("com.nwd.bt")
        val audioLabel = name.contains("bluetooth") || name.contains("bt music") ||
            name.contains("bt-аудио") || name.contains("блютуз") || name.contains("dsp") ||
            name.contains("эквалайзер")
        return isHome || vendorBluetooth || pkg.contains("launchertheme") ||
            (launchable && (audioLabel || pkg.contains(".dsp") || pkg.contains(".launcher") ||
                name.contains("launcher") || name.contains("лаунчер")))
    }

    private fun safeSegment(value: String): String {
        val cleaned = value.replace(Regex("[^A-Za-z0-9._-]"), "_").trim('.')
        return cleaned.ifBlank { "unknown" }
    }

    fun archivePath(packageName: String, index: Int, filename: String): String {
        require(index >= 0)
        val name = if (index == 0) "base.apk" else "split_${index}_${safeSegment(filename)}"
        return "apks/${safeSegment(packageName)}/$name"
    }

    data class WrittenFile(val bytes: Long, val sha256: String)

    fun writeEntry(zip: ZipOutputStream, path: String, source: InputStream, cancelled: () -> Boolean): WrittenFile {
        checkCancellation(cancelled)
        val hash = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        var length = 0L
        zip.putNextEntry(ZipEntry(path))
        while (true) {
            checkCancellation(cancelled)
            val n = source.read(buffer)
            if (n < 0) break
            if (n == 0) continue
            zip.write(buffer, 0, n)
            hash.update(buffer, 0, n)
            length += n
        }
        zip.closeEntry()
        return WrittenFile(length, hash.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) })
    }

    fun checkCancellation(cancelled: () -> Boolean) {
        if (cancelled() || Thread.currentThread().isInterrupted) throw CancellationException("Export cancelled")
    }
}
