package com.example.freedlauncher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.Locale

class WeatherClientTest {
    @Test
    fun `maps all documented WMO conditions and daylight`() {
        val cases = mapOf(
            WeatherType.CLEAR to listOf(0, 1),
            WeatherType.CLOUDY to listOf(2, 3, 45, 48),
            WeatherType.RAIN to listOf(51, 53, 55, 56, 57, 61, 63, 65, 66, 67, 80, 81, 82, 95, 96, 99),
            WeatherType.SNOW to listOf(71, 73, 75, 77, 85, 86)
        )
        cases.forEach { (type, codes) ->
            codes.forEach { code ->
                assertEquals(WeatherConditions(type, true), WeatherClient.parseResponse("""{"current":{"weather_code":$code,"is_day":1}}"""))
                assertEquals(WeatherConditions(type, false), WeatherClient.parseResponse("""{"current":{"weather_code":$code,"is_day":0}}"""))
            }
        }
    }

    @Test
    fun `uses forecast endpoint and locale independent rounded coordinates`() {
        val originalLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.GERMANY)
            val url = WeatherClient.requestUrl(45.2102, 36.7128)
            assertEquals("https", url.protocol)
            assertEquals("api.open-meteo.com", url.host)
            assertEquals("/v1/forecast", url.path)
            assertTrue(url.query.contains("latitude=45.21&longitude=36.71"))
            assertTrue(url.query.contains("current=weather_code,is_day"))
            assertFalse(url.query.contains("45,21"))
        } finally {
            Locale.setDefault(originalLocale)
        }
    }

    @Test(expected = IOException::class)
    fun `unknown weather code is not rendered as rain`() {
        WeatherClient.parseResponse("""{"current":{"weather_code":100,"is_day":1}}""")
    }

    @Test(expected = IllegalArgumentException::class)
    fun `rejects invalid coordinates`() {
        WeatherClient.requestUrl(91.0, 0.0)
    }
}
