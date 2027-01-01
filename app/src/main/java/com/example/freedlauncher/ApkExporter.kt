package com.example.freedlauncher

import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.ComponentInfo
import android.content.pm.PackageManager
import android.content.pm.ProviderInfo
import android.content.pm.ServiceInfo
import android.provider.Settings
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.OutputStream
import java.text.Collator
import java.util.zip.Deflater
import java.util.zip.ZipOutputStream

/** Exports only installed APKs selected by the user and readable package metadata.
 * Does not read app data directories, accounts, notifications, or device identifiers. */
internal class ApkExporter(context: Context) {
    private val app = context.applicationContext
    private val pm = app.packageManager

    data class Candidate(val packageName: String, val label: String, val home: Boolean,
                         val system: Boolean, val suggested: Boolean)
    data class ExportResult(val complete: Int, val partial: Int, val missing: Int)

    private fun packagesFor(category: String): Set<String> = pm.queryIntentActivities(
        Intent(Intent.ACTION_MAIN).addCategory(category), PackageManager.MATCH_DISABLED_COMPONENTS
    ).map { it.activityInfo.packageName }.toSet()

    private fun isSystem(info: ApplicationInfo) = info.flags and
        (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0

    private fun vendorAudioServices(): List<Pair<String, ServiceInfo>> = listOf(
        Q8Protocol.BT_ACTION, Q8Protocol.SETTING_ACTION, Q8RadioPolicy.ACTION
    ).flatMap { action ->
        runCatching { pm.queryIntentServices(Intent(action), PackageManager.MATCH_DISABLED_COMPONENTS) }
            .getOrDefault(emptyList()).mapNotNull { it.serviceInfo }.filter { isSystem(it.applicationInfo) }
            .map { action to it }
    }

    fun candidates(): List<Candidate> {
        val homes = packagesFor(Intent.CATEGORY_HOME)
        val launchable = packagesFor(Intent.CATEGORY_LAUNCHER)
        val vendorAudioPackages = vendorAudioServices().map { it.second.packageName }.toSet()
        val collator = Collator.getInstance()
        return pm.getInstalledApplications(PackageManager.MATCH_DISABLED_COMPONENTS)
            .filter { it.packageName != app.packageName }
            .map { info ->
                val label = runCatching { info.loadLabel(pm).toString() }.getOrDefault(info.packageName)
                val home = info.packageName in homes
                Candidate(info.packageName, label, home, isSystem(info),
                    (info.packageName in vendorAudioPackages || ApkArchive.suggested(info.packageName, label, home, info.packageName in launchable)))
            }.sortedWith { a, b ->
                if (a.suggested != b.suggested) b.suggested.compareTo(a.suggested)
                else collator.compare(a.label, b.label).takeIf { it != 0 } ?: a.packageName.compareTo(b.packageName)
            }
    }

    private fun componentReport(infos: Array<out ComponentInfo>?): JSONArray = JSONArray().apply {
        infos?.forEach { info ->
            put(JSONObject().apply {
                put("name", info.name)
                put("exported", info.exported)
                put("enabled", info.enabled)
                when (info) {
                    is ActivityInfo -> put("permission", info.permission ?: JSONObject.NULL)
                    is ServiceInfo -> put("permission", info.permission ?: JSONObject.NULL)
                    is ProviderInfo -> {
                        put("readPermission", info.readPermission ?: JSONObject.NULL)
                        put("writePermission", info.writePermission ?: JSONObject.NULL)
                    }
                }
            })
        }
    }

    private fun reportFor(pkg: String): JSONObject {
        val flags = PackageManager.GET_ACTIVITIES or PackageManager.GET_RECEIVERS or PackageManager.GET_SERVICES or
            PackageManager.GET_PROVIDERS or PackageManager.GET_PERMISSIONS or PackageManager.MATCH_DISABLED_COMPONENTS
        val info = pm.getPackageInfo(pkg, flags)
        return JSONObject().apply {
            put("package", pkg)
            put("versionName", info.versionName ?: JSONObject.NULL)
            @Suppress("DEPRECATION")
            put("versionCode", if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.longVersionCode else info.versionCode.toLong())
            put("activities", componentReport(info.activities))
            put("receivers", componentReport(info.receivers))
            put("services", componentReport(info.services))
            put("providers", componentReport(info.providers))
            put("requestedPermissions", JSONArray(info.requestedPermissions?.toList() ?: emptyList<String>()))
        }
    }

    fun export(packages: Set<String>, output: OutputStream, cancelled: () -> Boolean,
               progress: (Int, Int, String) -> Unit): ExportResult {
        require(packages.isNotEmpty())
        val catalog = candidates()
        val byPackage = catalog.associateBy { it.packageName }
        val selected = JSONArray()
        var complete = 0
        var partial = 0
        var missing = 0
        ZipOutputStream(output.buffered()).use { zip ->
            // APKs are already compressed; avoid expensive recompression on the car unit.
            zip.setLevel(Deflater.NO_COMPRESSION)
            packages.sorted().forEachIndexed { index, pkg ->
                ApkArchive.checkCancellation(cancelled)
                val candidate = byPackage[pkg]
                progress(index + 1, packages.size, candidate?.label ?: pkg)
                val entry = try { reportFor(pkg) } catch (_: RuntimeException) { JSONObject().put("package", pkg) }
                    catch (_: PackageManager.NameNotFoundException) { JSONObject().put("package", pkg) }
                entry.put("label", candidate?.label ?: pkg)
                val apks = JSONArray()
                entry.put("apks", apks)
                selected.put(entry)
                if (candidate == null) {
                    entry.put("status", "unavailable")
                    missing++
                    return@forEachIndexed
                }
                val info = try { pm.getApplicationInfo(pkg, PackageManager.MATCH_DISABLED_COMPONENTS) }
                    catch (_: PackageManager.NameNotFoundException) { null }
                val base = info?.sourceDir?.takeIf { it.isNotBlank() }
                if (base == null) {
                    entry.put("status", "base_unavailable")
                    missing++
                    return@forEachIndexed
                }
                val paths = listOf(base) + (info?.splitSourceDirs?.toList() ?: emptyList())
                var copied = 0
                for ((apkIndex, sourcePath) in paths.withIndex()) {
                    ApkArchive.checkCancellation(cancelled)
                    val file = File(sourcePath)
                    val path = ApkArchive.archivePath(pkg, apkIndex, file.name)
                    val apk = JSONObject().put("path", path)
                    apks.put(apk)
                    // The initial open can fail on a vendor ROM. Report that without creating an empty entry.
                    val source = try { FileInputStream(file) } catch (_: IOException) { null }
                        catch (_: SecurityException) { null }
                    if (source == null) {
                        apk.put("status", "unreadable")
                        if (apkIndex == 0) break
                        continue
                    }
                    source.use {
                        val result = ApkArchive.writeEntry(zip, path, it, cancelled)
                        apk.put("bytes", result.bytes)
                        apk.put("sha256", result.sha256)
                        apk.put("status", "ok")
                        copied++
                    }
                }
                when (copied) {
                    0 -> { missing++; entry.put("status", "base_unreadable") }
                    paths.size -> { complete++; entry.put("status", "complete") }
                    else -> { partial++; entry.put("status", "split_missing") }
                }
            }
            val prefs = app.getSharedPreferences("FreedLauncherPrefs", Context.MODE_PRIVATE)
            val report = JSONObject().apply {
                put("format", "freed-q8-apk-export-v1")
                put("device", JSONObject().put("manufacturer", Build.MANUFACTURER).put("model", Build.MODEL)
                    .put("release", Build.VERSION.RELEASE).put("sdk", Build.VERSION.SDK_INT).put("build", Build.DISPLAY))
                put("homeCandidates", JSONArray(catalog.filter { it.home }.map { it.packageName }))
                put("vendorAudioServices", JSONArray().apply {
                    vendorAudioServices().forEach { (action, info) ->
                        put(JSONObject().put("action", action).put("package", info.packageName)
                            .put("component", info.name).put("exported", info.exported).put("enabled", info.enabled)
                            .put("permission", info.permission ?: JSONObject.NULL))
                    }
                })
                if (Q8Protocol.supported(Build.MANUFACTURER, Build.MODEL, Build.DISPLAY, Build.VERSION.SDK_INT)) {
                    put("q8AudioState", JSONObject().apply {
                        listOf("mcu_system_volume", "mcu_max_volume", "mcu_mute_state").forEach { key ->
                            put(key, runCatching { Settings.System.getInt(app.contentResolver, key) }.getOrNull() ?: JSONObject.NULL)
                        }
                    })
                }
                // System package names and labels are sufficient to identify vendor modules; no private app data.
                put("systemApps", JSONArray().apply { catalog.filter { it.system }.forEach {
                    put(JSONObject().put("package", it.packageName).put("label", it.label).put("suggested", it.suggested))
                } })
                put("selectedPackages", selected)
                put("freedUiSettings", JSONObject().apply {
                    put("wallpaperIndex", prefs.getInt("wp_index", 0))
                    put("returnToFreed", prefs.getBoolean("return_to_freed", true))
                    put("nightAppearance", prefs.getString("night_appearance", "original"))
                    val matched = Q8Protocol.supported(Build.MANUFACTURER, Build.MODEL, Build.DISPLAY, Build.VERSION.SDK_INT)
                    put("volumeMode", prefs.getString("audio_volume_mode_v2", null)
                        ?: if (matched) "Q8_KEYS" else prefs.getString("audio_volume_mode", "AUTO"))
                    put("q8BluetoothDirect", matched && prefs.getBoolean("q8_bluetooth_direct", true))
                    put("shortcuts", JSONArray().apply { repeat(5) { i ->
                        put(JSONObject().put("slot", i + 1).put("package", prefs.getString("slot_$i", null) ?: JSONObject.NULL)
                            .put("component", prefs.getString("slot_component_$i", null) ?: JSONObject.NULL))
                    } })
                })
            }
            val bytes = report.toString(2).toByteArray(Charsets.UTF_8)
            bytes.inputStream().use { ApkArchive.writeEntry(zip, "report.json", it, cancelled) }
            ApkArchive.checkCancellation(cancelled)
        }
        return ExportResult(complete, partial, missing)
    }
}
