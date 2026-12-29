package com.example.freedlauncher

import android.content.Context
import android.graphics.*
import android.util.AttributeSet
import android.view.View
import org.json.JSONObject
import java.net.URL
import kotlin.concurrent.thread
import kotlin.random.Random

class WeatherOverlayView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : View(context, attrs) {

    enum class WeatherType { CLEAR, CLOUDY, RAIN, SNOW }
    private var currentWeather = WeatherType.CLEAR
    private val particles = mutableListOf<Particle>()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    private data class Particle(var x: Float, var y: Float, var speedY: Float, var speedX: Float, var size: Float, var alpha: Int)

    init { initParticles() }

    fun setWeather(type: WeatherType) {
        if (currentWeather != type) {
            currentWeather = type
            initParticles()
            invalidate()
        }
    }

    fun updateWeatherFromApi(lat: Double, lon: Double) {
        thread {
            try {
                val url = "https://open-meteo.com"
                val response = URL(url).readText()
                val code = JSONObject(response).getJSONObject("current_weather").getInt("weathercode")
                val detected = when (code) {
                    0, 1 -> WeatherType.CLEAR
                    2, 3, 45, 48 -> WeatherType.CLOUDY
                    in 71..77, 85, 86 -> WeatherType.SNOW
                    else -> WeatherType.RAIN
                }
                post { setWeather(detected) }
            } catch (_: Exception) {}
        }
    }

    private fun initParticles() {
        particles.clear()
        val count = when (currentWeather) { WeatherType.RAIN -> 90; WeatherType.SNOW -> 65; else -> 0 }
        for (i in 0 until count) particles.add(createParticle(true))
    }

    private fun createParticle(randomY: Boolean): Particle {
        val w = if (width > 0) width.toFloat() else 1280f
        val h = if (height > 0) height.toFloat() else 720f
        return when (currentWeather) {
            WeatherType.RAIN -> Particle(Random.nextFloat() * w, if (randomY) Random.nextFloat() * h else -20f, Random.nextFloat() * 14f + 16f, -2.5f, Random.nextFloat() * 12f + 14f, Random.nextInt(90, 170))
            WeatherType.SNOW -> Particle(Random.nextFloat() * w, if (randomY) Random.nextFloat() * h else -10f, Random.nextFloat() * 2.5f + 1.5f, Random.nextFloat() * 1.6f - 0.8f, Random.nextFloat() * 4f + 3f, Random.nextInt(140, 230))
            else -> Particle(0f, 0f, 0f, 0f, 0f, 0)
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        when (currentWeather) {
            WeatherType.CLEAR -> {
                paint.shader = RadialGradient(w * 0.85f, h * 0.15f, w * 0.5f, Color.argb(65, 255, 215, 130), Color.TRANSPARENT, Shader.TileMode.CLAMP)
                canvas.drawRect(0f, 0f, w, h, paint)
                paint.shader = null
            }
            WeatherType.CLOUDY -> canvas.drawColor(Color.argb(45, 20, 28, 38))
            WeatherType.RAIN -> {
                canvas.drawColor(Color.argb(55, 10, 16, 26))
                paint.strokeWidth = 2.5f
                for (p in particles) {
                    paint.color = Color.argb(p.alpha, 190, 220, 255)
                    canvas.drawLine(p.x, p.y, p.x + p.speedX, p.y + p.size, paint)
                    p.x += p.speedX; p.y += p.speedY
                    if (p.y > h) { val r = createParticle(false); p.x = r.x; p.y = r.y }
                }
                postInvalidateOnAnimation()
            }
            WeatherType.SNOW -> {
                canvas.drawColor(Color.argb(35, 15, 22, 34))
                for (p in particles) {
                    paint.color = Color.argb(p.alpha, 255, 255, 255)
                    canvas.drawCircle(p.x, p.y, p.size, paint)
                    p.x += p.speedX; p.y += p.speedY
                    if (p.y > h) { val r = createParticle(false); p.x = r.x; p.y = r.y }
                }
                postInvalidateOnAnimation()
            }
        }
    }
}
