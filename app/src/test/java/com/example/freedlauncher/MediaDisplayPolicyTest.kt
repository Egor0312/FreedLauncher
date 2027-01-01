package com.example.freedlauncher

import org.junit.Assert.*
import org.junit.Test

class MediaDisplayPolicyTest {
    @Test fun unknownHardwareVolumeIsNotInvented() {
        assertNull(MediaDisplayPolicy.volume(null, 30, false, 127))
        assertNull(MediaDisplayPolicy.volume(18, null, false, 127))
        assertNull(MediaDisplayPolicy.volume(18, 15, false, 127))
        assertNull(MediaDisplayPolicy.volume(18, 0, false, 127))
        assertNull(MediaDisplayPolicy.volume(18, 200, false, 127))
    }

    @Test fun actualVolumeAndMuteArePreserved() {
        val volume = MediaDisplayPolicy.volume(18, 30, true, 127)!!
        assertEquals(18, volume.current)
        assertEquals(30, volume.maximum)
        assertEquals(60, volume.progress)
        assertTrue(volume.muted)
        assertEquals(100, MediaDisplayPolicy.volume(30, 30, false)!!.progress)
        assertEquals(3000L, MediaDisplayPolicy.VOLUME_VISIBLE_MS)
    }

    @Test fun trackUsesOnlyReportedMetadata() {
        assertEquals(TrackDisplay("Название", "Исполнитель · Bluetooth"),
            MediaDisplayPolicy.track("Название", "Исполнитель", "Bluetooth", true))
        assertEquals(TrackDisplay("Название", "Bluetooth · Пауза"),
            MediaDisplayPolicy.track("Название", null, "Bluetooth", false))
        assertNull(MediaDisplayPolicy.track(null, null, "Bluetooth", false))
        assertEquals("Bluetooth-аудио", MediaDisplayPolicy.track(null, null, "Bluetooth", true)?.title)
    }

    @Test fun verifiedActivePlayerWinsOverPaused() {
        val android = TrackDisplay("Local", "Player")
        val bluetooth = TrackDisplay("Phone", "Bluetooth")
        assertEquals(android, MediaDisplayPolicy.select(android, true, bluetooth, true))
        assertEquals(bluetooth, MediaDisplayPolicy.select(android, false, bluetooth, true))
        assertEquals(android, MediaDisplayPolicy.select(android, false, null, false))
        assertNull(MediaDisplayPolicy.select(null, false, null, false))
    }

    @Test fun metadataIsBoundedAndSanitized() {
        assertEquals("Artist", MediaDisplayPolicy.clean("A\u0000r\u202Etist"))
        assertEquals(512, MediaDisplayPolicy.clean("x".repeat(900))!!.length)
        assertNull(MediaDisplayPolicy.clean("   "))
    }
}
