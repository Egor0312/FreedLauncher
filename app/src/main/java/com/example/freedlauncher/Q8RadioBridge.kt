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
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** Exact Q8 radio interface, used only while the MCU confirms radio is the actual source.
 * Never changes the source, touches CAN, or runs a second command after a failed transaction. */
internal class Q8RadioBridge(context: Context) {
    private val app = context.applicationContext
    val supported = Q8Protocol.supported(Build.MANUFACTURER, Build.MODEL, Build.DISPLAY, Build.VERSION.SDK_INT)
    private val handler = Handler(Looper.getMainLooper())
    private val worker = ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, SynchronousQueue<Runnable>())
    @Volatile private var binder: IBinder? = null
    @Volatile private var closed = false
    @Volatile private var enabled = false
    private var bound = false
    @Volatile var status = "не проверено"
        private set
    private val component = ComponentName(Q8RadioPolicy.PACKAGE, Q8RadioPolicy.SERVICE)
    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, service: IBinder) {
            if (!closed && enabled && name == component) {
                binder = service
                status = "подключено"
            }
        }
        override fun onServiceDisconnected(name: ComponentName) {
            binder = null
            status = "служба отключилась"
        }
        override fun onBindingDied(name: ComponentName) {
            disconnect()
            status = "связь потеряна"
        }
        override fun onNullBinding(name: ComponentName) {
            disconnect()
            status = "служба недоступна"
        }
    }

    fun source(): Int? = if (!supported) null else
        runCatching { Settings.System.getInt(app.contentResolver, "mcu_current_source") }.getOrNull()

    fun active(): Boolean = supported && enabled && !closed && Q8RadioPolicy.active(source())

    fun start() { enabled = true }
    fun stop() { enabled = false; disconnect() }

    private fun connect() {
        if (!active() || bound) return
        try {
            val info = app.packageManager.getServiceInfo(component, 0)
            val system = info.applicationInfo.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
            if (!system || !info.exported || !info.enabled || !info.applicationInfo.enabled ||
                !info.permission.isNullOrEmpty() && app.checkSelfPermission(info.permission) != PackageManager.PERMISSION_GRANTED) {
                status = "штатная служба недоступна обычному приложению"
                return
            }
            status = "подключение…"
            bound = app.bindService(Intent(Q8RadioPolicy.ACTION).setComponent(component), connection, Context.BIND_AUTO_CREATE)
            if (!bound) status = "прошивка отклонила подключение"
        } catch (_: RuntimeException) { status = "служба радио недоступна" }
          catch (_: PackageManager.NameNotFoundException) { status = "штатная служба не найдена" }
    }

    private fun disconnect() {
        binder = null
        if (bound) {
            bound = false
            runCatching { app.unbindService(connection) }
        }
    }

    private fun verifiedBinder(): IBinder? {
        val b = binder ?: return null
        if (!active() || !b.isBinderAlive) return null
        if (b.interfaceDescriptor != Q8RadioPolicy.DESCRIPTOR) {
            status = "интерфейс службы не совпадает"
            return null
        }
        return b
    }

    private fun <T> transact(b: IBinder, code: Int, write: (Parcel) -> Unit = {}, read: (Parcel) -> T): T {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeInterfaceToken(Q8RadioPolicy.DESCRIPTOR)
            write(data)
            if (!b.transact(code, data, reply, 0)) throw RemoteException("Radio transaction unsupported")
            reply.readException()
            return read(reply)
        } finally {
            reply.recycle()
            data.recycle()
        }
    }

    // Only the three fields in the documented-on-device parcel; do not load vendor classes.
    private fun readStation(parcel: Parcel): RadioStation? {
        val band = parcel.readByte().toInt()
        val name = parcel.readString()
        val frequency = parcel.readInt()
        return Q8RadioPolicy.station(band, frequency, name)
    }

    private fun current(b: IBinder): RadioStation? =
        transact(b, Q8RadioPolicy.GET_CURRENT) { p ->
            if (p.readInt() != 0) readStation(p) else null
        }

    private fun presets(b: IBinder): List<RadioPreset> =
        transact(b, Q8RadioPolicy.GET_PRESETS) { p ->
            val count = p.readInt()
            if (count !in 1..24) emptyList() else buildList {
                repeat(count) { i ->
                    if (p.readInt() != 0) readStation(p)?.let { add(RadioPreset(i + 1, it)) }
                }
            }
        }

    private fun submit(task: () -> Unit): Boolean {
        if (closed) return false
        return try { worker.execute { task() }; true } catch (_: RejectedExecutionException) { false }
    }

    fun read(includePresets: Boolean = false, done: (RadioSnapshot?) -> Unit) {
        if (!active()) {
            disconnect()
            done(null)
            return
        }
        connect()
        if (!submit {
            val result = runCatching {
                val b = verifiedBinder() ?: return@runCatching null
                val station = current(b)
                val saved = if (includePresets) runCatching { presets(b) }.getOrDefault(emptyList()) else emptyList()
                if (active()) RadioSnapshot(station, saved) else null
            }.getOrNull()
            handler.post { if (!closed) done(if (active()) result else null) }
        }) done(null)
    }

    /** Explicit radio-panel commands only. Do not silently route them to media or switch source. */
    fun command(command: RadioCommand, done: (String) -> Unit) =
        writeCommand(done) { b ->
            if (!active()) return@writeCommand "Радио больше не активно"
            transact(b, command.transaction, { it.writeInt(if (command.forward) 1 else 0) }) { Unit }
            "Команда отправлена"
        }

    fun choosePreset(preset: RadioPreset, done: (String) -> Unit) =
        writeCommand(done) { b ->
            val live = presets(b).firstOrNull { it.position == preset.position }
            if (!Q8RadioPolicy.samePreset(preset, live) || !active())
                return@writeCommand "Список станций изменился; обновите его"
            transact(b, Q8RadioPolicy.SET_FREQUENCY, { p ->
                p.writeInt(preset.station.frequency)
                p.writeByte(preset.station.band.toByte())
                p.writeInt(preset.position)
            }) { Unit }
            "Станция выбрана (команда отправлена)"
        }

    private fun writeCommand(done: (String) -> Unit, operation: (IBinder) -> String) {
        if (!active()) { done("Сначала включите штатное радио"); return }
        connect()
        if (!submit {
            val result = try {
                val b = verifiedBinder()
                if (b == null) "Служба радио пока недоступна" else operation(b)
            } catch (_: Exception) { "Не удалось подтвердить команду радио" }
            handler.post { if (!closed) done(result) }
        }) done("Радио занято, повторите")
    }

    fun close() {
        closed = true
        stop()
        handler.removeCallbacksAndMessages(null)
        worker.shutdownNow()
    }
}
