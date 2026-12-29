package com.example.freedlauncher

import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

enum class WeatherType { CLEAR, CLOUDY, RAIN, SNOW }

data class WeatherConditions(val type: WeatherType, val isDay: Boolean)

/** Fetches current conditions only. Coordinates are rounded to about 1 km. */
internal object WeatherClient {
    private const val TIMEOUT_MS = 8_000

    internal fun requestUrl(latitude: Double, longitude: Double): URL {
        require(latitude.isFinite() && latitude in -90.0..90.0)
        require(longitude.isFinite() && longitude in -180.0..180.0)
        val lat = String.format(Locale.US, "%.2f", latitude)
        val lon = String.format(Locale.US, "%.2f", longitude)
        return URL("https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon&current=weather_code,is_day")
    }

    fun fetch(latitude: Double, longitude: Double): WeatherConditions {
        val connection = requestUrl(latitude, longitude).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = TIMEOUT_MS
            connection.readTimeout = TIMEOUT_MS
            connection.requestMethod = "GET"
            connection.setRequestProperty("Accept", "application/json")
            val status = connection.responseCode
            if (status !in 200..299) throw IOException("Weather service returned HTTP $status")
            return connection.inputStream.bufferedReader(Charsets.UTF_8).use { parseResponse(it.readText()) }
        } finally {
            connection.disconnect()
        }
    }

    internal fun parseResponse(response: String): WeatherConditions {
        val current = JSONObject(response).getJSONObject("current")
        val type = when (val code = current.getInt("weather_code")) {
            0, 1 -> WeatherType.CLEAR
            2, 3, 45, 48 -> WeatherType.CLOUDY
            71, 73, 75, 77, 85, 86 -> WeatherType.SNOW
            51, 53, 55, 56, 57, 61, 63, 65, 66, 67, 80, 81, 82, 95, 96, 99 -> WeatherType.RAIN
            else -> throw IOException("Unsupported weather code: $code")
        }
        val isDay = when (current.getInt("is_day")) {
            0 -> false
            1 -> true
            else -> throw IOException("Invalid day/night indicator")
        }
        return WeatherConditions(type, isDay)
    }
}
