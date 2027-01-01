package com.example.freedlauncher

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.text.Editable
import android.text.TextWatcher
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CancellationException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt

/** Local, opt-in extraction. The Android file picker grants access only to the user's chosen file. */
internal class ApkExportUi(private val activity: AppCompatActivity) {
    companion object {
        const val REQUEST_CREATE_ARCHIVE = 202
        private const val PENDING_PACKAGES = "pending_apk_export_packages"
        private const val PENDING_NAME = "pending_apk_export_name"
    }

    private val app = activity.applicationContext
    private val prefs = app.getSharedPreferences("FreedLauncherPrefs", Context.MODE_PRIVATE)
    private val exporter = ApkExporter(app)
    private val worker = Executors.newSingleThreadExecutor()
    private var busy = false
    private var cancellation: AtomicBoolean? = null
    private var progressDialog: AlertDialog? = null

    private fun dp(value: Int) = (value * activity.resources.displayMetrics.density).roundToInt()
    private fun alive() = !activity.isFinishing && !activity.isDestroyed
    private fun toast(text: String) = Toast.makeText(activity, text, Toast.LENGTH_LONG).show()

    fun showAppSelection() {
        if (busy) { toast("Извлечение уже выполняется"); return }
        val catalog = try { exporter.candidates() } catch (_: RuntimeException) {
            toast("Не удалось прочитать список приложений"); return
        }
        if (catalog.isEmpty()) { toast("Нет доступных приложений для извлечения"); return }
        // Suggested vendor apps are preselected, but the complete list is always editable.
        val selected = catalog.filter { it.suggested }.map { it.packageName }.toMutableSet()
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(10), dp(20), dp(4))
        }
        root.addView(TextView(activity).apply {
            text = "Выберите Bluetooth-воспроизведение, заводской лаунчер и DSP. ★ — подходящие приложения. " +
                "Будут сохранены только APK и открытые сведения о пакетах, без личных данных приложений."
            textSize = 14f
        })
        val search = EditText(activity).apply {
            hint = "Найти приложение или пакет"
            setSingleLine(true)
            textSize = 16f
        }
        root.addView(search, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val count = TextView(activity).apply { textSize = 13f }
        root.addView(count)
        val list = ListView(activity).apply { choiceMode = ListView.CHOICE_MODE_MULTIPLE }
        val listHeight = minOf(dp(300), (activity.window.decorView.height.takeIf { it > 0 }
            ?: activity.resources.displayMetrics.heightPixels) / 2)
        root.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, listHeight))
        var visible = catalog
        fun updateCount() { count.text = "Выбрано: ${selected.size}" }
        fun filter(query: String) {
            val q = query.trim().lowercase(Locale.ROOT)
            visible = catalog.filter { q.isEmpty() || it.label.lowercase(Locale.ROOT).contains(q) ||
                it.packageName.lowercase(Locale.ROOT).contains(q) }
            list.adapter = ArrayAdapter(activity, android.R.layout.simple_list_item_multiple_choice,
                visible.map { "${if (it.suggested) "★ " else ""}${it.label}\n${it.packageName}" })
            list.clearChoices()
            visible.forEachIndexed { index, item -> list.setItemChecked(index, item.packageName in selected) }
            updateCount()
        }
        list.setOnItemClickListener { _, _, position, _ ->
            val pkg = visible[position].packageName
            if (list.isItemChecked(position)) selected.add(pkg) else selected.remove(pkg)
            updateCount()
        }
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = filter(s?.toString().orEmpty())
            override fun afterTextChanged(s: Editable?) = Unit
        })
        filter("")
        val builder = AlertDialog.Builder(activity)
            .setTitle("Извлечь APK на флешку")
            .setView(root)
            .setPositiveButton("Выбрать папку / USB", null)
            .setNegativeButton("Отмена", null)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) builder.setNeutralButton("В Загрузки", null)
        val dialog = builder.create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                if (selected.isEmpty()) toast("Выберите хотя бы одно приложение")
                else { dialog.dismiss(); chooseDestination(selected.toSet()) }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                if (selected.isEmpty()) toast("Выберите хотя бы одно приложение")
                else { dialog.dismiss(); startExport(selected.toSet(), archiveName(), null, true) }
            }
        }
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
        dialog.show()
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
        root.isFocusableInTouchMode = true
        root.requestFocus()
    }

    private fun archiveName(): String = "FreedLauncher-Q8-export_${SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())}.zip"

    private fun chooseDestination(packages: Set<String>) {
        val name = archiveName()
        // Keep only package names in preferences while the external picker is open, including after recreation.
        prefs.edit().putStringSet(PENDING_PACKAGES, packages).putString(PENDING_NAME, name).apply()
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/zip"
            putExtra(Intent.EXTRA_TITLE, name)
            putExtra(Intent.EXTRA_LOCAL_ONLY, true)
            addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try {
            @Suppress("DEPRECATION")
            activity.startActivityForResult(intent, REQUEST_CREATE_ARCHIVE)
        } catch (_: ActivityNotFoundException) {
            destinationUnavailable(packages, name)
        } catch (_: SecurityException) {
            destinationUnavailable(packages, name)
        }
    }

    private fun destinationUnavailable(packages: Set<String>, name: String) {
        clearPending()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            toast("Системный выбор папки недоступен в прошивке")
            return
        }
        AlertDialog.Builder(activity).setTitle("Выбор USB недоступен")
            .setMessage("Можно сохранить архив во внутреннюю папку Загрузки (Download), затем скопировать на флешку через файловый менеджер.")
            .setPositiveButton("Сохранить в Загрузки") { _, _ -> startExport(packages, name, null, true) }
            .setNegativeButton("Отмена", null).show()
    }

    private fun clearPending() { prefs.edit().remove(PENDING_PACKAGES).remove(PENDING_NAME).apply() }

    fun onDestinationResult(resultCode: Int, data: Intent?) {
        val packages = prefs.getStringSet(PENDING_PACKAGES, emptySet())?.toSet().orEmpty()
        val name = prefs.getString(PENDING_NAME, null) ?: archiveName()
        clearPending()
        if (resultCode != Activity.RESULT_OK) return
        val uri = data?.data
        if (uri == null || packages.isEmpty()) { toast("Выбор не завершён. Повторите извлечение."); return }
        startExport(packages, name, uri, false)
    }

    private fun createDownload(name: String): Uri {
        check(Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "application/zip")
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        return app.contentResolver.insert(MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)
            ?: throw IOException("Не удалось создать файл в Загрузках")
    }

    private fun displayName(uri: Uri, fallback: String): String = runCatching {
        app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }
    }.getOrNull() ?: fallback

    private fun removeIncomplete(uri: Uri, toDownloads: Boolean) {
        if (!toDownloads && runCatching { DocumentsContract.deleteDocument(app.contentResolver, uri) }.getOrDefault(false)) return
        runCatching { app.contentResolver.delete(uri, null, null) }
    }

    private fun startExport(packages: Set<String>, name: String, chosenUri: Uri?, toDownloads: Boolean) {
        if (busy) { toast("Извлечение уже выполняется"); return }
        busy = true
        val cancelled = AtomicBoolean(false)
        cancellation = cancelled
        val progress = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(16), dp(24), dp(16))
        }
        val status = TextView(activity).apply { text = "Подготовка архива…" }
        progress.addView(status)
        progress.addView(ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = true
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        progressDialog = AlertDialog.Builder(activity).setTitle("Извлечение APK")
            .setView(progress).setCancelable(false)
            .setNegativeButton("Отменить") { _, _ -> cancelled.set(true) }.show()
        worker.execute {
            var destination: Uri? = chosenUri
            var message: String
            try {
                ApkArchive.checkCancellation(cancelled::get)
                val uri = chosenUri ?: createDownload(name)
                destination = uri
                val output = app.contentResolver.openOutputStream(uri, "w") ?: throw IOException("Нет доступа к файлу")
                val result = output.use { stream ->
                    exporter.export(packages, stream, cancelled::get) { i, total, label ->
                        activity.runOnUiThread { if (alive() && !cancelled.get()) status.text = "$i / $total: $label" }
                    }
                }
                ApkArchive.checkCancellation(cancelled::get)
                if (toDownloads && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val values = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
                    if (app.contentResolver.update(uri, values, null, null) == 0) throw IOException("Не удалось завершить сохранение")
                }
                val file = displayName(uri, name)
                message = "Архив: $file\n${if (toDownloads) "Папка Загрузки (Download). Скопируйте архив на флешку." else "Сохранён в выбранное место."}" +
                    "\n\nПолностью извлечено: ${result.complete}\nЧастично: ${result.partial}\nНедоступно: ${result.missing}" +
                    "\n\nВнутри также report.json с информацией о пакетах. Пришлите весь ZIP-архив."
            } catch (_: CancellationException) {
                destination?.let { removeIncomplete(it, toDownloads) }
                message = "Извлечение отменено."
            } catch (e: Exception) {
                destination?.let { removeIncomplete(it, toDownloads) }
                message = "Не удалось сохранить архив (${e.javaClass.simpleName}). Проверьте свободное место и доступ к флешке, затем повторите."
            }
            activity.runOnUiThread {
                busy = false
                cancellation = null
                progressDialog?.dismiss()
                progressDialog = null
                if (alive()) AlertDialog.Builder(activity).setTitle("Извлечение APK").setMessage(message)
                    .setPositiveButton("Закрыть", null).show()
            }
        }
    }

    fun close() {
        cancellation?.set(true)
        progressDialog?.dismiss()
        progressDialog = null
        worker.shutdownNow()
    }
}
