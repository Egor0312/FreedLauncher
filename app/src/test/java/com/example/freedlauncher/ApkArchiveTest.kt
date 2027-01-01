package com.example.freedlauncher

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.concurrent.CancellationException
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

class ApkArchiveTest {
    @Test fun recognizesLikelyVendorModulesButNotEveryApp() {
        assertTrue(ApkArchive.suggested("com.android.launcher3", "Home", true, true))
        assertTrue(ApkArchive.suggested("com.nwd.bt.music", "Музыка", false, false))
        assertTrue(ApkArchive.suggested("example.vendor.audio", "DSP", false, true))
        assertFalse(ApkArchive.suggested("example.notes", "Заметки", false, true))
        assertFalse(ApkArchive.suggested("android", "Система Android", true, false))
        assertFalse(ApkArchive.suggested("com.google.android.gms", "Google Play", true, true))
        assertTrue(ApkArchive.suggested("com.nwd.kernel", "KernelService", false, false))
        assertTrue(ApkArchive.suggested("com.nwd.setting.service", "CarkitSettingService", false, false))
        assertTrue(ApkArchive.suggested("com.nwd.radio", "Радио", false, true))
        assertTrue(ApkArchive.suggested("com.nwd.radio.service", "FM_Service", false, false))
    }

    @Test fun namesBaseAndSplitsSeparatelyWithoutTraversal() {
        assertEquals("apks/com.nwd.bt.music/base.apk", ApkArchive.archivePath("com.nwd.bt.music", 0, "original.apk"))
        assertEquals("apks/com.nwd.bt.music/split_1_config.arm64_v8a.apk", ApkArchive.archivePath("com.nwd.bt.music", 1, "config.arm64_v8a.apk"))
        val unsafe = ApkArchive.archivePath("../../system", 1, "../file.apk")
        assertFalse(unsafe.split('/').contains(".."))
        assertEquals(3, unsafe.split('/').size)
    }

    @Test fun zipRoundTripPreservesBytesAndChecksum() {
        val source = "test".toByteArray()
        val output = ByteArrayOutputStream()
        ZipOutputStream(output).use { zip ->
            val result = ApkArchive.writeEntry(zip, "apks/example/base.apk", ByteArrayInputStream(source)) { false }
            assertEquals(4L, result.bytes)
            assertEquals("9f86d081884c7d659a2feaa0c55ad015a3bf4f1b2b0b822cd15d6c15b0f00a08", result.sha256)
        }
        ZipInputStream(ByteArrayInputStream(output.toByteArray())).use { zip ->
            assertEquals("apks/example/base.apk", zip.nextEntry.name)
            assertArrayEquals(source, zip.readBytes())
            assertNull(zip.nextEntry)
        }
    }

    @Test(expected = CancellationException::class) fun cancellationStopsTheCopy() {
        ZipOutputStream(ByteArrayOutputStream()).use { zip ->
            ApkArchive.writeEntry(zip, "apks/example/base.apk", ByteArrayInputStream(byteArrayOf(1))) { true }
        }
    }
}
