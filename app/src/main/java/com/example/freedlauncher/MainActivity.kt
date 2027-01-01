package com.example.freedlauncher

import android.Manifest
import android.annotation.SuppressLint
import android.app.role.RoleManager
import android.os.Build
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.content.pm.ApplicationInfo
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PorterDuff
import android.graphics.drawable.GradientDrawable
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.text.TextUtils
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.*
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AlertDialog
import androidx.core.app.ActivityCompat
import java.text.Collator
import java.util.concurrent.Executors
import java.util.concurrent.Future
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity(), LocationListener {

    companion object {
        private const val TAG = "FreedLauncher"
        private const val CARD_COUNT = 5
        private const val REQUEST_LOCATION_PERMISSION = 100
        private const val REQUEST_HOME_ROLE = 203
        private const val REQUEST_RESTORE_PREFS = 204
        private const val REQUEST_SAVE_PREFS = 205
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
    private lateinit var appDrawer: LinearLayout
    private lateinit var appGrid: GridView
    private lateinit var drawerBackCallback: OnBackPressedCallback
    private val prefsWorker = Executors.newSingleThreadExecutor()
    private lateinit var mediaControls: MediaControls
    private lateinit var nowPlayingMonitor: NowPlayingMonitor
    private lateinit var radio: Q8RadioBridge
    private lateinit var radioPanel: Q8RadioPanel
    private lateinit var nowPlayingCard: LinearLayout
    private lateinit var volumeOverlay: LinearLayout
    private var currentTrack: TrackDisplay? = null
    private val volumeHandler = Handler(Looper.getMainLooper())
    private var volumeUntil = 0L
    private val volumeRefresh = object : Runnable {
        override fun run() {
            if (!started || appDrawer.visibility == View.VISIBLE || SystemClock.elapsedRealtime() >= volumeUntil) {
                hideVolumeOverlay()
                return
            }
            renderVolumeOverlay()
            volumeHandler.postDelayed(this, 160L)
        }
    }
    private lateinit var apkExportUi: ApkExportUi
    private var drawerSlot: Int? = null

    private data class LauncherEntry(val component: ComponentName, val label: String, val info: ResolveInfo)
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
    private val controlsWidthDp get() = if (compactLayout) 96 else 128
    private val controlsEdgeDp get() = if (compactLayout) 8 else 12
    private val controlsGapDp get() = if (compactLayout) 8 else 12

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
        appDrawer = findViewById(R.id.appDrawer)
        appGrid = findViewById(R.id.appGrid)
        apkExportUi = ApkExportUi(this)
        findViewById<Button>(R.id.btnDrawerSettings).setOnClickListener { showLauncherSettings() }
        appGrid.emptyView = findViewById(R.id.drawerEmpty)
        drawerBackCallback = object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                // HOME is the root screen, not an ordinary activity to finish.
                if (appDrawer.visibility == View.VISIBLE) hideAppDrawer()
            }
        }
        onBackPressedDispatcher.addCallback(this, drawerBackCallback)
        findViewById<Button>(R.id.btnDrawerBack).setOnClickListener { hideAppDrawer() }
        appGrid.setOnItemClickListener { parent, _, position, _ ->
            val entry = parent.getItemAtPosition(position) as? LauncherEntry ?: return@setOnItemClickListener
            val slot = drawerSlot
            if (slot != null) {
                getSharedPreferences("FreedLauncherPrefs", Context.MODE_PRIVATE).edit()
                    .putString("slot_$slot", entry.component.packageName)
                    .putString("slot_component_$slot", entry.component.flattenToString())
                    .apply()
                hideAppDrawer()
                renderCards()
            } else if (launchComponent(entry.component)) {
                hideAppDrawer()
            }
        }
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
        applyNightAppearance()

        topBar.setOnClickListener {
            currentWpIndex = (currentWpIndex + 1) % wallpapers.size
            rootLayout.setBackgroundResource(wallpapers[currentWpIndex])
            applyNightAppearance()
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

        volumeControlStream = AudioManager.STREAM_MUSIC
        mediaControls = MediaControls(this)
        findViewById<LinearLayout>(R.id.rightControls).background = cardBg()
        nowPlayingCard = findViewById(R.id.nowPlayingCard)
        volumeOverlay = findViewById(R.id.volumeOverlay)
        nowPlayingCard.background = mediaPanelBackground("#B3181D24", 16)
        volumeOverlay.background = mediaPanelBackground("#F011151C", 18)
        radio = Q8RadioBridge(this)
        nowPlayingMonitor = NowPlayingMonitor(this, mediaControls, radio, ::renderCurrentTrack)
        radioPanel = Q8RadioPanel(this, radio, { shown -> nowPlayingMonitor.radioPanelOpen = shown }, ::openNativeRadio)
        nowPlayingCard.setOnClickListener {
            if (nowPlayingMonitor.radioIsDisplayed()) radioPanel.show()
        }
        nowPlayingCard.isClickable = false

        findViewById<Button>(R.id.btnVolUp).setOnClickListener { changeVolume(VolumeCommand.RAISE) }
        findViewById<Button>(R.id.btnVolDown).setOnClickListener { changeVolume(VolumeCommand.LOWER) }
        findViewById<Button>(R.id.btnVolMute).setOnClickListener { changeVolume(VolumeCommand.TOGGLE_MUTE) }
        findViewById<Button>(R.id.btnPrevTrack).setOnClickListener { mediaControls.send(MediaCommand.PREVIOUS) }
        findViewById<Button>(R.id.btnPlayPause).setOnClickListener { mediaControls.send(MediaCommand.PLAY_PAUSE) }
        findViewById<Button>(R.id.btnNextTrack).setOnClickListener { mediaControls.send(MediaCommand.NEXT) }
        for (id in intArrayOf(R.id.btnVolMute, R.id.btnPlayPause)) {
            findViewById<Button>(id).setOnLongClickListener { showMediaDiagnostics(); true }
        }
        btnAllApps.setOnClickListener { showAppDrawer() }
        btnAllApps.setOnLongClickListener { showLauncherSettings(); true }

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

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (appDrawer.visibility == View.VISIBLE) hideAppDrawer()
    }

    @Deprecated("Storage Access Framework result on older head-unit builds")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        when (requestCode) {
            ApkExportUi.REQUEST_CREATE_ARCHIVE -> apkExportUi.onDestinationResult(resultCode, data)
            REQUEST_HOME_ROLE -> Toast.makeText(this, if (isDefaultHome())
                "FreedLauncher выбран главным экраном Android" else "Android не подтвердил выбор главного экрана",
                Toast.LENGTH_LONG).show()
            REQUEST_RESTORE_PREFS, REQUEST_SAVE_PREFS -> if (resultCode == RESULT_OK) data?.data?.let { uri ->
                if (requestCode == REQUEST_RESTORE_PREFS) restorePrefs(uri)
                else savePrefs(uri)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        started = true
        nowPlayingMonitor.start()
        startGpsTracking()
        weatherHandler.post(weatherRefresh)
    }

    override fun onResume() {
        super.onResume()
        if (::mediaControls.isInitialized) mediaControls.connect()
        applyNightAppearance()
        renderCards()
    }

    override fun onStop() {
        started = false
        radioPanel.close()
        nowPlayingMonitor.stop()
        hideVolumeOverlay()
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
        if (::radioPanel.isInitialized) radioPanel.close()
        if (::nowPlayingMonitor.isInitialized) nowPlayingMonitor.stop()
        if (::radio.isInitialized) radio.close()
        volumeHandler.removeCallbacksAndMessages(null)
        if (::mediaControls.isInitialized) mediaControls.close()
        if (::apkExportUi.isInitialized) apkExportUi.close()
        prefsWorker.shutdownNow()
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

    private fun showLauncherSettings() {
        val options = arrayOf("Извлечь APK на флешку", "Главный экран и возврат назад",
            "Системные настройки Android", "Звук и совместимость Q8", "Штатные функции Q8",
            "Сохранить настройки FreedLauncher", "Восстановить настройки из ZIP / JSON")
        AlertDialog.Builder(this).setTitle("Настройки FreedLauncher")
            .setItems(options) { _, selected ->
                when (selected) {
                    0 -> apkExportUi.showAppSelection()
                    1 -> showHomeSettings()
                    2 -> openSystemSettings(Settings.ACTION_SETTINGS)
                    3 -> showMediaDiagnostics()
                    4 -> showNativeFunctions()
                    5 -> choosePrefsFile(false)
                    6 -> choosePrefsFile(true)
                }
            }.setNegativeButton("Закрыть", null).show()
    }

    private fun isDefaultHome(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val role = getSystemService(RoleManager::class.java)
            if (role != null && runCatching { role.isRoleAvailable(RoleManager.ROLE_HOME) }.getOrDefault(false))
                if (runCatching { role.isRoleHeld(RoleManager.ROLE_HOME) }.getOrDefault(false)) return true
        }
        return resolvedHome() == packageName
    }

    private fun resolvedHome(): String? = runCatching {
        packageManager.resolveActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME),
            PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
    }.getOrNull()

    private fun requestHomeRole() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val role = getSystemService(RoleManager::class.java)
            if (role != null && runCatching { role.isRoleAvailable(RoleManager.ROLE_HOME) }.getOrDefault(false)) {
                if (!runCatching { role.isRoleHeld(RoleManager.ROLE_HOME) }.getOrDefault(false)) {
                    try {
                        @Suppress("DEPRECATION")
                        startActivityForResult(role.createRequestRoleIntent(RoleManager.ROLE_HOME), REQUEST_HOME_ROLE)
                        return
                    } catch (_: RuntimeException) { /* Older vendor Settings can replace this dialog. */ }
                }
            }
        }
        openSystemSettings(Settings.ACTION_HOME_SETTINGS)
    }

    private fun returnToFreed(): Boolean = mediaControls.q8Supported &&
        getSharedPreferences("FreedLauncherPrefs", Context.MODE_PRIVATE).getBoolean("return_to_freed", true)

    private fun showHomeSettings() {
        val prefs = getSharedPreferences("FreedLauncherPrefs", Context.MODE_PRIVATE)
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(12))
        }
        content.addView(TextView(this).apply {
            text = "Главный экран Android: ${if (isDefaultHome()) "FreedLauncher" else "не выбран / другой лаунчер"}\n" +
                "Системный HOME: ${resolvedHome() ?: "не определён"}\n\n" +
                "Назад на главном экране не закрывает FreedLauncher. Если прошивка Q8 сама запускает старый лаунчер, приложение не может перехватить управление вне своего окна."
        })
        if (mediaControls.q8Supported) content.addView(CheckBox(this).apply {
            text = "Возврат из обычных приложений в FreedLauncher"
            isChecked = returnToFreed()
            setOnCheckedChangeListener { _, checked -> prefs.edit().putBoolean("return_to_freed", checked).apply() }
        })
        AlertDialog.Builder(this).setTitle("Главный экран и возврат")
            .setView(content)
            .setPositiveButton("Выбрать FreedLauncher") { _, _ -> requestHomeRole() }
            .setNegativeButton("Закрыть", null).show()
    }

    private fun choosePrefsFile(restore: Boolean) {
        val intent = if (restore) Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/zip", "application/json", "application/octet-stream"))
        } else Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/json"
            putExtra(Intent.EXTRA_TITLE, "FreedLauncher-settings.json")
        }
        intent.putExtra(Intent.EXTRA_LOCAL_ONLY, true)
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(intent, if (restore) REQUEST_RESTORE_PREFS else REQUEST_SAVE_PREFS)
        } catch (_: RuntimeException) {
            Toast.makeText(this, "Системный выбор файла недоступен", Toast.LENGTH_LONG).show()
        }
    }

    private fun savePrefs(uri: android.net.Uri) {
        val bytes = LauncherSettingsBackup.snapshot(this, mediaControls.volumeMode, mediaControls.useQ8Bluetooth)
            .toString(2).toByteArray(Charsets.UTF_8)
        prefsWorker.execute {
            val saved = runCatching {
                val stream = contentResolver.openOutputStream(uri, "w") ?: error("No stream")
                stream.use { it.write(bytes) }
            }.isSuccess
            runOnUiThread { if (!isDestroyed) Toast.makeText(this,
                if (saved) "Настройки сохранены" else "Не удалось сохранить настройки", Toast.LENGTH_LONG).show() }
        }
    }

    private fun restorePrefs(uri: android.net.Uri) {
        val progress = AlertDialog.Builder(this).setTitle("Чтение настроек")
            .setMessage("Проверяем архив или JSON…").setCancelable(false).show()
        prefsWorker.execute {
            val result = runCatching {
                val stream = contentResolver.openInputStream(uri) ?: error("No stream")
                stream.use { LauncherSettingsBackup.read(it) }
            }
            runOnUiThread {
                if (isDestroyed || isFinishing) return@runOnUiThread
                progress.dismiss()
                val ui = result.getOrNull()
                if (ui == null) {
                    Toast.makeText(this, "Не найдены настройки FreedLauncher в выбранном файле", Toast.LENGTH_LONG).show()
                } else AlertDialog.Builder(this).setTitle("Восстановить настройки?")
                    .setMessage("Будут заменены ярлыки, обои и сохранённые параметры FreedLauncher. Другие приложения не изменятся.")
                    .setPositiveButton("Восстановить") { _, _ ->
                        runCatching { LauncherSettingsBackup.restore(this, ui, mediaControls.q8Supported) }
                            .onSuccess { Toast.makeText(this, "Восстановлено ярлыков: $it", Toast.LENGTH_LONG).show(); recreate() }
                            .onFailure { Toast.makeText(this, "Не удалось восстановить настройки", Toast.LENGTH_LONG).show() }
                    }.setNegativeButton("Отмена", null).show()
            }
        }
    }

    /** Only known packages; open exported accessible activities instead of copying vendor code or
     * touching privileged settings. Native system services remain installed and authoritative. */
    private data class NativeApp(val title: String, val pkg: String, val activity: String? = null)
    private fun nativeApps() = listOf(
        NativeApp("Bluetooth-аудио", "com.nwd.bt.music", "com.nwd.bt.music.home_horizontalActivity"),
        NativeApp("Телефон / Hands-free", "com.nwd.android.phone", "com.nwd.android.phone.home_horizontalActivity"),
        NativeApp("DSP / эквалайзер", "com.nwd.audioset", "com.nwd.audioset.home_horizontalActivity"),
        NativeApp("Аудиоплеер (USB / память)", "com.nwd.android.music.ui", "com.nwd.android.music.ui.home_horizontalActivity"),
        NativeApp("Штатное радио", "com.nwd.radio", "com.nwd.radio.home_horizontalActivity"),
        NativeApp("AV IN", "com.nwd.auxin"),
        NativeApp("AUX2", "com.nwd.auxin.rear"),
        NativeApp("GPS-монитор", "com.android.setting.gps.monitor"),
        NativeApp("Проводник", "com.nwd.filemanager"),
        NativeApp("Информация об автомобиле", "com.nwd.mycar"),
        NativeApp("Настройки магнитолы", "com.android.car.setting"),
        NativeApp("Обучение кнопок руля (на стоянке)", "com.android.launcher", "com.nwd.wheel.learning.MainActivity")
    )

    private fun nativeComponent(item: NativeApp): ComponentName? {
        val explicit = item.activity?.let { ComponentName(item.pkg, it) }
        val fallback = if (item.pkg != "com.android.launcher")
            runCatching { packageManager.getLaunchIntentForPackage(item.pkg)?.component }.getOrNull() else null
        return listOfNotNull(explicit, fallback).distinct().firstOrNull { component ->
            val info = runCatching { packageManager.getActivityInfo(component, 0) }.getOrNull()
            info != null && component.packageName == item.pkg && info.exported && info.enabled &&
                info.applicationInfo.enabled &&
                (info.applicationInfo.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0 &&
                (info.permission.isNullOrEmpty() || checkSelfPermission(info.permission) == PackageManager.PERMISSION_GRANTED)
        }
    }

    private fun availableNativeApps(): List<Pair<String, ComponentName>> =
        nativeApps().mapNotNull { item -> nativeComponent(item)?.let { item.title to it } }

    private fun openNativeRadio() {
        val item = nativeApps().first { it.pkg == "com.nwd.radio" }
        val component = nativeComponent(item)
        if (component != null) {
            if (launchComponent(component)) hideAppDrawer()
        } else Toast.makeText(this, "Штатное приложение радио недоступно", Toast.LENGTH_SHORT).show()
    }

    private fun showNativeFunctions() {
        val available = availableNativeApps()
        val special = mutableListOf<Pair<String, () -> Unit>>()
        if (radio.supported) {
            special.add("Радио: частота, поиск и сохранённые станции" to { radioPanel.show() })
            special.add("Состояние Q8: звук, Bluetooth и телефон" to { showQ8Status() })
        }
        special.add("Дневной / ночной режим FreedLauncher" to { showNightAppearance() })
        if (available.isNotEmpty())
            special.add("Назначить штатное приложение на ярлык" to { chooseNativeShortcut(available) })
        val entries = special + available.map { item ->
            item.first to { if (launchComponent(item.second)) hideAppDrawer(); Unit }
        }
        AlertDialog.Builder(this).setTitle("Штатные функции Q8")
            .setItems(entries.map { it.first }.toTypedArray()) { _, index -> entries[index].second() }
            .setNegativeButton("Закрыть", null).show()
    }

    private fun chooseNativeShortcut(available: List<Pair<String, ComponentName>>) {
        AlertDialog.Builder(this).setTitle("Штатное приложение")
            .setItems(available.map { it.first }.toTypedArray()) { _, index ->
                val item = available[index]
                val prefs = getSharedPreferences("FreedLauncherPrefs", Context.MODE_PRIVATE)
                val slots = Array(CARD_COUNT) { i ->
                    val pkg = prefs.getString("slot_$i", null)
                    val label = pkg?.let {
                        runCatching { packageManager.getApplicationLabel(packageManager.getApplicationInfo(it, 0)).toString() }
                            .getOrNull() ?: it
                    }
                    "Слот ${i + 1}" + (label?.let { " — $it" } ?: "")
                }
                AlertDialog.Builder(this).setTitle("Выбрать ярлык: ${item.first}")
                    .setItems(slots) { _, i ->
                        prefs.edit().putString("slot_$i", item.second.packageName)
                            .putString("slot_component_$i", item.second.flattenToString()).apply()
                        hideAppDrawer()
                        renderCards()
                    }.setNegativeButton("Отмена", null).show()
            }.setNegativeButton("Отмена", null).show()
    }

    private fun showQ8Status() {
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(12))
        }
        val state = TextView(this)
        fun refresh() {
            val volume = mediaControls.displayVolume()
            val source = radio.source()
            state.text = "Профиль: K2401 / Q8\n" +
                "Уровень звука: " + (volume?.let { "${it.current} / ${it.maximum}" +
                    (if (it.muted) " (без звука)" else "") } ?: "не сообщён") + "\n" +
                "Источник: " + when (source) {
                    Q8RadioPolicy.RADIO_SOURCE -> "Радио"
                    null -> "не сообщён"
                    else -> "другой (код $source)"
                } + "\n\n" + nowPlayingMonitor.diagnostics() +
                "\n\nДанные только для просмотра. Контакты, номера и вызовы не читаются."
        }
        refresh()
        layout.addView(state)
        layout.addView(Button(this).apply {
            text = "Обновить"
            setOnClickListener { refresh() }
        })
        AlertDialog.Builder(this).setTitle("Состояние Q8").setView(layout)
            .setPositiveButton("Закрыть", null).show()
    }

    /** Default keeps the approved original wallpaper exactly as before. Night dimming is optional
     * and affects only wallpaper pixels in our window, never the head-unit backlight, controls or MCU. */
    private fun applyNightAppearance() {
        val prefs = getSharedPreferences("FreedLauncherPrefs", Context.MODE_PRIVATE)
        val mode = prefs.getString("night_appearance", "original")
        val night = mode == "night" || mode == "system" &&
            (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        rootLayout.backgroundTintMode = PorterDuff.Mode.SRC_ATOP
        rootLayout.backgroundTintList = if (night) ColorStateList.valueOf(Color.argb(65, 0, 0, 0)) else null
    }

    private fun showNightAppearance() {
        val prefs = getSharedPreferences("FreedLauncherPrefs", Context.MODE_PRIVATE)
        val modes = arrayOf("original", "system", "night")
        val labels = arrayOf("Исходный вид (без изменений)", "По дневной / ночной теме Android", "Ночное затемнение обоев")
        val current = modes.indexOf(prefs.getString("night_appearance", "original")).coerceAtLeast(0)
        AlertDialog.Builder(this).setTitle("Дневной / ночной режим")
            .setSingleChoiceItems(labels, current) { dialog, index ->
                prefs.edit().putString("night_appearance", modes[index]).apply()
                applyNightAppearance()
                dialog.dismiss()
            }.setNegativeButton("Закрыть", null).show()
    }

    private fun openSystemSettings(action: String) {
        try {
            startActivity(Intent(action))
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, "Эта настройка недоступна в прошивке Q8. Откройте настройки магнитолы вручную.", Toast.LENGTH_LONG).show()
        } catch (_: SecurityException) {
            Toast.makeText(this, "Прошивка Q8 не разрешает открыть эту настройку", Toast.LENGTH_LONG).show()
        }
    }

    /** Open only on deliberate long press; no permission prompt while driving. */
    private fun showMediaDiagnostics() {
        fun report() = mediaControls.diagnostics(rootLayout.width, rootLayout.height, resources.displayMetrics.densityDpi) +
            "\nHOME: ${resolvedHome() ?: "не определён"}; Freed по умолчанию: ${isDefaultHome()}" +
            "\nВозврат в Freed: ${returnToFreed()}" + "\n" + nowPlayingMonitor.diagnostics()
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(12))
        }
        content.addView(TextView(this).apply {
            text = if (mediaControls.q8Supported)
                "Проверяйте на стоянке. Для этой сборки доступны штатные команды Bluetooth и усилителя Q8. " +
                    "Начните с режима штатных кнопок; если звука нет, попробуйте службу усилителя. " +
                    "Доступ к уведомлениям нужен только для обычных Android-плееров."
            else "Проверяйте на стоянке. Для управления Android-плеерами разрешите доступ к уведомлениям Freed Launcher. " +
                "Лаунчер использует его только для поиска медиасессий. Штатные команды Q8 на другой прошивке отключены."
            textSize = 14f
        })
        if (mediaControls.q8Supported) content.addView(CheckBox(this).apply {
            text = "Управлять штатным Bluetooth-аудио Q8"
            isChecked = mediaControls.useQ8Bluetooth
            setOnCheckedChangeListener { _, checked -> mediaControls.useQ8Bluetooth = checked }
        })
        content.addView(RadioGroup(this).apply {
            orientation = RadioGroup.VERTICAL
            for (mode in mediaControls.availableVolumeModes()) {
                val option = RadioButton(this@MainActivity).apply {
                    id = View.generateViewId()
                    text = mode.label
                    tag = mode
                }
                addView(option)
                if (mediaControls.volumeMode == mode) check(option.id)
            }
            setOnCheckedChangeListener { group, checkedId ->
                (group.findViewById<RadioButton>(checkedId)?.tag as? VolumeMode)?.let { mediaControls.volumeMode = it }
            }
        })
        content.addView(TextView(this).apply {
            text = report()
            textSize = 13f
            setTextIsSelectable(true)
            setPadding(0, dp(8), 0, 0)
        })
        val scroll = ScrollView(this).apply { addView(content) }
        AlertDialog.Builder(this)
            .setTitle("Звук и совместимость Q8")
            .setView(scroll)
            .setPositiveButton("Доступ к музыке") { _, _ ->
                try {
                    startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                } catch (_: ActivityNotFoundException) {
                    Toast.makeText(this, "Настройка доступа отсутствует в прошивке Q8", Toast.LENGTH_LONG).show()
                } catch (_: SecurityException) {
                    Toast.makeText(this, "Прошивка Q8 не разрешает открыть настройку доступа", Toast.LENGTH_LONG).show()
                }
            }
            .setNeutralButton("Копировать") { _, _ ->
                val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText("Freed Launcher: диагностика", report()))
                Toast.makeText(this, "Отчёт скопирован", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Закрыть", null)
            .show()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()

    private fun mediaPanelBackground(color: String, radius: Int) = GradientDrawable().apply {
        setColor(Color.parseColor(color))
        cornerRadius = dp(radius).toFloat()
        setStroke(dp(1), Color.parseColor("#40FFFFFF"))
    }

    private fun renderCurrentTrack(track: TrackDisplay?) {
        currentTrack = track
        val visible = track != null && layoutHeightDp >= 315f
        val title = findViewById<TextView>(R.id.nowPlayingTitle)
        val artist = findViewById<TextView>(R.id.nowPlayingArtist)
        if (visible && track != null) {
            if (title.text.toString() != track.title) title.text = track.title
            if (artist.text.toString() != track.subtitle) artist.text = track.subtitle
        } else {
            if (title.text.isNotEmpty()) title.text = ""
            if (artist.text.isNotEmpty()) artist.text = ""
        }
        val wanted = if (visible) View.VISIBLE else View.GONE
        if (nowPlayingCard.visibility != wanted) nowPlayingCard.visibility = wanted
        if (::nowPlayingMonitor.isInitialized)
            nowPlayingCard.isClickable = visible && nowPlayingMonitor.radioIsDisplayed()
    }

    private fun changeVolume(command: VolumeCommand) {
        // Keep the original route/command exactly once; the overlay merely reads the result.
        mediaControls.volume(command)
        if (!started || appDrawer.visibility == View.VISIBLE) return
        volumeUntil = SystemClock.elapsedRealtime() + MediaDisplayPolicy.VOLUME_VISIBLE_MS
        volumeHandler.removeCallbacks(volumeRefresh)
        volumeOverlay.visibility = View.VISIBLE
        volumeRefresh.run()
    }

    private fun renderVolumeOverlay() {
        val reading = mediaControls.displayVolume()
        val label = findViewById<TextView>(R.id.volumeOverlayLabel)
        val value = findViewById<TextView>(R.id.volumeOverlayValue)
        val bar = findViewById<ProgressBar>(R.id.volumeOverlayBar)
        label.text = when {
            reading == null -> "Уровень недоступен"
            reading.muted -> "Без звука"
            else -> "Громкость"
        }
        value.text = reading?.let { "${it.current} / ${it.maximum}" } ?: "—"
        bar.visibility = if (reading == null) View.INVISIBLE else View.VISIBLE
        bar.progress = reading?.progress ?: 0
    }

    private fun hideVolumeOverlay() {
        volumeUntil = 0L
        volumeHandler.removeCallbacks(volumeRefresh)
        if (::volumeOverlay.isInitialized) volumeOverlay.visibility = View.GONE
    }

    /** Keep the clock centered below All Apps and the six controls in a single full-height column. */
    private fun configureLayout(widthDp: Float, heightDp: Float) {
        layoutWidthDp = widthDp
        layoutHeightDp = heightDp
        compactLayout = heightDp < 520f
        val edge = if (compactLayout) 12 else 24
        val clockGroup = findViewById<LinearLayout>(R.id.clockGroup)
        clockGroup.layoutParams = (clockGroup.layoutParams as RelativeLayout.LayoutParams).apply {
            width = dp(minOf(if (compactLayout) 190 else 240,
                (widthDp - controlsWidthDp - controlsEdgeDp - controlsGapDp - edge).toInt().coerceAtLeast(1)))
            marginStart = dp(edge)
            topMargin = dp(if (compactLayout) 12 else 24)
        }
        val topBar = findViewById<LinearLayout>(R.id.topBar)
        topBar.layoutParams = (topBar.layoutParams as LinearLayout.LayoutParams).apply {
            topMargin = dp(if (compactLayout) 4 else 8)
        }
        findViewById<TextClock>(R.id.timeClock).textSize = if (compactLayout) 48f else 68f
        findViewById<TextClock>(R.id.dateClock).textSize = if (compactLayout) 15f else 18f
        val allApps = findViewById<Button>(R.id.btnAllApps)
        allApps.setPadding(dp(12), 0, dp(12), 0)
        allApps.layoutParams = (allApps.layoutParams as LinearLayout.LayoutParams).apply {
            height = dp(if (compactLayout) 48 else 52)
        }
        bottomScroll.setPadding(dp(edge), 0, dp(edge), dp(edge))
        bottomScroll.layoutParams = (bottomScroll.layoutParams as RelativeLayout.LayoutParams).apply {
            marginEnd = dp(controlsGapDp)
        }
        val controls = findViewById<LinearLayout>(R.id.rightControls)
        controls.layoutParams = (controls.layoutParams as RelativeLayout.LayoutParams).apply {
            width = dp(controlsWidthDp)
            marginEnd = dp(controlsEdgeDp)
            topMargin = dp(controlsEdgeDp)
            bottomMargin = dp(controlsEdgeDp)
        }
        controls.setPadding(0, dp(if (compactLayout) 4 else 6), 0, dp(if (compactLayout) 4 else 6))
        for (id in intArrayOf(R.id.btnVolUp, R.id.btnVolDown)) {
            findViewById<Button>(id).textSize = if (compactLayout) 30f else 38f
        }
        for (id in intArrayOf(R.id.btnVolMute, R.id.btnPrevTrack, R.id.btnPlayPause, R.id.btnNextTrack)) {
            findViewById<Button>(id).textSize = if (compactLayout) 24f else 30f
        }
        nowPlayingCard.layoutParams = (nowPlayingCard.layoutParams as LinearLayout.LayoutParams).apply {
            height = dp(if (compactLayout) 58 else 78)
            topMargin = dp(if (compactLayout) 8 else 14)
        }
        nowPlayingCard.setPadding(dp(if (compactLayout) 8 else 12), 0, dp(if (compactLayout) 8 else 12), 0)
        findViewById<TextView>(R.id.nowPlayingNote).apply {
            textSize = if (compactLayout) 23f else 30f
            layoutParams = (layoutParams as LinearLayout.LayoutParams).apply { width = dp(if (compactLayout) 27 else 36) }
        }
        findViewById<TextView>(R.id.nowPlayingTitle).textSize = if (compactLayout) 15f else 18f
        findViewById<TextView>(R.id.nowPlayingArtist).textSize = if (compactLayout) 11f else 13f
        volumeOverlay.layoutParams = (volumeOverlay.layoutParams as RelativeLayout.LayoutParams).apply {
            val available = (widthDp - controlsWidthDp - controlsEdgeDp - controlsGapDp - edge).toInt().coerceAtLeast(1)
            width = dp(minOf(if (compactLayout) 235 else 295, available))
            height = dp(if (compactLayout) 67 else 83)
            topMargin = dp(edge)
            marginEnd = dp(controlsGapDp)
        }
        volumeOverlay.setPadding(dp(if (compactLayout) 12 else 18), 0, dp(if (compactLayout) 12 else 18), 0)
        findViewById<TextView>(R.id.volumeOverlayLabel).textSize = if (compactLayout) 13f else 16f
        findViewById<TextView>(R.id.volumeOverlayValue).textSize = if (compactLayout) 16f else 20f
        renderCurrentTrack(currentTrack)
        configureDrawerLayout()
        renderCards()
    }

    private fun configureDrawerLayout() {
        val edge = dp(if (compactLayout) 12 else 24)
        appDrawer.setPadding(edge, edge, edge, edge)
        appGrid.columnWidth = dp(if (compactLayout) 100 else 136)
        appGrid.horizontalSpacing = dp(if (compactLayout) 8 else 12)
        appGrid.verticalSpacing = dp(if (compactLayout) 8 else 12)
        findViewById<TextView>(R.id.drawerTitle).textSize = if (compactLayout) 20f else 24f
        findViewById<Button>(R.id.btnDrawerSettings).textSize = if (compactLayout) 12f else 14f
        (appGrid.adapter as? DrawerAdapter)?.notifyDataSetChanged()
    }

    private fun renderCards() {
        cardsContainer.removeAllViews()
        val prefs = getSharedPreferences("FreedLauncherPrefs", Context.MODE_PRIVATE)
        val pm = packageManager
        val gap = if (compactLayout) 8 else 16
        val edge = if (compactLayout) 12 else 24
        val dockWidth = layoutWidthDp - controlsWidthDp - controlsEdgeDp - controlsGapDp
        val cardWidth = ((dockWidth - 2 * edge - (CARD_COUNT - 1) * gap) / CARD_COUNT)
            .toInt().coerceIn(88, 240)
        val cardHeight = (layoutHeightDp * 0.21f).roundToInt().coerceIn(72, 145)
        val iconSize = (cardHeight * 0.52f).roundToInt().coerceIn(36, 76)
        val padding = if (compactLayout) 4 else 12

        for (i in 0 until CARD_COUNT) {
            val key = "slot_$i"
            val savedPkg = prefs.getString(key, null)
            val savedComponent = prefs.getString("slot_component_$i", null)
                ?.let(ComponentName::unflattenFromString)
                ?.takeIf { it.packageName == savedPkg }
            val activityInfo = savedComponent?.let {
                try {
                    pm.getActivityInfo(it, 0).takeIf { info -> info.exported && info.enabled && info.applicationInfo.enabled }
                } catch (_: PackageManager.NameNotFoundException) {
                    null
                }
            }
            val appInfo = if (activityInfo != null) null else savedPkg?.let {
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

            if (activityInfo != null) {
                iconView.setImageDrawable(activityInfo.loadIcon(pm))
                titleView.text = activityInfo.loadLabel(pm)
            } else if (appInfo != null) {
                iconView.setImageDrawable(pm.getApplicationIcon(appInfo))
                titleView.text = pm.getApplicationLabel(appInfo)
            } else {
                iconView.setImageResource(android.R.drawable.ic_input_add)
                titleView.text = if (savedPkg != null) "Выбрать" else "Слот ${i + 1}"
            }

            fun selectApplication() {
                showAppDrawer(slot = i)
            }
            card.addView(iconView)
            card.addView(titleView)
            card.setOnClickListener {
                if (savedComponent != null && activityInfo != null) launchComponent(savedComponent)
                else if (savedPkg != null && appInfo != null) launchApp(savedPkg)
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
                if (returnToFreed()) intent.flags = intent.flags and
                    (Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED).inv()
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

    /** Query launchable activities, not just package names, to keep all distinct OEM app icons. */
    private fun queryLauncherEntries(): List<LauncherEntry> {
        val pm = packageManager
        val mainIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val collator = Collator.getInstance(resources.configuration.locales[0])
        return pm.queryIntentActivities(mainIntent, 0)
            .filter { it.activityInfo.packageName != packageName && it.activityInfo.exported }
            .map { info ->
                val component = ComponentName(info.activityInfo.packageName, info.activityInfo.name)
                LauncherEntry(component, info.loadLabel(pm).toString().ifBlank { component.packageName }, info)
            }
            .distinctBy { it.component }
            .sortedWith { a, b ->
                val byLabel = collator.compare(a.label, b.label)
                if (byLabel != 0) byLabel else a.component.flattenToString().compareTo(b.component.flattenToString())
            }
    }

    private fun showAppDrawer(slot: Int? = null) {
        drawerSlot = slot
        hideVolumeOverlay()
        findViewById<Button>(R.id.btnDrawerSettings).visibility = if (slot == null) View.VISIBLE else View.GONE
        findViewById<TextView>(R.id.drawerTitle).text = if (slot == null) "Все приложения" else "Выберите приложение"
        appGrid.adapter = DrawerAdapter(queryLauncherEntries())
        appGrid.setSelection(0)
        appDrawer.visibility = View.VISIBLE
        findViewById<LinearLayout>(R.id.clockGroup).visibility = View.INVISIBLE
        findViewById<LinearLayout>(R.id.rightControls).visibility = View.INVISIBLE
        bottomScroll.visibility = View.INVISIBLE
    }

    private fun hideAppDrawer() {
        drawerSlot = null
        appDrawer.visibility = View.GONE
        appGrid.adapter = null
        findViewById<LinearLayout>(R.id.clockGroup).visibility = View.VISIBLE
        findViewById<LinearLayout>(R.id.rightControls).visibility = View.VISIBLE
        bottomScroll.visibility = View.VISIBLE
    }

    private fun launchComponent(component: ComponentName): Boolean {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            .setComponent(component)
        if (!returnToFreed()) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        return try {
            startActivity(intent)
            true
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, "Приложение не найдено или недоступно", Toast.LENGTH_SHORT).show()
            false
        } catch (_: SecurityException) {
            Toast.makeText(this, "Не удалось открыть приложение", Toast.LENGTH_SHORT).show()
            false
        }
    }

    private inner class DrawerAdapter(private val entries: List<LauncherEntry>) : BaseAdapter() {
        override fun getCount() = entries.size
        override fun getItem(position: Int) = entries[position]
        override fun getItemId(position: Int) = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val view = convertView ?: layoutInflater.inflate(R.layout.item_app_drawer, parent, false)
            val entry = getItem(position)
            view.layoutParams = AbsListView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                dp(if (compactLayout) 104 else 126))
            val icon = view.findViewById<ImageView>(R.id.drawerAppIcon)
            val size = dp(if (compactLayout) 48 else 68)
            icon.layoutParams = (icon.layoutParams as LinearLayout.LayoutParams).apply {
                width = size
                height = size
            }
            icon.setImageDrawable(runCatching { entry.info.loadIcon(packageManager) }
                .getOrElse { packageManager.defaultActivityIcon })
            view.findViewById<TextView>(R.id.drawerAppLabel).apply {
                text = entry.label
                textSize = if (compactLayout) 13f else 15f
            }
            return view
        }
    }
}
