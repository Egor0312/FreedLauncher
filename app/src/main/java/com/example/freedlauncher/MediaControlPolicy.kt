package com.example.freedlauncher

import android.media.session.PlaybackState
import android.view.KeyEvent

internal enum class MediaCommand(val keyCode: Int) {
    PREVIOUS(KeyEvent.KEYCODE_MEDIA_PREVIOUS),
    PLAY_PAUSE(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE),
    NEXT(KeyEvent.KEYCODE_MEDIA_NEXT)
}

internal enum class TransportAction { PREVIOUS, NEXT, PLAY, PAUSE, MEDIA_KEY }

internal enum class VolumeCommand { RAISE, LOWER, TOGGLE_MUTE }
internal enum class VolumeMode(val label: String) {
    Q8_KEYS("Q8 — штатные кнопки громкости"),
    Q8_SERVICE("Q8 — служба усилителя (альтернативно)"),
    AUTO("Автоматически (активный плеер / Android)"),
    MEDIA_STREAM("Медиапоток Android"),
    SYSTEM("Системный регулятор (при воспроизведении музыки)")
}

/** Decisions independent of device services; also used by the JVM tests. */
internal object MediaControlPolicy {
    fun stepVolume(current: Int, minimum: Int, maximum: Int, command: VolumeCommand): Int {
        require(minimum <= maximum)
        val offset = when (command) {
            VolumeCommand.RAISE -> 1
            VolumeCommand.LOWER -> -1
            VolumeCommand.TOGGLE_MUTE -> 0
        }
        return (current.coerceIn(minimum, maximum) + offset).coerceIn(minimum, maximum)
    }

    fun sessionPriority(state: Int?): Int = when (state) {
        PlaybackState.STATE_PLAYING -> 0
        PlaybackState.STATE_BUFFERING, PlaybackState.STATE_CONNECTING,
        PlaybackState.STATE_FAST_FORWARDING, PlaybackState.STATE_REWINDING -> 1
        PlaybackState.STATE_PAUSED -> 2
        PlaybackState.STATE_STOPPED -> 3
        else -> 4
    }

    fun transportAction(command: MediaCommand, state: Int?, actions: Long): TransportAction {
        fun supports(action: Long) = actions and action != 0L
        return when (command) {
            MediaCommand.PREVIOUS -> if (supports(PlaybackState.ACTION_SKIP_TO_PREVIOUS)) TransportAction.PREVIOUS else TransportAction.MEDIA_KEY
            MediaCommand.NEXT -> if (supports(PlaybackState.ACTION_SKIP_TO_NEXT)) TransportAction.NEXT else TransportAction.MEDIA_KEY
            MediaCommand.PLAY_PAUSE -> when {
                state != null && sessionPriority(state) <= 1 && supports(PlaybackState.ACTION_PAUSE) -> TransportAction.PAUSE
                (state == PlaybackState.STATE_PAUSED || state == PlaybackState.STATE_STOPPED || state == PlaybackState.STATE_NONE) &&
                    supports(PlaybackState.ACTION_PLAY) -> TransportAction.PLAY
                else -> TransportAction.MEDIA_KEY
            }
        }
    }
}
