package com.example.freedlauncher

import android.content.ComponentName
import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.zip.ZipInputStream

/** Only FreedLauncher's own presentation and shortcut settings; never accesses other app data. */
internal object LauncherSettingsBackup {
    const val FORMAT = "freed-launcher-settings-v1"
    private const val MAX_JSON = 2 * 1024 * 1024
    private const val MAX_SCAN = 2L * 1024 * 1024 * 1024
    private val packagePattern = Regex("[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)+")

    fun snapshot(context: Context, volumeMode: VolumeMode, q8Bluetooth: Boolean): JSONObject {
        val prefs = context.getSharedPreferences("FreedLauncherPrefs", Context.MODE_PRIVATE)
        val ui = JSONObject().put("wallpaperIndex", prefs.getInt("wp_index", 0))
            .put("volumeMode", volumeMode.name).put("q8BluetoothDirect", q8Bluetooth)
            .put("returnToFreed", prefs.getBoolean("return_to_freed", true))
            .put("nightAppearance", prefs.getString("night_appearance", "original"))
            .put("shortcuts", JSONArray().apply {
                repeat(5) { i -> put(JSONObject().put("slot", i + 1)
                    .put("package", prefs.getString("slot_$i", null) ?: JSONObject.NULL)
                    .put("component", prefs.getString("slot_component_$i", null) ?: JSONObject.NULL)) }
            })
        return JSONObject().put("format", FORMAT).put("freedUiSettings", ui)
    }

    /** Accept the dedicated JSON backup and report.json in a previous official ZIP export.
     * Bounded JSON and ZIP scanning; no entries ever extracted or executed. */
    fun read(input: InputStream): JSONObject {
        val stream = input.buffered()
        stream.mark(4)
        val first = stream.read()
        val second = stream.read()
        stream.reset()
        val json = if (first == 0x50 && second == 0x4b) {
            var scanned = 0L
            var entries = 0
            ZipInputStream(stream).use { zip ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val entry = zip.nextEntry ?: throw IOException("report.json не найден")
                    if (++entries > 1000) throw IOException("Слишком много записей в ZIP")
                    if (entry.name == "report.json" && !entry.isDirectory) return@use readLimited(zip)
                    while (true) {
                        val count = zip.read(buffer)
                        if (count < 0) break
                        scanned += count
                        if (scanned > MAX_SCAN) throw IOException("Слишком большой архив")
                    }
                    zip.closeEntry()
                }
                @Suppress("UNREACHABLE_CODE")
                throw IOException("report.json не найден")
            }
        } else stream.use { readLimited(it) }
        val root = JSONObject(json.toString(Charsets.UTF_8))
        require(root.optString("format") in listOf(FORMAT, "freed-q8-apk-export-v1")) { "Неизвестный формат" }
        val ui = root.optJSONObject("freedUiSettings") ?: throw IOException("Настройки не найдены")
        require(ui.optJSONArray("shortcuts") != null) { "Не найдены ярлыки" }
        return ui
    }

    private fun readLimited(input: InputStream): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            if (out.size() + n > MAX_JSON) throw IOException("Слишком большой отчёт")
            out.write(buffer, 0, n)
        }
        return out.toByteArray()
    }

    fun restore(context: Context, ui: JSONObject, q8Supported: Boolean): Int {
        val prefs = context.getSharedPreferences("FreedLauncherPrefs", Context.MODE_PRIVATE)
        val edit = prefs.edit()
        if (ui.has("wallpaperIndex")) edit.putInt("wp_index", ui.optInt("wallpaperIndex").coerceIn(0, 2))
        val volume = VolumeMode.values().firstOrNull { it.name == ui.optString("volumeMode") }
        // Old 1.2 exports used Android routes which were ineffective on Q8. Preserve new
        // working defaults when restoring their visual settings instead of reintroducing that bug.
        if (volume != null && (!q8Supported && volume != VolumeMode.Q8_KEYS && volume != VolumeMode.Q8_SERVICE ||
                q8Supported && (volume == VolumeMode.Q8_KEYS || volume == VolumeMode.Q8_SERVICE || ui.has("q8BluetoothDirect")))) {
            edit.putString("audio_volume_mode_v2", volume.name).putString("audio_volume_mode", volume.name)
        }
        if (ui.has("q8BluetoothDirect") && q8Supported) edit.putBoolean("q8_bluetooth_direct", ui.optBoolean("q8BluetoothDirect", true))
        if (ui.has("returnToFreed")) edit.putBoolean("return_to_freed", ui.optBoolean("returnToFreed", true))
        val appearance = ui.optString("nightAppearance")
        if (appearance in listOf("original", "system", "night")) edit.putString("night_appearance", appearance)
        val slots = ui.getJSONArray("shortcuts")
        var count = 0
        repeat(minOf(slots.length(), 5)) { i ->
            val slot = slots.optJSONObject(i) ?: return@repeat
            val index = slot.optInt("slot", 0) - 1
            if (index !in 0..4) return@repeat
            val pkg = slot.optString("package", "")
            if (slot.isNull("package") || pkg.isBlank() || pkg == "null") {
                edit.remove("slot_$index").remove("slot_component_$index")
            } else if (pkg.length <= 255 && packagePattern.matches(pkg) && pkg != context.packageName) {
                edit.putString("slot_$index", pkg)
                val component = ComponentName.unflattenFromString(slot.optString("component", ""))
                if (component != null && component.packageName == pkg) edit.putString("slot_component_$index", component.flattenToString())
                else edit.remove("slot_component_$index")
                count++
            }
        }
        check(edit.commit()) { "Не удалось записать настройки" }
        return count
    }
}
