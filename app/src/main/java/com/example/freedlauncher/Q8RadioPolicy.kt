package com.example.freedlauncher

import java.util.Locale

/** Interoperability data from the supplied firmware's radio client; not OEM implementation code. */
internal data class RadioStation(val band: Int, val frequency: Int, val station: String?) {
    val label: String get() = Q8RadioPolicy.frequencyLabel(band, frequency) ?: "Радио"
}

internal data class RadioPreset(val position: Int, val station: RadioStation)
internal data class RadioSnapshot(val station: RadioStation?, val presets: List<RadioPreset> = emptyList())

internal enum class RadioCommand(val transaction: Int, val forward: Boolean) {
    PRESET_PREVIOUS(26, false), PRESET_NEXT(26, true),
    SEARCH_PREVIOUS(4, false), SEARCH_NEXT(4, true)
}

internal object Q8RadioPolicy {
    const val RADIO_SOURCE = 4
    const val ACTION = "com.nwd.radio.service.ACTION_RADIO_SERVICE"
    const val PACKAGE = "com.nwd.radio.service"
    const val SERVICE = "com.nwd.radio.service.RadioService"
    const val DESCRIPTOR = "com.nwd.radio.service.RadioFeature"
    const val GET_CURRENT = 2
    const val GET_PRESETS = 21
    const val SET_FREQUENCY = 1

    fun active(source: Int?) = source == RADIO_SOURCE

    // OEM FM frequencies are hundredths of MHz; AM frequencies are in kHz.
    fun frequencyLabel(band: Int, frequency: Int): String? = when {
        band in 0..2 && frequency in 6500..10800 -> "FM${band + 1} ${String.format(Locale.US, "%.2f", frequency / 100.0)} МГц"
        band in 3..4 && frequency in 150..1800 -> "AM${band - 2} $frequency кГц"
        else -> null
    }

    fun station(band: Int, frequency: Int, name: String?): RadioStation? =
        if (frequencyLabel(band, frequency) != null)
            RadioStation(band, frequency, MediaDisplayPolicy.clean(name)?.take(80)) else null

    /** Do not tune a stale preset if the list changed externally. Position is one-based. */
    fun samePreset(previous: RadioPreset, live: RadioPreset?): Boolean =
        live != null && previous.position == live.position && previous.position in 1..24 &&
            previous.station.band == live.station.band && previous.station.frequency == live.station.frequency

    fun display(snapshot: RadioSnapshot?): TrackDisplay? = snapshot?.station?.let {
        TrackDisplay(it.label, listOfNotNull(it.station, "Радио").joinToString(" · "))
    }
}
