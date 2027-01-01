package com.example.freedlauncher

import org.junit.Assert.*
import org.junit.Test

class Q8RadioPolicyTest {
    @Test fun onlyVerifiedRadioSourceIsActive() {
        assertTrue(Q8RadioPolicy.active(4))
        assertFalse(Q8RadioPolicy.active(null))
        assertFalse(Q8RadioPolicy.active(0))
        assertFalse(Q8RadioPolicy.active(5))
    }

    @Test fun formatsValidatedFmAndAm() {
        assertEquals("FM1 101.20 МГц", Q8RadioPolicy.frequencyLabel(0, 10120))
        assertEquals("FM3 87.50 МГц", Q8RadioPolicy.frequencyLabel(2, 8750))
        assertEquals("AM1 999 кГц", Q8RadioPolicy.frequencyLabel(3, 999))
        assertNull(Q8RadioPolicy.frequencyLabel(0, 56789))
        assertNull(Q8RadioPolicy.frequencyLabel(6, 10120))
        assertNull(Q8RadioPolicy.frequencyLabel(3, 99999))
    }

    @Test fun presetsMustMatchLiveStationAndPosition() {
        val station = Q8RadioPolicy.station(0, 10120, "Test")!!
        val saved = RadioPreset(2, station)
        assertTrue(Q8RadioPolicy.samePreset(saved, saved.copy(station = station.copy(station = "RDS"))))
        assertFalse(Q8RadioPolicy.samePreset(saved, saved.copy(position = 3)))
        assertFalse(Q8RadioPolicy.samePreset(saved, saved.copy(station = station.copy(frequency = 9000))))
        assertFalse(Q8RadioPolicy.samePreset(saved, null))
        assertFalse(Q8RadioPolicy.samePreset(RadioPreset(25, station), RadioPreset(25, station)))
    }

    @Test fun radioCardShowsOnlyReportedMetadata() {
        assertNull(Q8RadioPolicy.display(null))
        assertNull(Q8RadioPolicy.display(RadioSnapshot(null)))
        val station = Q8RadioPolicy.station(0, 10120, " FM ")!!
        assertEquals(TrackDisplay("FM1 101.20 МГц", "FM · Радио"), Q8RadioPolicy.display(RadioSnapshot(station)))
        assertEquals(26, RadioCommand.PRESET_NEXT.transaction)
        assertTrue(RadioCommand.PRESET_NEXT.forward)
        assertFalse(RadioCommand.SEARCH_PREVIOUS.forward)
    }
}
