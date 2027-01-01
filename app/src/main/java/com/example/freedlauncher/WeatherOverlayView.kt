package com.example.freedlauncher

import android.content.Context
import android.graphics.*
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import kotlin.random.Random

class WeatherOverlayView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : View(context, attrs) {

    private var currentWeather = WeatherType.CLEAR
    private var isDay = true
    private val particles = mutableListOf<Particle>()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var lastFrameNanos = 0L
    private var sunGradient: RadialGradient? = null

    private data class Particle(var x: Float, var y: Float, val speedY: Float, val speedX: Float, val size: Float, val alpha: Int)

    fun setWeather(type: WeatherType, daylight: Boolean = true) {
        if (currentWeather != type || isDay != daylight) {
            currentWeather = type
            isDay = daylight
            initParticles()
            invalidate()
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        sunGradient = if (w > 0 && h > 0) RadialGradient(w * 0.85f, h * 0.15f, w * 0.5f,
            Color.argb(65, 255, 215, 130), Color.TRANSPARENT, Shader.TileMode.CLAMP) else null
        initParticles()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        lastFrameNanos = 0L
        if (visibility == VISIBLE) invalidate()
    }

    private fun initParticles() {
        particles.clear()
        lastFrameNanos = 0L
        if (width <= 0 || height <= 0) return
        val count = when (currentWeather) { WeatherType.RAIN -> 90; WeatherType.SNOW -> 65; else -> 0 }
        repeat(count) { particles.add(createParticle(true)) }
    }

    private fun createParticle(randomY: Boolean): Particle {
        val w = width.toFloat()
        val h = height.toFloat()
        val scale = (h / 720f).coerceIn(0.5f, 2f)
        return when (currentWeather) {
            WeatherType.RAIN -> Particle(Random.nextFloat() * w, if (randomY) Random.nextFloat() * h else -20f * scale, (Random.nextFloat() * 14f + 16f) * scale, -2.5f * scale, (Random.nextFloat() * 12f + 14f) * scale, Random.nextInt(90, 170))
            WeatherType.SNOW -> Particle(Random.nextFloat() * w, if (randomY) Random.nextFloat() * h else -10f * scale, (Random.nextFloat() * 2.5f + 1.5f) * scale, (Random.nextFloat() * 1.6f - 0.8f) * scale, (Random.nextFloat() * 4f + 3f) * scale, Random.nextInt(140, 230))
            else -> Particle(0f, 0f, 0f, 0f, 0f, 0)
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        when (currentWeather) {
            WeatherType.CLEAR -> {
                if (isDay) {
                    paint.alpha = 255
                    paint.shader = sunGradient
                    canvas.drawRect(0f, 0f, w, h, paint)
                    paint.shader = null
                }
            }
            WeatherType.CLOUDY -> canvas.drawColor(Color.argb(45, 20, 28, 38))
            WeatherType.RAIN, WeatherType.SNOW -> {
                val now = SystemClock.elapsedRealtimeNanos()
                val frameScale = if (lastFrameNanos == 0L) 1f else ((now - lastFrameNanos) / 16_666_667f).coerceIn(0f, 3f)
                lastFrameNanos = now
                val rain = currentWeather == WeatherType.RAIN
                canvas.drawColor(if (rain) Color.argb(55, 10, 16, 26) else Color.argb(35, 15, 22, 34))
                paint.strokeWidth = 2.5f * (h / 720f).coerceIn(0.5f, 2f)
                for (i in particles.indices) {
                    val p = particles[i]
                    if (rain) {
                        paint.color = Color.argb(p.alpha, 190, 220, 255)
                        canvas.drawLine(p.x, p.y, p.x + p.speedX, p.y + p.size, paint)
                    } else {
                        paint.color = Color.argb(p.alpha, 255, 255, 255)
                        canvas.drawCircle(p.x, p.y, p.size, paint)
                    }
                    p.x += p.speedX * frameScale
                    p.y += p.speedY * frameScale
                    if (p.y > h || p.x < -p.size || p.x > w + p.size) particles[i] = createParticle(false)
                }
                // Keep the low-power head unit responsive; movement is still elapsed-time based.
                if (isShown && windowVisibility == VISIBLE) postInvalidateDelayed(33L)
            }
        }
    }
}
