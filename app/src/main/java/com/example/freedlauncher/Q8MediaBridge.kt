package com.example.freedlauncher

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.RemoteException
import android.provider.Settings
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.SynchronousQueue

/**
 * Narrow audio-only adapter for the exact exported Q8 build.
 * Service resolution uses the manufacturer's advertised intent, only enabled,
 * exported SYSTEM services accessible to this ordinary app. No hidden APIs,
 * privilege workarounds, CAN/MCU packets, source switching or APK code loading.
 */
internal class Q8MediaBridge(context: Context) {
    private val app = context.applicationContext
    val supported = Q8Protocol.supported(Build.MANUFACTURER, Build.MODEL, Build.DISPLAY, Build.VERSION.SDK_INT)
    private val handler = Handler(Looper.getMainLooper())
    private val worker = ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, ArrayBlockingQueue<Runnable>(4))
    // Independent read-only worker: even a slow metadata query must not block button commands.
    private val metadataWorker = ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, SynchronousQueue<Runnable>())
    @Volatile private var closed = false
    private val bluetooth = Endpoint(Q8Protocol.BT_ACTION, null, Q8Protocol.BT_DESCRIPTOR)
    private val settings = Endpoint(Q8Protocol.SETTING_ACTION, Q8Protocol.SETTING_PACKAGE, Q8Protocol.SETTING_DESCRIPTOR)
    @Volatile private var btState = "не проверено"

    private inner class Endpoint(private val action: String, private val pkg: String?, val descriptor: String) {
        @Volatile var binder: IBinder? = null
            private set
        @Volatile var status = "не подключено"
            private set
        private var bound = false
        private val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, service: IBinder) {
                if (closed) return
                binder = service
                status = "подключено: ${name.flattenToShortString()}"
            }

            override fun onServiceDisconnected(name: ComponentName) {
                binder = null
                status = "служба отключилась: ${name.flattenToShortString()}"
            }

            override fun onBindingDied(name: ComponentName) {
                disconnect()
                if (!closed) status = "связь потеряна: ${name.flattenToShortString()}"
            }

            override fun onNullBinding(name: ComponentName) {
                disconnect()
                if (!closed) status = "служба не предоставляет интерфейс: ${name.flattenToShortString()}"
            }
        }

        fun connect() {
            if (!supported || closed || bound) return
            try {
                val intent = Intent(action).apply { if (pkg != null) setPackage(pkg) }
                val all = app.packageManager.queryIntentServices(intent, 0).mapNotNull { it.serviceInfo }
                val allowed = all.filter { info ->
                    val sys = info.applicationInfo.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
                    sys && info.exported && info.enabled && info.applicationInfo.enabled &&
                        (info.permission.isNullOrEmpty() || app.checkSelfPermission(info.permission) == PackageManager.PERMISSION_GRANTED)
                }.distinctBy { "${it.packageName}/${it.name}" }
                val info = allowed.singleOrNull()
                if (info == null) {
                    status = if (all.isEmpty()) "служба не найдена" else
                        "нет единственной доступной системной службы (${allowed.size}/${all.size})"
                    return
                }
                intent.component = ComponentName(info.packageName, info.name)
                status = "подключение: ${intent.component?.flattenToShortString()}"
                bound = app.bindService(intent, connection, Context.BIND_AUTO_CREATE)
                if (!bound) status = "прошивка отклонила подключение"
            } catch (e: RuntimeException) {
                status = "подключение: ${e.javaClass.simpleName}"
            }
        }

        fun disconnect() {
            binder = null
            if (bound) {
                bound = false
                runCatching { app.unbindService(connection) }
            }
        }

        /** All Binder calls run on the private worker. Validate interface and live service first. */
        fun verifiedBinder(): IBinder? {
            val b = binder ?: return null
            return if (b.isBinderAlive && b.interfaceDescriptor == descriptor) b else null
        }
    }

    // Only the exact known firmware attempts any vendor binding.
    fun connect() {
        bluetooth.connect()
        settings.connect()
    }

    data class HardwareVolume(val current: Int?, val maximum: Int?, val muted: Int?) {
        override fun toString() = "${current ?: "?"}/${maximum ?: "?"}, mute=${muted ?: "?"}"
    }

    fun hardwareVolume(): HardwareVolume {
        fun read(key: String) = runCatching { Settings.System.getInt(app.contentResolver, key) }.getOrNull()
        return if (!supported) HardwareVolume(null, null, null)
        else HardwareVolume(read("mcu_system_volume"), read("mcu_max_volume"), read("mcu_mute_state"))
    }

    private fun <T> transact(binder: IBinder, descriptor: String, code: Int, args: IntArray,
                             read: (Parcel) -> T): T {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeInterfaceToken(descriptor)
            args.forEach { data.writeInt(it) }
            if (!binder.transact(code, data, reply, 0)) throw RemoteException("Unsupported transaction")
            reply.readException()
            return read(reply)
        } finally {
            reply.recycle()
            data.recycle()
        }
    }

    data class BluetoothStatus(val connected: Boolean, val playing: Boolean, val metadataRequested: Boolean, val phoneConnected: Boolean?)

    /** Read actual connection/playback and request the ID3 announcement used by the stock widget.
     * Bounded queue, separate from transport; no second command or source switch. */
    fun readBluetoothStatus(requestMetadata: Boolean, done: (BluetoothStatus?) -> Unit) {
        if (!supported || closed) { done(null); return }
        bluetooth.connect()
        try {
            metadataWorker.execute {
                val result = try {
                    val b = bluetooth.verifiedBinder()
                    if (b == null) null else {
                        val connected = transact(b, Q8Protocol.BT_DESCRIPTOR, Q8Protocol.BT_IS_AVRCP_CONNECTED, intArrayOf()) { it.readInt() != 0 }
                        val playing = connected && transact(b, Q8Protocol.BT_DESCRIPTOR, Q8Protocol.BT_IS_PLAYING, intArrayOf()) { it.readInt() != 0 }
                        val queried = connected && requestMetadata && runCatching {
                            transact(b, Q8Protocol.BT_DESCRIPTOR, Q8Protocol.BT_QUERY_ID3, intArrayOf()) { Unit }
                        }.isSuccess
                        val phone = runCatching {
                            transact(b, Q8Protocol.BT_DESCRIPTOR, Q8Protocol.BT_IS_HFP_CONNECTED, intArrayOf()) { it.readInt() != 0 }
                        }.getOrNull()
                        BluetoothStatus(connected, playing, queried, phone)
                    }
                } catch (_: Exception) { null }
                handler.post { if (!closed) done(result) }
            }
        } catch (_: RejectedExecutionException) { done(null) }
    }

    enum class MediaResult { SENT, NO_CONNECTION, NOT_AVAILABLE, REJECTED, ERROR, BUSY }

    private fun submit(task: () -> Unit): Boolean {
        if (closed) return false
        return try { worker.execute { task() }; true } catch (_: RejectedExecutionException) { false }
    }

    /** Never issue a second command in another route after an attempted vendor playControl. */
    fun sendBluetooth(command: MediaCommand, done: (MediaResult, String) -> Unit) {
        if (!supported) { done(MediaResult.NOT_AVAILABLE, "неподдерживаемая сборка"); return }
        bluetooth.connect()
        if (!submit {
            var attempted = false
            val result = try {
                val b = bluetooth.verifiedBinder()
                if (b == null) MediaResult.NOT_AVAILABLE to bluetooth.status
                else if (transact(b, Q8Protocol.BT_DESCRIPTOR, Q8Protocol.BT_IS_AVRCP_CONNECTED, intArrayOf()) { it.readInt() } == 0) {
                    btState = "AVRCP не подключён"
                    MediaResult.NO_CONNECTION to btState
                } else {
                    val playing = transact(b, Q8Protocol.BT_DESCRIPTOR, Q8Protocol.BT_IS_PLAYING, intArrayOf()) { it.readInt() != 0 }
                    btState = "AVRCP подключён, playing=$playing (до команды)"
                    attempted = true
                    val accepted = transact(b, Q8Protocol.BT_DESCRIPTOR, Q8Protocol.BT_PLAY_CONTROL,
                        intArrayOf(Q8Protocol.bluetoothCommand(command))) { it.readInt() != 0 }
                    if (accepted) MediaResult.SENT to "BTFeature.playControl: принято"
                    else MediaResult.REJECTED to "BTFeature.playControl: служба вернула false"
                }
            } catch (e: Exception) {
                (if (attempted) MediaResult.ERROR else MediaResult.NOT_AVAILABLE) to e.javaClass.simpleName
            }
            handler.post { if (!closed) done(result.first, result.second) }
        }) done(MediaResult.BUSY, "очередь команд занята")
    }

    /** Exactly the byte-valued action used by the stock floating audio buttons. */
    fun sendVolumeKey(command: VolumeCommand): String {
        check(supported)
        val intent = Intent(Q8Protocol.KEY_ACTION).putExtra(Q8Protocol.KEY_VALUE, Q8Protocol.volumeKey(command))
        if (command != VolumeCommand.TOGGLE_MUTE) intent.putExtra(Q8Protocol.KEY_TYPE, 0.toByte())
        app.sendBroadcast(intent)
        return "Q8: штатная клавиша (доставка не подтверждена)"
    }

    /** Optional alternate standard vendor Binder route. Absolute write only one bounded step
     * from an actual reported level. No fallback or automatic retry after a write. */
    fun sendVolumeService(command: VolumeCommand, done: (String) -> Unit) {
        if (!supported) { done("Неподдерживаемая сборка"); return }
        settings.connect()
        if (!submit {
            val result = try {
                val b = settings.verifiedBinder()
                if (b == null) "Служба усилителя недоступна: ${settings.status}"
                else {
                    val before = hardwareVolume()
                    if (command == VolumeCommand.TOGGLE_MUTE) {
                        val muted = before.muted
                        if (muted !in listOf(0, 1)) "Состояние mute неизвестно — команда не отправлена"
                        else {
                            transact(b, Q8Protocol.SETTING_DESCRIPTOR, Q8Protocol.SET_MUTE, intArrayOf(if (muted == 1) 0 else 1)) { Unit }
                            "Q8 SettingFeature.setMute: отправлено"
                        }
                    } else {
                        val target = Q8Protocol.volumeTarget(before.current, before.maximum, command)
                        if (target == null) "Текущий уровень/предел не сообщён — команда не отправлена"
                        else if (target == before.current) "Q8: достигнут предел громкости"
                        else {
                            transact(b, Q8Protocol.SETTING_DESCRIPTOR, Q8Protocol.SET_AUDIO_PARAM,
                                intArrayOf(Q8Protocol.SYSTEM_VOLUME_PARAM, target)) { Unit }
                            "Q8 SettingFeature.setAudioParam: ${before.current} → $target (отправлено)"
                        }
                    }
                }
            } catch (e: Exception) { "Q8 SettingFeature: ${e.javaClass.simpleName}" }
            handler.post { if (!closed) done(result) }
        }) done("Очередь команд занята")
    }

    fun diagnostics() = if (!supported) "Профиль Q8: не совпадает с проверенной сборкой" else
        "Профиль Q8: совпадает\n" +
            "Bluetooth-служба: ${bluetooth.status}\n" +
            "Bluetooth: $btState\n" +
            "Служба усилителя: ${settings.status}\n" +
            "MCU: ${hardwareVolume()}"

    fun close() {
        closed = true
        bluetooth.disconnect()
        settings.disconnect()
        handler.removeCallbacksAndMessages(null)
        worker.shutdownNow()
        metadataWorker.shutdownNow()
    }
}
