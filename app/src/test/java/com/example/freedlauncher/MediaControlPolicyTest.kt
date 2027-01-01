package com.example.freedlauncher

import android.media.session.PlaybackState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaControlPolicyTest {
    @Test fun volumeIncreasesAndDecreasesByOneStep() {
        assertEquals(6, MediaControlPolicy.stepVolume(5, 0, 15, VolumeCommand.RAISE))
        assertEquals(4, MediaControlPolicy.stepVolume(5, 0, 15, VolumeCommand.LOWER))
    }

    @Test fun volumeNeverExceedsReportedRange() {
        assertEquals(15, MediaControlPolicy.stepVolume(15, 0, 15, VolumeCommand.RAISE))
        assertEquals(2, MediaControlPolicy.stepVolume(2, 2, 15, VolumeCommand.LOWER))
        assertEquals(0, MediaControlPolicy.stepVolume(0, 0, 0, VolumeCommand.RAISE))
    }

    @Test fun playingSessionTakesPriorityOverPausedAndUnknown() {
        assertTrue(MediaControlPolicy.sessionPriority(PlaybackState.STATE_PLAYING) <
            MediaControlPolicy.sessionPriority(PlaybackState.STATE_PAUSED))
        assertTrue(MediaControlPolicy.sessionPriority(PlaybackState.STATE_PAUSED) <
            MediaControlPolicy.sessionPriority(null))
    }

    @Test fun toggleUsesTransportControlsWithKnownState() {
        val actions = PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE
        assertEquals(TransportAction.PAUSE, MediaControlPolicy.transportAction(MediaCommand.PLAY_PAUSE, PlaybackState.STATE_PLAYING, actions))
        assertEquals(TransportAction.PLAY, MediaControlPolicy.transportAction(MediaCommand.PLAY_PAUSE, PlaybackState.STATE_PAUSED, actions))
    }

    @Test fun nextAndPreviousUseAdvertisedActions() {
        val actions = PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS
        assertEquals(TransportAction.NEXT, MediaControlPolicy.transportAction(MediaCommand.NEXT, PlaybackState.STATE_PLAYING, actions))
        assertEquals(TransportAction.PREVIOUS, MediaControlPolicy.transportAction(MediaCommand.PREVIOUS, PlaybackState.STATE_PLAYING, actions))
    }

    @Test fun unsupportedOrUnknownActionFallsBackToMediaKey() {
        assertEquals(TransportAction.MEDIA_KEY, MediaControlPolicy.transportAction(MediaCommand.NEXT, null, 0))
        assertEquals(TransportAction.MEDIA_KEY, MediaControlPolicy.transportAction(MediaCommand.PLAY_PAUSE, PlaybackState.STATE_PLAYING, PlaybackState.ACTION_PLAY_PAUSE))
        assertEquals(TransportAction.MEDIA_KEY, MediaControlPolicy.transportAction(MediaCommand.PLAY_PAUSE, null, PlaybackState.ACTION_PLAY))
    }
}
