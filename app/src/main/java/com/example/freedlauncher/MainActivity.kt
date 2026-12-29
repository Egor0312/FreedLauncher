package com.example.freedlauncher

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetManager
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
import android.provider.Settings
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat

class MainActivity : AppCompatActivity(), LocationListener {

    private val cardCount = 6
    private val appWidgetHostId = 1024
    private val requestPickAppWidget = 1
    private val requestCreateAppWidget = 2
    private val requestLocationPermission = 100

    private lateinit var appWidgetManager: AppWidgetManager
    private lateinit var appWidgetHost: AppWidgetHost
    private lateinit var widgetContainer: FrameLayout
    private lateinit var tvAddWidget: TextView
    private lateinit var weatherOverlay: WeatherOverlayView
    private lateinit var locationManager: LocationManager
    private var demoModeIndex = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        window.clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
        window.statusBarColor = Color.TRANSPARENT

        appWidgetManager = AppWidgetManager.getInstance(this)
        appWidgetHost = AppWidgetHost(this, appWidgetHostId)

        val rootLayout = findViewById<RelativeLayout>(R.id.rootLayout)
        weatherOverlay = findViewById(R.id.weatherOverlay)
        widgetContainer = findViewById(R.id.widgetContainer)
        tvAddWidget = findViewById(R.id.tvAddWidget)
        val container = findViewById<LinearLayout>(R.id.cardsContainer)
        val btnAllApps = findViewById<Button>(R.id.btnAllApps)
        val btnShade = findViewById<Button>(R.id.btnShade)
        val topBar = findViewById<LinearLayout>(R.id.topBar)

        btnShade.setOnClickListener {
            try {
                @Suppress("WrongConstant")
                val statusBarService = getSystemService("statusbar")
                val statusBarManager = Class.forName("android.app.StatusBarManager")
                statusBarManager.getMethod("expandNotificationsPanel").invoke(statusBarService)
            } catch (_: Exception) {
                startActivity(Intent(Settings.ACTION_SETTINGS))
            }
        }

        val wallpapers = intArrayOf(
            R.drawable.wallpaper_freed_1,
            R.drawable.wallpaper_freed_2,
            R.drawable.wallpaper_freed_3
        )
        val prefs = getSharedPreferences("FreedLauncherPrefs", Context.MODE_PRIVATE)
        var currentWpIndex = prefs.getInt("wp_index", 0) % wallpapers.size
        rootLayout.setBackgroundResource(wallpapers[currentWpIndex])

        topBar.setOnClickListener {
            currentWpIndex = (currentWpIndex + 1) % wallpapers.size
            rootLayout.setBackgroundResource(wallpapers[currentWpIndex])
            prefs.edit().putInt("wp_index", currentWpIndex).apply()
        }

        topBar.setOnLongClickListener {
            val modes = WeatherOverlayView.WeatherType.values()
            demoModeIndex = (demoModeIndex + 1) % modes.size
            val selected = modes[demoModeIndex]
            weatherOverlay.setWeather(selected)
            Toast.makeText(this, "Погода: ${selected.name}", Toast.LENGTH_SHORT).show()
            true
        }

        val cardBg = {
            GradientDrawable().apply {
                setColor(Color.parseColor("#99181D24"))
                cornerRadius = 28f
                setStroke(2, Color.parseColor("#4DFFFFFF"))
            }
        }
        widgetContainer.background = cardBg()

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

        tvAddWidget.setOnClickListener { selectWidget() }
        btnAllApps.setOnClickListener { showAppPickerDialog { pkg -> launchApp(pkg) } }

        restoreSavedWidget()
        renderCards(container)
        initGpsWeather()
    }

    private fun initGpsWeather() {
        locationManager = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        if (ActivityCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION), requestLocationPermission)
            return
        }
        startGpsTracking()
    }

    @SuppressLint("MissingPermission")
    private fun startGpsTracking() {
        val initialLoc = locationManager.getLastKnownLocation(LocationManager.GPS_PROVIDER) ?: locationManager.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)
        if (initialLoc != null) weatherOverlay.updateWeatherFromApi(initialLoc.latitude, initialLoc.longitude)
        if (locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER)) locationManager.requestLocationUpdates(LocationManager.GPS_PROVIDER, 30 * 60 * 1000L, 5000f, this)
        if (locationManager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) locationManager.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 30 * 60 * 1000L, 5000f, this)
    }

    override fun onLocationChanged(location: Location) { weatherOverlay.updateWeatherFromApi(location.latitude, location.longitude) }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == requestLocationPermission && grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) startGpsTracking()
    }

    override fun onStart() { super.onStart(); appWidgetHost.startListening() }
    override fun onStop() { super.onStop(); appWidgetHost.stopListening() }

    private fun selectWidget() {
        val appWidgetId = appWidgetHost.allocateAppWidgetId()
        val pickIntent = Intent(AppWidgetManager.ACTION_APPWIDGET_PICK).apply { putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId) }
        startActivityForResult(pickIntent, requestPickAppWidget)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode == Activity.RESULT_OK && data != null) {
            val appWidgetId = data.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, -1)
            if (requestCode == requestPickAppWidget) configureWidget(appWidgetId)
            else if (requestCode == requestCreateAppWidget) createWidget(appWidgetId)
        } else if (resultCode == Activity.RESULT_CANCELED && data != null) {
            val appWidgetId = data.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, -1)
            if (appWidgetId != -1) appWidgetHost.deleteAppWidgetId(appWidgetId)
        }
    }

    private fun configureWidget(appWidgetId: Int) {
        val appWidgetInfo = appWidgetManager.getAppWidgetInfo(appWidgetId)
        if (appWidgetInfo?.configure != null) {
            val intent = Intent(AppWidgetManager.ACTION_APPWIDGET_CONFIGURE).apply {
                component = appWidgetInfo.configure
                putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
            }
            startActivityForResult(intent, requestCreateAppWidget)
        } else createWidget(appWidgetId)
    }

    private fun createWidget(appWidgetId: Int) {
        val appWidgetInfo = appWidgetManager.getAppWidgetInfo(appWidgetId) ?: return
        val hostView = appWidgetHost.createView(applicationContext, appWidgetId, appWidgetInfo).apply { setAppWidget(appWidgetId, appWidgetInfo) }
        getSharedPreferences("FreedLauncherPrefs", Context.MODE_PRIVATE).edit().putInt("saved_widget_id", appWidgetId).apply()
        tvAddWidget.visibility = View.GONE
        widgetContainer.removeAllViews()
        widgetContainer.addView(hostView)

        hostView.setOnLongClickListener {
            AlertDialog.Builder(this).setTitle("Удалить виджет?")
                .setPositiveButton("Да") { _, _ ->
                    appWidgetHost.deleteAppWidgetId(appWidgetId)
                    getSharedPreferences("FreedLauncherPrefs", Context.MODE_PRIVATE).edit().remove("saved_widget_id").apply()
                    widgetContainer.removeAllViews()
                    widgetContainer.addView(tvAddWidget)
                    tvAddWidget.visibility = View.VISIBLE
                }.setNegativeButton("Отмена", null).show()
            true
        }
    }

    private fun restoreSavedWidget() {
        val savedId = getSharedPreferences("FreedLauncherPrefs", Context.MODE_PRIVATE).getInt("saved_widget_id", -1)
        if (savedId != -1 && appWidgetManager.getAppWidgetInfo(savedId) != null) createWidget(savedId)
    }

    private fun renderCards(container: LinearLayout) {
        container.removeAllViews()
        val prefs = getSharedPreferences("FreedLauncherPrefs", Context.MODE_PRIVATE)
        val pm = packageManager

        for (i in 0 until cardCount) {
            val savedPkg = prefs.getString("slot_$i", null)
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(24, 24, 24, 24)
                val params = LinearLayout.LayoutParams(240, 165)
                params.setMargins(0, 0, 20, 0)
                layoutParams = params
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#99181D24"))
                    cornerRadius = 28f
                    setStroke(2, Color.parseColor("#4DFFFFFF"))
                }
            }
            val iconView = ImageView(this).apply { layoutParams = LinearLayout.LayoutParams(68, 68) }
            val titleView = TextView(this).apply {
                setTextColor(Color.WHITE)
                textSize = 16f
                gravity = Gravity.CENTER
                maxLines = 1
                val p = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                p.topMargin = 12
                layoutParams = p
            }

            if (savedPkg != null) {
                try {
                    val appInfo = pm.getApplicationInfo(savedPkg, 0)
                    iconView.setImageDrawable(pm.getApplicationIcon(appInfo))
                    titleView.text = pm.getApplicationLabel(appInfo)
                } catch (_: Exception) {
                    iconView.setImageResource(android.R.drawable.ic_input_add)
                    titleView.text = "Выбрать"
                }
            } else {
                iconView.setImageResource(android.R.drawable.ic_input_add)
                titleView.text = "Слот ${i + 1}"
            }

            card.addView(iconView)
            card.addView(titleView)

            card.setOnClickListener {
                if (savedPkg != null) launchApp(savedPkg)
                else showAppPickerDialog { pkg -> prefs.edit().putString("slot_$i", pkg).apply(); renderCards(container) }
            }
            card.setOnLongClickListener {
                showAppPickerDialog { pkg -> prefs.edit().putString("slot_$i", pkg).apply(); renderCards(container) }
                true
            }
            container.addView(card)
        }
    }

    private fun launchApp(packageName: String) {
        val intent = packageManager.getLaunchIntentForPackage(packageName)
        if (intent != null) startActivity(intent)
        else Toast.makeText(this, "Приложение не найдено", Toast.LENGTH_SHORT).show()
    }

    private fun showAppPickerDialog(onSelected: (String) -> Unit) {
        val pm = packageManager
        val mainIntent = Intent(Intent.ACTION_MAIN, null).apply { addCategory(Intent.CATEGORY_LAUNCHER) }
        val apps = pm.queryIntentActivities(mainIntent, 0).sortedBy { it.loadLabel(pm).toString().lowercase() }
        val names = apps.map { it.loadLabel(pm).toString() }.toTypedArray()

        AlertDialog.Builder(this).setTitle("Выберите приложение")
            .setItems(names) { _, which -> onSelected(apps[which].activityInfo.packageName) }.show()
    }
}
