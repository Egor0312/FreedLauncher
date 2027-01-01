package com.example.freedlauncher

/** Interoperability identifiers verified against the supplied K2401 JYT APKs.
 * An exact firmware gate prevents using version-dependent transactions on other devices. */
internal object Q8Protocol {
    const val BUILD = "K2401_JYT_S217101.20241122.115919"
    const val BT_ACTION = "com.bt.ACTION_START_SERVICE"
    const val BT_DESCRIPTOR = "com.bt.BTFeature"
    const val BT_PLAY_CONTROL = 23
    const val BT_IS_PLAYING = 24
    const val BT_IS_AVRCP_CONNECTED = 37
    const val BT_IS_HFP_CONNECTED = 35
    // Both exported stock launcher and Bluetooth player define the same read-only query.
    const val BT_QUERY_ID3 = 60
    const val BT_ID3_ACTION = "com.bt.ACTION_AVRCP_MUSIC_ID3"
    const val BT_ID3_TITLE = "extra_avrcp_id3_title"
    const val BT_ID3_ARTIST = "extra_avrcp_id3_artist"
    const val BT_STATE_ACTION = "com.bt.ACTION_A2DP_ESTABLISHED"
    const val BT_PLAY_ACTION = "com.bt.ACTION_BT_MUSIC_PLAY"
    const val BT_PAUSE_ACTION = "com.bt.ACTION_BT_MUSIC_PAUSE"
    const val SETTING_PACKAGE = "com.nwd.setting.service"
    const val SETTING_ACTION = "com.nwd.setting.service.ACTION_SETTING_SERVICE"
    const val SETTING_DESCRIPTOR = "com.nwd.setting.service.SettingFeature"
    const val SET_AUDIO_PARAM = 6
    const val SET_MUTE = 10
    const val SYSTEM_VOLUME_PARAM = 14
    const val KEY_ACTION = "com.nwd.action.ACTION_KEY_VALUE"
    const val KEY_VALUE = "extra_key_value"
    const val KEY_TYPE = "extra_key_type"

    fun supported(manufacturer: String, model: String, build: String, sdk: Int): Boolean =
        manufacturer.equals("Allwinner", ignoreCase = true) &&
            model.startsWith("K2401", ignoreCase = true) && build == BUILD && sdk == 29

    fun bluetoothCommand(command: MediaCommand): Int = when (command) {
        MediaCommand.PREVIOUS -> 3
        MediaCommand.PLAY_PAUSE -> 0
        MediaCommand.NEXT -> 2
    }

    fun volumeKey(command: VolumeCommand): Byte = when (command) {
        VolumeCommand.RAISE -> 14
        VolumeCommand.LOWER -> 15
        VolumeCommand.TOGGLE_MUTE -> 2
    }

    /** Do not invent the current level or the allowed maximum when the firmware doesn't report them. */
    fun volumeTarget(current: Int?, maximum: Int?, command: VolumeCommand): Int? {
        if (current == null || maximum == null || maximum !in 1..127 || current !in 0..maximum ||
            command == VolumeCommand.TOGGLE_MUTE) return null
        return MediaControlPolicy.stepVolume(current, 0, maximum, command)
    }
}
