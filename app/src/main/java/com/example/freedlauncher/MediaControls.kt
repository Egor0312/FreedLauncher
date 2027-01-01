package com.example.freedlauncher

import android.app.ActivityManager
import android.content.ComponentName
import android.content.Context
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.PlaybackState
import android.media.VolumeProvider
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.widget.Toast
import androidx.core.app.NotificationManagerCompat

/** Standard Android control plus the audio-only interfaces verified for the supplied Q8 firmware. */
internal class MediaControls(context: Context) {
    private val app = context.applicationContext
    private val audio = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val sessions = app.getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
    private val listener = ComponentName(app, MediaAccessService::class.java)
    private val prefs = app.getSharedPreferences("FreedLauncherPrefs", Context.MODE_PRIVATE)
    private val handler = Handler(Looper.getMainLooper())
    private val q8 = Q8MediaBridge(app)
    val q8Supported get() = q8.supported
    private var closed = false
    private var toast: Toast? = null
    private var volumeSequence = 0
    private var lastMedia = "—"
    private var lastVolume = "—"
    private var lastHintTime = -60_000L

    // On the first upgrade on this measured firmware, use its native volume buttons.
    // Once the user chooses a mode it remains selected on subsequent starts.
    var volumeMode: VolumeMode
        get() {
            val saved = prefs.getString("audio_volume_mode_v2", null)
                ?: if (q8Supported) VolumeMode.Q8_KEYS.name else prefs.getString("audio_volume_mode", null)
            return availableVolumeModes().firstOrNull { it.name == saved } ?: VolumeMode.AUTO
        }
        set(value) {
            if (value in availableVolumeModes()) prefs.edit().putString("audio_volume_mode_v2", value.name)
                .putString("audio_volume_mode", value.name).apply()
        }

    var useQ8Bluetooth: Boolean
        get() = q8Supported && prefs.getBoolean("q8_bluetooth_direct", true)
        set(value) { prefs.edit().putBoolean("q8_bluetooth_direct", value).apply() }

    fun availableVolumeModes(): List<VolumeMode> = VolumeMode.values().filter {
        q8Supported || it != VolumeMode.Q8_KEYS && it != VolumeMode.Q8_SERVICE
    }

    fun connect() { if (q8Supported) q8.connect() }

    fun hasMediaAccess() = NotificationManagerCompat.getEnabledListenerPackages(app).contains(app.packageName)

    private fun activeSessions(): List<MediaController> {
        if (!hasMediaAccess()) return emptyList()
        return try {
            sessions.getActiveSessions(listener)
        } catch (_: RuntimeException) {
            emptyList()
        }
    }

    private fun selectedSession(): MediaController? = activeSessions().minByOrNull {
        MediaControlPolicy.sessionPriority(it.playbackState?.state)
    }

    /** Standard Android session metadata only, never the contents of notifications. */
    fun androidTrack(): Pair<TrackDisplay, Boolean>? = runCatching {
        val controller = selectedSession() ?: return@runCatching null
        val playbackState = controller.playbackState?.state
        val playing = MediaControlPolicy.sessionPriority(playbackState) <= 1
        if (!playing && playbackState != PlaybackState.STATE_PAUSED) return@runCatching null
        val metadata = controller.metadata
        val title = metadata?.getText(MediaMetadata.METADATA_KEY_TITLE)
            ?: metadata?.getText(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)
        val artist = metadata?.getText(MediaMetadata.METADATA_KEY_ARTIST)
            ?: metadata?.getText(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE)
        val source = runCatching {
            val info = app.packageManager.getApplicationInfo(controller.packageName, 0)
            MediaDisplayPolicy.clean(app.packageManager.getApplicationLabel(info))
        }.getOrNull() ?: "Android"
        MediaDisplayPolicy.track(title, artist, source, playing)?.let { it to playing }
    }.getOrNull()

    fun readBluetoothStatus(requestMetadata: Boolean, done: (Q8MediaBridge.BluetoothStatus?) -> Unit) {
        q8.readBluetoothStatus(requestMetadata, done)
    }

    /** Display the actual selected route's volume, never an inferred Q8 level. */
    fun displayVolume(): VolumeReading? = runCatching {
        if (q8Supported && (volumeMode == VolumeMode.Q8_KEYS || volumeMode == VolumeMode.Q8_SERVICE)) {
            val hw = q8.hardwareVolume()
            MediaDisplayPolicy.volume(hw.current, hw.maximum, hw.muted == 1, 127)
        } else {
            val playback = selectedSession()?.playbackInfo
            if (playback != null && playback.playbackType == MediaController.PlaybackInfo.PLAYBACK_TYPE_REMOTE)
                MediaDisplayPolicy.volume(playback.currentVolume, playback.maxVolume, false)
            else {
                val local = localVolume()
                MediaDisplayPolicy.volume(local.index, local.max, local.muted)
            }
        }
    }.getOrNull()

    private fun hint(message: String) {
        toast?.cancel()
        toast = Toast.makeText(app, message, Toast.LENGTH_SHORT).also { it.show() }
    }

    fun send(command: MediaCommand) {
        // Playing Android sessions retain priority. A connected OEM Bluetooth player has no
        // Android MediaSession on this unit; use its own transport in that case.
        val androidPlaying = runCatching {
            selectedSession()?.playbackState?.state?.let { MediaControlPolicy.sessionPriority(it) <= 1 } == true
        }.getOrDefault(false)
        if (!useQ8Bluetooth || androidPlaying) {
            sendAndroid(command)
            return
        }
        lastMedia = "${command.name}: Q8 Bluetooth, проверка…"
        q8.sendBluetooth(command) { result, detail ->
            when (result) {
                Q8MediaBridge.MediaResult.NO_CONNECTION, Q8MediaBridge.MediaResult.NOT_AVAILABLE -> {
                    // Nothing was dispatched to the vendor service; Android can handle a local player.
                    sendAndroid(command)
                    lastMedia = "Q8: $detail; $lastMedia"
                }
                else -> {
                    lastMedia = "${command.name}: $detail"
                    if (result != Q8MediaBridge.MediaResult.SENT)
                        hint("Команда Bluetooth не подтверждена. Откройте диагностику.")
                }
            }
        }
    }

    private fun sendAndroid(command: MediaCommand) {
        try {
            val controller = selectedSession()
            if (controller != null) {
                val state = controller.playbackState
                val action = MediaControlPolicy.transportAction(command, state?.state, state?.actions ?: 0L)
                val transport = controller.transportControls
                when (action) {
                    TransportAction.PREVIOUS -> transport.skipToPrevious()
                    TransportAction.NEXT -> transport.skipToNext()
                    TransportAction.PLAY -> transport.play()
                    TransportAction.PAUSE -> transport.pause()
                    TransportAction.MEDIA_KEY -> {
                        val downSent = controller.dispatchMediaButtonEvent(KeyEvent(KeyEvent.ACTION_DOWN, command.keyCode))
                        if (downSent) {
                            controller.dispatchMediaButtonEvent(KeyEvent(KeyEvent.ACTION_UP, command.keyCode))
                        } else {
                            sendSystemMediaKey(command)
                            return
                        }
                    }
                }
                lastMedia = "${command.name}: ${controller.packageName} / ${action.name} (отправлено)"
                return
            }
            sendSystemMediaKey(command)
        } catch (e: RuntimeException) {
            lastMedia = "${command.name}: ${e.javaClass.simpleName}"
            hint("Не удалось отправить команду. Удержите ⏯ для диагностики.")
        }
    }

    private fun sendSystemMediaKey(command: MediaCommand) {
        // The global API does not tell us whether any player handled the event.
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, command.keyCode))
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, command.keyCode))
        lastMedia = "${command.name}: системная медиаклавиша (ответ неизвестен)"
        val now = SystemClock.elapsedRealtime()
        if (now - lastHintTime >= 60_000L) {
            lastHintTime = now
            hint(if (!hasMediaAccess()) "Нет реакции? Удержите ⏯ и разрешите управление музыкой."
            else "Активный плеер не найден. Запустите музыку.")
        }
    }

    private data class VolumeStatus(val index: Int, val min: Int, val max: Int, val muted: Boolean) {
        override fun toString() = "$index/$max (min=$min, mute=$muted)"
    }

    private fun localVolume(): VolumeStatus {
        val stream = AudioManager.STREAM_MUSIC
        val maximum = audio.getStreamMaxVolume(stream).coerceAtLeast(0)
        val minimum = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) audio.getStreamMinVolume(stream) else 0
        return VolumeStatus(audio.getStreamVolume(stream), minimum.coerceIn(0, maximum), maximum,
            audio.isStreamMute(stream))
    }

    private fun direction(command: VolumeCommand) = when (command) {
        VolumeCommand.RAISE -> AudioManager.ADJUST_RAISE
        VolumeCommand.LOWER -> AudioManager.ADJUST_LOWER
        VolumeCommand.TOGGLE_MUTE -> AudioManager.ADJUST_TOGGLE_MUTE
    }

    fun volume(command: VolumeCommand) {
        val sequence = ++volumeSequence
        try {
            if (q8Supported && (volumeMode == VolumeMode.Q8_KEYS || volumeMode == VolumeMode.Q8_SERVICE)) {
                volumeQ8(sequence, command)
                return
            }
            val controller = selectedSession()
            val playback = controller?.playbackInfo
            if (controller != null && playback != null && playback.playbackType == MediaController.PlaybackInfo.PLAYBACK_TYPE_REMOTE) {
                if (playback.volumeControl == VolumeProvider.VOLUME_CONTROL_FIXED) {
                    lastVolume = "${command.name}: плеер сообщает фиксированную удалённую громкость"
                    hint("Плеер не разрешает менять громкость. Используйте регулятор магнитолы.")
                    return
                }
                controller.adjustVolume(direction(command), AudioManager.FLAG_SHOW_UI)
                lastVolume = "${command.name}: ${controller.packageName} / удалённая громкость (отправлено, ответ неизвестен)"
                return
            }
            val before = localVolume()
            val sessionRoute = volumeMode == VolumeMode.AUTO && controller != null && playback != null &&
                playback.volumeControl != VolumeProvider.VOLUME_CONTROL_FIXED
            if (audio.isVolumeFixed && !sessionRoute) {
                lastVolume = "${command.name}: Android fixed volume, $before"
                hint("Android не управляет усилителем Q8. Удержите 🔇 для диагностики.")
                return
            }

            val systemRoute = volumeMode == VolumeMode.SYSTEM && audio.isMusicActive && audio.mode == AudioManager.MODE_NORMAL
            val route: String
            if (sessionRoute && controller != null) {
                route = "MediaController ${controller.packageName}"
                controller.adjustVolume(direction(command), AudioManager.FLAG_SHOW_UI)
            } else if (systemRoute) {
                // Explicitly selected by the user; never route to an ongoing call or an idle ringer.
                route = "adjustSuggestedStreamVolume"
                audio.adjustSuggestedStreamVolume(direction(command), AudioManager.STREAM_MUSIC, AudioManager.FLAG_SHOW_UI)
            } else if (command == VolumeCommand.TOGGLE_MUTE) {
                route = "adjustStreamVolume mute"
                audio.adjustStreamVolume(AudioManager.STREAM_MUSIC,
                    if (before.muted) AudioManager.ADJUST_UNMUTE else AudioManager.ADJUST_MUTE, AudioManager.FLAG_SHOW_UI)
            } else {
                // Absolute step instead of the old relative adjustStreamVolume, bounded to the real range.
                route = "setStreamVolume MUSIC"
                val target = MediaControlPolicy.stepVolume(before.index, before.min, before.max, command)
                audio.setStreamVolume(AudioManager.STREAM_MUSIC, target, AudioManager.FLAG_SHOW_UI)
            }
            lastVolume = "${command.name}: $route; до: $before; проверка…"
            // Read back without issuing a duplicate command: some firmware updates asynchronously.
            handler.postDelayed({
                if (volumeSequence == sequence) {
                    try {
                        val after = localVolume()
                        lastVolume = "${command.name}: $route; $before -> $after"
                        val atLimit = command == VolumeCommand.RAISE && before.index >= before.max ||
                            command == VolumeCommand.LOWER && before.index <= before.min
                        if (before == after && !atLimit) hint("Медиапоток не изменился. Если звук тот же, удержите 🔇 для проверки другого режима.")
                    } catch (e: RuntimeException) {
                        lastVolume = "${command.name}: ${e.javaClass.simpleName} при проверке"
                    }
                }
            }, 300L)
        } catch (e: RuntimeException) {
            lastVolume = "${command.name}: ${e.javaClass.simpleName}"
            hint("Регулятор недоступен. Удержите 🔇 для диагностики.")
        }
    }

    private fun volumeQ8(sequence: Int, command: VolumeCommand) {
        val before = q8.hardwareVolume()
        fun verify(route: String) {
            if (closed || sequence != volumeSequence) return
            lastVolume = "${command.name}: $route; до: $before; проверка…"
            handler.postDelayed({
                if (closed || volumeSequence != sequence) return@postDelayed
                val after = q8.hardwareVolume()
                lastVolume = "${command.name}: $route; MCU $before → $after"
                val hasReadableLevel = before.current != null && after.current != null
                val atLimit = command == VolumeCommand.RAISE && before.current != null && before.current == before.maximum ||
                    command == VolumeCommand.LOWER && before.current == 0
                if (hasReadableLevel && before == after && !atLimit)
                    hint("Q8 не подтвердила изменение. Если звук не изменился, попробуйте другой режим громкости.")
            }, 500L)
        }
        if (volumeMode == VolumeMode.Q8_SERVICE) {
            lastVolume = "${command.name}: Q8 SettingFeature, проверка…"
            q8.sendVolumeService(command, ::verify)
        } else verify(q8.sendVolumeKey(command))
    }

    /** A local report without notification contents, track titles, identifiers or GPS data. */
    fun diagnostics(widthPx: Int, heightPx: Int, densityDpi: Int): String = buildString {
        val am = app.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val memory = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        appendLine("Устройство: ${Build.MANUFACTURER} ${Build.MODEL}")
        appendLine("Android ${Build.VERSION.RELEASE}, реальный SDK ${Build.VERSION.SDK_INT}")
        appendLine("Сборка: ${Build.DISPLAY}")
        appendLine("Экран лаунчера: ${widthPx}×${heightPx} px, $densityDpi dpi")
        appendLine("RAM: ${memory.totalMem / 1024 / 1024} МБ, lowRAM=${am.isLowRamDevice}")
        appendLine("Доступ к медиасессиям: ${if (hasMediaAccess()) "да" else "нет"}")
        appendLine("Режим громкости: ${volumeMode.label}")
        appendLine("Прямое управление BT Q8: ${if (useQ8Bluetooth) "включено" else "выключено"}")
        appendLine(q8.diagnostics())
        try {
            appendLine("Android MUSIC: ${localVolume()}, fixed=${audio.isVolumeFixed}, active=${audio.isMusicActive}")
        } catch (_: RuntimeException) {
            appendLine("Android MUSIC: недоступно")
        }
        val available = activeSessions()
        appendLine("Медиасессии: ${available.size}")
        for (c in available) {
            try {
                val state = c.playbackState
                val v = c.playbackInfo
                appendLine("  ${c.packageName}: state=${state?.state}, actions=${state?.actions}, volumeType=${v?.playbackType}, control=${v?.volumeControl}")
            } catch (_: RuntimeException) { appendLine("  Сессия больше недоступна") }
        }
        appendLine("Последняя медиакоманда: $lastMedia")
        appendLine("Последняя команда громкости: $lastVolume")
    }

    fun close() {
        closed = true
        q8.close()
        handler.removeCallbacksAndMessages(null)
        toast?.cancel()
    }
}
