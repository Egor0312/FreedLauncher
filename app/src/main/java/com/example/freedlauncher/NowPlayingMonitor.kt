package com.example.freedlauncher

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.core.content.ContextCompat

/** While HOME is visible, read media state and receive the Q8's verified metadata event.
 * Vendor broadcasts are display-only hints; only a verified, connected service can make them visible.
 * No recording, storage, network transmission, or playback command in this component. */
internal class NowPlayingMonitor(
    context: Context,
    private val media: MediaControls,
    private val radio: Q8RadioBridge,
    private val render: (TrackDisplay?) -> Unit
) {
    private val app = context.applicationContext
    private val handler = Handler(Looper.getMainLooper())
    private var running = false
    private var registered = false
    private var generation = 0
    private var btStatus: Q8MediaBridge.BluetoothStatus? = null
    private var pendingTitle: String? = null
    private var pendingArtist: String? = null
    private var lastRequestAt = -60_000L
    private var lastQueryAt = -60_000L
    private var readPending = false
    private var lastRadioRead = -60_000L
    private var radioPending = false
    private var radioSnapshot: RadioSnapshot? = null
    var radioPanelOpen = false
    private var radioShown = false

    fun radioIsDisplayed(): Boolean = radioShown && radio.active()

    fun diagnostics(): String = buildString {
        val bt = btStatus
        appendLine("Bluetooth-аудио: " + when (bt?.connected) {
            true -> if (bt?.playing == true) "подключено, играет" else "подключено, пауза"
            false -> "не подключено"
            null -> "статус недоступен"
        })
        appendLine("Hands-free: " + when (bt?.phoneConnected) {
            true -> "подключено"
            false -> "не подключено"
            null -> "статус недоступен"
        })
        appendLine("Метаданные BT: " + if (pendingTitle != null || pendingArtist != null) "получены" else "не получены")
        append("Радио: " + if (radio.active()) radio.status else "не подтверждено как активный источник")
    }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (!running || intent == null) return
            when (intent.action) {
                Q8Protocol.BT_ID3_ACTION -> {
                    // A legacy OEM receiver must be exported to receive another app's broadcast.
                    // Treat payload as untrusted, bounded text; never act on it as a command.
                    pendingTitle = runCatching { MediaDisplayPolicy.clean(intent.getStringExtra(Q8Protocol.BT_ID3_TITLE)) }.getOrNull()
                    pendingArtist = runCatching { MediaDisplayPolicy.clean(intent.getStringExtra(Q8Protocol.BT_ID3_ARTIST)) }.getOrNull()
                    if (btStatus?.connected == true) publish()
                }
                Q8Protocol.BT_STATE_ACTION, Q8Protocol.BT_PLAY_ACTION, Q8Protocol.BT_PAUSE_ACTION -> {
                    // Confirm state through Binder, not broadcast extras.
                    lastRequestAt = -60_000L
                    lastQueryAt = -60_000L
                }
            }
        }
    }

    private val tick = object : Runnable {
        override fun run() {
            if (!running) return
            publish()
            val now = SystemClock.elapsedRealtime()
            if (registered && !readPending && now - lastRequestAt >= 3000L) {
                val askMetadata = now - lastQueryAt >= 15_000L
                val token = generation
                lastRequestAt = now
                if (askMetadata) lastQueryAt = now
                readPending = true
                media.readBluetoothStatus(askMetadata) { status ->
                    if (!running || generation != token) return@readBluetoothStatus
                    readPending = false
                    val wasConnected = btStatus?.connected == true
                    btStatus = status
                    // If the previous request ran before the service connected, request once
                    // again on the newly verified connection instead of waiting 15 seconds.
                    if (!wasConnected && status != null && status.connected && !status.metadataRequested)
                        lastQueryAt = -60_000L
                    if (status?.connected != true) {
                        pendingTitle = null
                        pendingArtist = null
                    }
                    if (status?.metadataRequested == true) lastQueryAt = SystemClock.elapsedRealtime()
                    publish()
                }
            }
            if (radio.supported && !radioPanelOpen && !radioPending && now - lastRadioRead >= 3000L) {
                val token = generation
                lastRadioRead = now
                radioPending = true
                radio.read { snapshot ->
                    if (!running || generation != token) return@read
                    radioPending = false
                    radioSnapshot = snapshot
                    publish()
                }
            }
            handler.postDelayed(this, 1500L)
        }
    }

    fun start() {
        if (running) return
        running = true
        generation++
        lastRequestAt = -60_000L
        lastQueryAt = -60_000L
        lastRadioRead = -60_000L
        radio.start()
        if (media.q8Supported) {
            val filter = IntentFilter().apply {
                addAction(Q8Protocol.BT_ID3_ACTION)
                addAction(Q8Protocol.BT_STATE_ACTION)
                addAction(Q8Protocol.BT_PLAY_ACTION)
                addAction(Q8Protocol.BT_PAUSE_ACTION)
            }
            registered = runCatching {
                // OEM broadcasts come from a different installed system package.
                ContextCompat.registerReceiver(app, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
                true
            }.getOrDefault(false)
        }
        handler.post(tick)
    }

    fun stop() {
        running = false
        generation++
        handler.removeCallbacksAndMessages(null)
        if (registered) runCatching { app.unregisterReceiver(receiver) }
        registered = false
        readPending = false
        radioPending = false
        radioSnapshot = null
        radioShown = false
        radio.stop()
        btStatus = null
        pendingTitle = null
        pendingArtist = null
        render(null)
    }

    private fun publish() {
        val android = media.androidTrack()
        val status = btStatus?.takeIf { it.connected }
        val bluetooth = status?.let {
            MediaDisplayPolicy.track(pendingTitle, pendingArtist, "Bluetooth", it.playing)
        }
        val selected = MediaDisplayPolicy.select(android?.first, android?.second == true, bluetooth, status?.playing == true)
        val radioTrack = if (radio.active()) Q8RadioPolicy.display(radioSnapshot) else null
        // Preserve priority of playing Android / Bluetooth sources, then confirmed active radio
        // before any paused session. Radio never changes the media command routes.
        radioShown = android?.second != true && status?.playing != true && radioTrack != null
        render(if (radioShown) radioTrack else selected)
    }
}
