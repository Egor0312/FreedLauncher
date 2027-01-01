package com.example.freedlauncher

import org.junit.Assert.*
import org.junit.Test

class Q8ProtocolTest {
    @Test fun gateIsExactAndDoesNotTrustDisplayedAndroidVersion() {
        assertTrue(Q8Protocol.supported("Allwinner", "K2401/K2401P/k2401M", Q8Protocol.BUILD, 29))
        assertFalse(Q8Protocol.supported("Allwinner", "K2401", Q8Protocol.BUILD, 34))
        assertFalse(Q8Protocol.supported("Allwinner", "K2401", "another firmware", 29))
        assertFalse(Q8Protocol.supported("Other", "K2401", Q8Protocol.BUILD, 29))
        assertFalse(Q8Protocol.supported("Allwinner", "Q8", Q8Protocol.BUILD, 29))
    }

    @Test fun audioCommandsMatchVerifiedInterfaces() {
        assertEquals(3, Q8Protocol.bluetoothCommand(MediaCommand.PREVIOUS))
        assertEquals(0, Q8Protocol.bluetoothCommand(MediaCommand.PLAY_PAUSE))
        assertEquals(2, Q8Protocol.bluetoothCommand(MediaCommand.NEXT))
        assertEquals(14.toByte(), Q8Protocol.volumeKey(VolumeCommand.RAISE))
        assertEquals(15.toByte(), Q8Protocol.volumeKey(VolumeCommand.LOWER))
        assertEquals(2.toByte(), Q8Protocol.volumeKey(VolumeCommand.TOGGLE_MUTE))
    }

    @Test fun directVolumeOnlyChangesOneStepInReportedBounds() {
        assertEquals(11, Q8Protocol.volumeTarget(10, 40, VolumeCommand.RAISE))
        assertEquals(9, Q8Protocol.volumeTarget(10, 40, VolumeCommand.LOWER))
        assertEquals(40, Q8Protocol.volumeTarget(40, 40, VolumeCommand.RAISE))
        assertEquals(0, Q8Protocol.volumeTarget(0, 40, VolumeCommand.LOWER))
        assertNull(Q8Protocol.volumeTarget(null, 40, VolumeCommand.RAISE))
        assertNull(Q8Protocol.volumeTarget(10, null, VolumeCommand.RAISE))
        assertNull(Q8Protocol.volumeTarget(41, 40, VolumeCommand.LOWER))
        assertNull(Q8Protocol.volumeTarget(10, 0, VolumeCommand.RAISE))
        assertNull(Q8Protocol.volumeTarget(10, 128, VolumeCommand.RAISE))
        assertNull(Q8Protocol.volumeTarget(10, 40, VolumeCommand.TOGGLE_MUTE))
    }
}
