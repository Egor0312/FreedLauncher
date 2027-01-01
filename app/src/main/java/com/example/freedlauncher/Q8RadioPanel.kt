package com.example.freedlauncher

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import kotlin.math.roundToInt

/** Small, native Android dialog for explicitly operating the active radio. No new home-screen layout. */
internal class Q8RadioPanel(
    private val context: Context,
    private val radio: Q8RadioBridge,
    private val panelVisible: (Boolean) -> Unit,
    private val openNativeRadio: () -> Unit
) {
    private val handler = Handler(Looper.getMainLooper())
    private var dialog: AlertDialog? = null
    private var generation = 0
    private var busy = false
    private var refreshing = false
    private var notice = ""
    private lateinit var frequency: TextView
    private lateinit var status: TextView
    private lateinit var presetList: LinearLayout
    private val controls = mutableListOf<Button>()
    private fun dp(value: Int) = (value * context.resources.displayMetrics.density).roundToInt()

    private val tick = object : Runnable {
        override fun run() {
            if (dialog?.isShowing != true) return
            refresh()
            handler.postDelayed(this, 2500L)
        }
    }

    fun show() {
        if (dialog?.isShowing == true) return
        val token = ++generation
        busy = false
        refreshing = false
        notice = ""
        controls.clear()
        val content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(10), dp(20), dp(8))
        }
        frequency = TextView(context).apply {
            textSize = 26f
            text = "Радио"
            gravity = Gravity.CENTER
        }
        status = TextView(context).apply { textSize = 14f; gravity = Gravity.CENTER; text = "Проверка службы…" }
        content.addView(frequency)
        content.addView(status)
        fun row(first: Pair<String, RadioCommand>, second: Pair<String, RadioCommand>) {
            val line = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            for ((title, command) in listOf(first, second)) {
                Button(context).apply {
                    text = title
                    isEnabled = false
                    setOnClickListener { execute { done -> radio.command(command, done) } }
                }.also {
                    controls.add(it)
                    line.addView(it, LinearLayout.LayoutParams(0, dp(52), 1f))
                }
            }
            content.addView(line)
        }
        row("‹ Станция" to RadioCommand.PRESET_PREVIOUS, "Станция ›" to RadioCommand.PRESET_NEXT)
        row("‹ Поиск" to RadioCommand.SEARCH_PREVIOUS, "Поиск ›" to RadioCommand.SEARCH_NEXT)
        content.addView(TextView(context).apply { text = "Сохранённые станции"; textSize = 16f })
        presetList = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val presetScroll = ScrollView(context).apply {
            isFillViewport = false
            addView(presetList)
        }
        content.addView(presetScroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(110)))
        val outer = ScrollView(context).apply { addView(content) }
        val d = AlertDialog.Builder(context).setTitle("Радио Q8")
            .setView(outer)
            .setPositiveButton("Открыть штатное радио") { _, _ -> openNativeRadio() }
            .setNegativeButton("Закрыть", null)
            .create()
        dialog = d
        d.setOnDismissListener {
            if (token == generation) cleanup()
        }
        panelVisible(true)
        d.show()
        handler.post(tick)
    }

    private fun refresh() {
        if (refreshing || busy || dialog?.isShowing != true) return
        val token = generation
        refreshing = true
        radio.read(includePresets = true) { snapshot ->
            if (token != generation || dialog?.isShowing != true) return@read
            refreshing = false
            val station = snapshot?.station
            frequency.text = station?.label ?: "Радио"
            status.text = listOfNotNull(station?.station, when {
                !radio.active() -> "Сначала включите штатное радио. Источник не меняется автоматически."
                station == null -> "Нет подтверждённых данных: ${radio.status}."
                else -> "Частота считана из штатной службы"
            }, notice.takeIf { it.isNotBlank() }).joinToString("\n")
            controls.forEach { it.isEnabled = !busy && station != null && radio.active() }
            presetList.removeAllViews()
            val presets = snapshot?.presets.orEmpty()
            if (presets.isEmpty()) presetList.addView(TextView(context).apply {
                text = "Список станций недоступен"
            })
            else presets.forEach { preset ->
                presetList.addView(Button(context).apply {
                    text = "${preset.position}. ${preset.station.label}" +
                        (preset.station.station?.let { " · $it" } ?: "")
                    isEnabled = !busy && station != null && radio.active()
                    setOnClickListener { execute { done -> radio.choosePreset(preset, done) } }
                })
            }
        }
    }

    private fun execute(operation: ((String) -> Unit) -> Unit) {
        if (busy || refreshing || !radio.active()) return
        val token = generation
        busy = true
        controls.forEach { it.isEnabled = false }
        for (i in 0 until presetList.childCount) presetList.getChildAt(i).isEnabled = false
        status.text = "Отправляем команду…"
        operation { result ->
            if (token != generation || dialog?.isShowing != true) return@operation
            busy = false
            notice = result
            handler.postDelayed({ if (token == generation) refresh() }, 500L)
        }
    }

    private fun cleanup() {
        generation++
        handler.removeCallbacksAndMessages(null)
        dialog = null
        controls.clear()
        panelVisible(false)
    }

    fun close() { dialog?.dismiss(); if (dialog != null) cleanup() }
}
