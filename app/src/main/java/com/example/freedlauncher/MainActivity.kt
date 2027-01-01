package com.example.freedlauncher

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextUtils
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import java.util.concurrent.Executors
import java.util.concurrent.Future
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity(), LocationListener {

    companion object {
        private const val TAG = "FreedLauncher"
        private const val CARD_COUNT = 6
        private const val REQUEST_LOCATION_PERMISSION = 100
        private const val WEATHER_REFRESH_MS = 30 * 60 * 1000L
        private const val WEATHER_RETRY_MS = 5 * 60 * 1000L
        private const val WEATHER_CHECK_MS = 60 * 1000L
        private const val MAX_LOCATION_AGE_MS = 2 * 60 * 60 * 1000L
        private const val LOCATION_DISTANCE_METERS = 5000f
    }

    private lateinit var weatherOverlay: WeatherOverlayView
    private lateinit var locationManager: LocationManager
    private lateinit var rootLayout: RelativeLayout
    private lateinit var cardsContainer: LinearLayout
    private lateinit var bottomScroll: HorizontalScrollView
    private var demoModeIndex = 0

    private val weatherHandler = Handler(Looper.getMainLooper())
    private val weatherExecutor = Executors.newSingleThreadExecutor()
    private var weatherRequest: Future<*>? = null
    private var requestGeneration = 0L
    private var started = false
    private var trackingLocation = false
    private var latestLocation: Location? = null
    private var lastRequestedLocation: Location? = null
    private var lastAttemptAt: Long? = null
    private var lastAttemptFailed = false
    private var weatherErrorShown = false

    private var layoutWidthDp = 0f
    private var layoutHeightDp = 0f
    private var compactLayout = false

    private val weatherRefresh = object : Runnable {
        override fun run() {
            if (!started) return
            if (!trackingLocation && hasLocationPermission()) startGpsTracking()
            refreshWeatherIfNeeded()
            weatherHandler.postDelayed(this, WEATHER_CHECK_MS)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        window.clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
        window.statusBarColor = Color.TRANSPARENT

        rootLayout = findViewById(R.id.rootLayout)
        weatherOverlay = findViewById(R.id.weatherOverlay)
        cardsContainer = findViewById(R.id.cardsContainer)
        bottomScroll = findViewById(R.id.bottomScroll)
        val btnAllApps = findViewById<Button>(R.id.btnAllApps)
        val topBar = findViewById<LinearLayout>(R.id.topBar)
        locationManager = getSystemService(Context.LOCATION_SERVICE) as LocationManager

        val wallpapers = intArrayOf(
            R.drawable.wallpaper_freed_1,
            R.drawable.wallpaper_freed_2,
            R.drawable.wallpaper_freed_3
        )
        val prefs = getSharedPreferences("FreedLauncherPrefs", Context.MODE_PRIVATE)
        var currentWpIndex = Math.floorMod(prefs.getInt("wp_index", 0), wallpapers.size)
        rootLayout.setBackgroundResource(wallpapers[currentWpIndex])

        topBar.setOnClickListener {
            currentWpIndex = (currentWpIndex + 1) % wallpapers.size
            rootLayout.setBackgroundResource(wallpapers[currentWpIndex])
            prefs.edit().putInt("wp_index", currentWpIndex).apply()
        }

        topBar.setOnLongClickListener {
            val modes = WeatherType.values()
            demoModeIndex = (demoModeIndex + 1) % modes.size
            val selected = modes[demoModeIndex]
            weatherOverlay.setWeather(selected, true)
            Toast.makeText(this, "Погода: ${selected.name}", Toast.LENGTH_SHORT).show()
            true
        }

        val cardBg = {
            GradientDrawable().apply {
                setColor(Color.parseColor("#99181D24"))
                cornerRadius = dp(28).toFloat()
                setStroke(dp(2), Color.parseColor("#4DFFFFFF"))
            }
        }

        val audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        findViewById<LinearLayout>(R.id.volumePanel).background = cardBg()
        findViewById<LinearLayout>(R.id.mediaPanel).background = cardBg()

        findViewById<Button>(R.id.btnVolUp).setOnClickListener {
            audioManager.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
        }
        findViewById<Button>(R.id.btnVolDown).setOnClickListener {
            audioManager.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
        }
        findViewById<Button>(R.id.btnVolMute).setOnClickListener {
            audioManager.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_TOGGLE_MUTE, AudioManager.FLAG_SHOW_UI)
        }

        fun sendMediaKey(keyCode: Int) {
            audioManager.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
            audioManager.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
        }
        findViewById<Button>(R.id.btnPrevTrack).setOnClickListener { sendMediaKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS) }
        findViewById<Button>(R.id.btnPlayPause).setOnClickListener { sendMediaKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) }
        findViewById<Button>(R.id.btnNextTrack).setOnClickListener { sendMediaKey(KeyEvent.KEYCODE_MEDIA_NEXT) }
        btnAllApps.setOnClickListener { showAppPickerDialog { pkg -> launchApp(pkg) } }

        val config = resources.configuration
        configureLayout(config.screenWidthDp.toFloat(), config.screenHeightDp.toFloat())
        rootLayout.addOnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
            val width = right - left
            val height = bottom - top
            if (width > 0 && height > 0 && (width != oldRight - oldLeft || height != oldBottom - oldTop)) {
                val density = resources.displayMetrics.density
                configureLayout(width / density, height / density)
            }
        }

        if (!hasLocationPermission() && savedInstanceState == null) {
            ActivityCompat.requestPermissions(this,
                arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION),
                REQUEST_LOCATION_PERMISSION)
        }
    }

    override fun onStart() {
        super.onStart()
        started = true
        startGpsTracking()
        weatherHandler.post(weatherRefresh)
    }

    override fun onResume() {
        super.onResume()
        renderCards()
    }

    override fun onStop() {
        started = false
        weatherHandler.removeCallbacks(weatherRefresh)
        if (trackingLocation) {
            try {
                locationManager.removeUpdates(this)
            } catch (e: SecurityException) {
                Log.w(TAG, "Could not remove location updates", e)
            }
            trackingLocation = false
        }
        latestLocation = null
        requestGeneration++
        if (weatherRequest != null) {
            weatherRequest?.cancel(true)
            weatherRequest = null
            lastAttemptAt = null
        }
        super.onStop()
    }

    override fun onDestroy() {
        weatherExecutor.shutdownNow()
        weatherHandler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    private fun hasFineLocationPermission() =
        ActivityCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun hasLocationPermission() = hasFineLocationPermission() ||
        ActivityCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission")
    private fun startGpsTracking() {
        if (!started || trackingLocation || !hasLocationPermission()) return
        val providers = buildList {
            if (hasFineLocationPermission()) add(LocationManager.GPS_PROVIDER)
            add(LocationManager.NETWORK_PROVIDER)
        }
        for (provider in providers) {
            try {
                if (!locationManager.isProviderEnabled(provider)) continue
                locationManager.getLastKnownLocation(provider)?.let(::acceptLocation)
                locationManager.requestLocationUpdates(provider, WEATHER_REFRESH_MS, 0f, this)
                trackingLocation = true
            } catch (e: SecurityException) {
                Log.w(TAG, "Location permission unavailable for $provider", e)
            } catch (e: IllegalArgumentException) {
                Log.w(TAG, "Location provider unavailable: $provider", e)
            }
        }
        refreshWeatherIfNeeded()
    }

    private fun acceptLocation(location: Location) {
        val age = SystemClock.elapsedRealtime() - location.elapsedRealtimeNanos / 1_000_000L
        if (age < 0L || age > MAX_LOCATION_AGE_MS) return
        val previous = latestLocation
        if (previous == null || location.elapsedRealtimeNanos >= previous.elapsedRealtimeNanos) {
            latestLocation = Location(location)
        }
    }

    override fun onLocationChanged(location: Location) {
        if (!started || !hasLocationPermission()) return
        acceptLocation(location)
        refreshWeatherIfNeeded()
    }

    // Explicit overrides also support Android versions before these methods had defaults.
    override fun onProviderEnabled(provider: String) = Unit
    override fun onProviderDisabled(provider: String) = Unit
    @Suppress("DEPRECATION")
    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_LOCATION_PERMISSION && hasLocationPermission()) startGpsTracking()
    }

    private fun refreshWeatherIfNeeded() {
        if (!started || !hasLocationPermission() || weatherRequest != null) return
        val location = latestLocation ?: return
        val now = SystemClock.elapsedRealtime()
        val lastAttempt = lastAttemptAt
        val moved = lastRequestedLocation?.distanceTo(location)?.let { it >= LOCATION_DISTANCE_METERS } ?: true
        val delay = if (lastAttemptFailed) WEATHER_RETRY_MS else WEATHER_REFRESH_MS
        if (lastAttempt != null && now - lastAttempt < delay && (!moved || lastAttemptFailed)) return

        lastAttemptAt = now
        lastRequestedLocation = Location(location)
        val generation = ++requestGeneration
        weatherRequest = weatherExecutor.submit {
            try {
                val conditions = WeatherClient.fetch(location.latitude, location.longitude)
                weatherHandler.post {
                    if (started && generation == requestGeneration) {
                        weatherRequest = null
                        lastAttemptFailed = false
                        weatherErrorShown = false
                        if (hasLocationPermission()) weatherOverlay.setWeather(conditions.type, conditions.isDay)
                    }
                }
            } catch (e: Exception) {
                // Do not log request URLs or coordinates.
                Log.w(TAG, "Weather update failed (${e.javaClass.simpleName})")
                weatherHandler.post {
                    if (started && generation == requestGeneration) {
                        weatherRequest = null
                        lastAttemptFailed = true
                        if (!weatherErrorShown) {
                            weatherErrorShown = true
                            Toast.makeText(this, "Не удалось обновить погоду. Повторим позже.", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()

    /** Keep the original desktop layout; put the two control groups beside each other on short screens. */
    private fun configureLayout(widthDp: Float, heightDp: Float) {
        layoutWidthDp = widthDp
        layoutHeightDp = heightDp
        compactLayout = heightDp < 520f
        val edge = if (compactLayout) 12 else 24
        val topBar = findViewById<LinearLayout>(R.id.topBar)
        topBar.layoutParams = (topBar.layoutParams as RelativeLayout.LayoutParams).apply {
            topMargin = dp(if (compactLayout) 4 else 8)
        }
        findViewById<TextClock>(R.id.timeClock).textSize = if (compactLayout) 42f else 60f
        findViewById<TextClock>(R.id.dateClock).textSize = if (compactLayout) 15f else 18f
        val allApps = findViewById<Button>(R.id.btnAllApps)
        allApps.setPadding(dp(edge), 0, dp(edge), 0)
        allApps.layoutParams = (allApps.layoutParams as RelativeLayout.LayoutParams).apply {
            marginStart = dp(edge)
            topMargin = dp(if (compactLayout) 12 else 24)
            height = dp(if (compactLayout) 48 else 52)
        }
        bottomScroll.setPadding(dp(edge), 0, dp(edge), dp(edge))
        val controls = findViewById<LinearLayout>(R.id.rightControls)
        controls.orientation = if (compactLayout) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        controls.layoutParams = (controls.layoutParams as RelativeLayout.LayoutParams).apply {
            width = dp(if (compactLayout) 168 else 104)
            marginEnd = dp(edge)
            // Keep the right controls at their previous height, independent of the moved clock.
            topMargin = dp(if (compactLayout) 10 else 30)
            bottomMargin = dp(if (compactLayout) 4 else 16)
        }
        val matchParent = ViewGroup.LayoutParams.MATCH_PARENT
        val volumePanel = findViewById<LinearLayout>(R.id.volumePanel)
        val mediaPanel = findViewById<LinearLayout>(R.id.mediaPanel)
        if (compactLayout) {
            volumePanel.layoutParams = LinearLayout.LayoutParams(0, matchParent, 1f).apply { marginEnd = dp(8) }
            mediaPanel.layoutParams = LinearLayout.LayoutParams(0, matchParent, 1f)
        } else {
            volumePanel.layoutParams = LinearLayout.LayoutParams(matchParent, 0, 1f).apply { bottomMargin = dp(12) }
            mediaPanel.layoutParams = LinearLayout.LayoutParams(matchParent, 0, 1f)
        }
        for (id in intArrayOf(R.id.btnVolUp, R.id.btnVolDown)) {
            findViewById<Button>(id).textSize = if (compactLayout) 26f else 34f
        }
        for (id in intArrayOf(R.id.btnVolMute, R.id.btnPrevTrack, R.id.btnPlayPause, R.id.btnNextTrack)) {
            findViewById<Button>(id).textSize = if (compactLayout) 20f else 24f
        }
        renderCards()
    }

    private fun renderCards() {
        cardsContainer.removeAllViews()
        val prefs = getSharedPreferences("FreedLauncherPrefs", Context.MODE_PRIVATE)
        val pm = packageManager
        val gap = if (compactLayout) 8 else 16
        val edge = if (compactLayout) 12 else 24
        val cardWidth = ((layoutWidthDp - 2 * edge - (CARD_COUNT - 1) * gap) / CARD_COUNT)
            .roundToInt().coerceIn(88, 190)
        val cardHeight = (layoutHeightDp * 0.21f).roundToInt().coerceIn(72, 145)
        val iconSize = (cardHeight * 0.52f).roundToInt().coerceIn(36, 76)
        val padding = if (compactLayout) 4 else 12

        for (i in 0 until CARD_COUNT) {
            val key = "slot_$i"
            val savedPkg = prefs.getString(key, null)
            val appInfo = savedPkg?.let {
                try {
                    if (pm.getLaunchIntentForPackage(it) != null) pm.getApplicationInfo(it, 0) else null
                } catch (_: PackageManager.NameNotFoundException) {
                    null
                }
            }
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(dp(padding), dp(padding), dp(padding), dp(padding))
                layoutParams = LinearLayout.LayoutParams(dp(cardWidth), dp(cardHeight)).apply {
                    marginEnd = if (i == CARD_COUNT - 1) 0 else dp(gap)
                }
                setBackgroundColor(Color.TRANSPARENT)
                isFocusable = true
            }
            val iconView = ImageView(this).apply { layoutParams = LinearLayout.LayoutParams(dp(iconSize), dp(iconSize)) }
            val titleView = TextView(this).apply {
                setTextColor(Color.WHITE)
                textSize = if (compactLayout) 13f else 15f
                gravity = Gravity.CENTER
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setShadowLayer(dp(6).toFloat(), dp(2).toFloat(), dp(2).toFloat(), Color.BLACK)
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(if (compactLayout) 4 else 10)
                }
            }

            if (appInfo != null) {
                iconView.setImageDrawable(pm.getApplicationIcon(appInfo))
                titleView.text = pm.getApplicationLabel(appInfo)
            } else {
                iconView.setImageResource(android.R.drawable.ic_input_add)
                titleView.text = if (savedPkg != null) "Выбрать" else "Слот ${i + 1}"
            }

            fun selectApplication() {
                showAppPickerDialog { pkg -> prefs.edit().putString(key, pkg).apply(); renderCards() }
            }
            card.addView(iconView)
            card.addView(titleView)
            card.setOnClickListener {
                if (savedPkg != null && appInfo != null) launchApp(savedPkg)
                else selectApplication()
            }
            card.setOnLongClickListener { selectApplication(); true }
            cardsContainer.addView(card)
        }
    }

    private fun launchApp(packageName: String) {
        val intent = packageManager.getLaunchIntentForPackage(packageName)
        if (intent != null) {
            try {
                startActivity(intent)
                return
            } catch (e: ActivityNotFoundException) {
                Log.w(TAG, "Application disappeared before launch", e)
            } catch (e: SecurityException) {
                Log.w(TAG, "Application cannot be opened", e)
            }
        }
        Toast.makeText(this, "Приложение не найдено или недоступно", Toast.LENGTH_SHORT).show()
        renderCards()
    }

    private fun showAppPickerDialog(onSelected: (String) -> Unit) {
        val pm = packageManager
        val mainIntent = Intent(Intent.ACTION_MAIN, null).apply { addCategory(Intent.CATEGORY_LAUNCHER) }
        val apps = pm.queryIntentActivities(mainIntent, 0)
            .filter { it.activityInfo.packageName != packageName }
            .distinctBy { it.activityInfo.packageName }
            .sortedBy { it.loadLabel(pm).toString().lowercase() }
        if (apps.isEmpty()) {
            Toast.makeText(this, "Нет доступных приложений", Toast.LENGTH_SHORT).show()
            return
        }
        val names = apps.map { it.loadLabel(pm).toString() }.toTypedArray()
        AlertDialog.Builder(this).setTitle("Выберите приложение")
            .setItems(names) { _, which -> onSelected(apps[which].activityInfo.packageName) }.show()
    }
}
