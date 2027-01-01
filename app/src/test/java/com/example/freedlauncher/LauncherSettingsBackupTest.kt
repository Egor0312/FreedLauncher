package com.example.freedlauncher

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class LauncherSettingsBackupTest {
    private val ui = """{"wallpaperIndex":2,"shortcuts":[{"slot":1,"package":"com.nwd.bt.music"}]}"""
    @Test fun readsSettingsJson() {
        val root = """{"format":"freed-launcher-settings-v1","freedUiSettings":$ui}"""
        assertEquals(2, LauncherSettingsBackup.read(root.byteInputStream()).getInt("wallpaperIndex"))
    }
    @Test fun readsPreviousExportArchiveWithoutExtractingApps() {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { zip ->
            zip.putNextEntry(ZipEntry("apks/example/base.apk"))
            zip.write(byteArrayOf(1,2,3))
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("report.json"))
            zip.write("""{"format":"freed-q8-apk-export-v1","freedUiSettings":$ui}""".toByteArray())
            zip.closeEntry()
        }
        val result = LauncherSettingsBackup.read(bytes.toByteArray().inputStream())
        assertEquals("com.nwd.bt.music", result.getJSONArray("shortcuts").getJSONObject(0).getString("package"))
    }
    @Test(expected = IllegalArgumentException::class)
    fun rejectsUnknownFormat() {
        LauncherSettingsBackup.read("""{"format":"unknown","freedUiSettings":$ui}""".byteInputStream())
    }
}
