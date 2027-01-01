package com.example.freedlauncher

/** Presentation only: does not issue audio commands or persist personal media metadata. */
internal data class TrackDisplay(val title: String, val subtitle: String)

internal data class VolumeReading(val current: Int, val maximum: Int, val muted: Boolean) {
    val progress: Int get() = (current.toLong() * 100 / maximum).toInt()
}

internal object MediaDisplayPolicy {
    const val VOLUME_VISIBLE_MS = 3000L

    fun clean(value: CharSequence?): String? = value?.toString()?.take(512)
        ?.filterNot { Character.isISOControl(it) || it in '\u202A'..'\u202E' || it in '\u2066'..'\u2069' }
        ?.trim()?.takeIf { it.isNotBlank() }

    fun track(title: CharSequence?, artist: CharSequence?, source: String, playing: Boolean): TrackDisplay? {
        val name = clean(title)
        val performer = clean(artist)
        if (name == null && performer == null && !playing) return null
        return TrackDisplay(name ?: if (source == "Bluetooth") "Bluetooth-аудио" else "Музыка",
            listOfNotNull(performer, source, if (!playing) "Пауза" else null).joinToString(" · "))
    }

    /** Active Android player wins; a connected, playing OEM player wins over a paused Android player. */
    fun select(android: TrackDisplay?, androidPlaying: Boolean, bluetooth: TrackDisplay?, bluetoothPlaying: Boolean): TrackDisplay? =
        if (androidPlaying && android != null) android
        else if (bluetoothPlaying && bluetooth != null) bluetooth
        else bluetooth ?: android

    fun volume(current: Int?, maximum: Int?, muted: Boolean, maxAllowed: Int = Int.MAX_VALUE): VolumeReading? {
        if (current == null || maximum == null || maximum !in 1..maxAllowed || current !in 0..maximum) return null
        return VolumeReading(current, maximum, muted)
    }
}
