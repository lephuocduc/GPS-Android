package com.gpsspeed

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.location.GnssStatus
import android.location.Location
import android.location.LocationManager
import android.media.AudioManager
import android.media.ToneGenerator
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.location.LocationListenerCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.gpsspeed.databinding.ActivityMainBinding
import kotlinx.coroutines.launch
import java.io.File

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private val viewModel: SpeedometerViewModel by viewModels()

    private lateinit var locationManager: LocationManager
    private lateinit var prefs: SharedPreferences
    private val appUpdater = AppUpdater()
    private val mainHandler = Handler(Looper.getMainLooper())

    private var isListeningGps = false
    private var hasAskedPermissionOnce = false
    private var permissionPermanentlyDenied = false
    private var pendingInstallApk: File? = null
    private var downloadDialog: AlertDialog? = null
    private var lastRenderedState: SpeedometerUiState? = null
    private var lastGpsReconnectAttemptMs: Long = 0L
    private var lastProviderPollMs: Long = 0L
    private var connectingDotStep: Int = 0
    private var lastBeepElapsedMs: Long = 0L
    private var toneGenerator: ToneGenerator? = null

    private val locationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasAskedPermissionOnce = true
        permissionPermanentlyDenied = !granted && !shouldShowRequestPermissionRationale(
            Manifest.permission.ACCESS_FINE_LOCATION
        )
        refreshGpsTracking()
    }

    private val unknownSourcesLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        val apk = pendingInstallApk
        if (apk != null && apk.exists()) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || packageManager.canRequestPackageInstalls()) {
                pendingInstallApk = null
                launchApkInstaller(apk)
            }
        }
    }

    // LocationListenerCompat prevents AbstractMethodError on Android 8 (API 26)
    // where LocationListener.onStatusChanged did not yet have a default implementation.
    private val gpsLocationListener = object : LocationListenerCompat {
        override fun onLocationChanged(location: Location) {
            viewModel.onLocationUpdate(
                hasSpeed = location.hasSpeed(),
                speedMps = location.speed,
                hasAccuracy = location.hasAccuracy(),
                accuracyMeters = location.accuracy,
                nowElapsedMs = SystemClock.elapsedRealtime()
            )
        }

        override fun onProviderEnabled(provider: String) {
            if (provider == LocationManager.GPS_PROVIDER) {
                refreshGpsTracking(forceRestart = true)
            }
        }

        override fun onProviderDisabled(provider: String) {
            if (provider == LocationManager.GPS_PROVIDER) {
                stopGpsListening()
                viewModel.onPermissionAndProviderState(
                    hasLocationPermission = hasFineLocationPermission(),
                    gpsProviderEnabled = false,
                    nowElapsedMs = SystemClock.elapsedRealtime()
                )
            }
        }
    }

    private val gnssStatusCallback = object : GnssStatus.Callback() {
        override fun onSatelliteStatusChanged(status: GnssStatus) {
            val total = status.satelliteCount
            var used = 0
            for (i in 0 until total) {
                if (status.usedInFix(i)) {
                    used++
                }
            }
            viewModel.onSatellitesChanged(usedInFix = used, visibleTotal = total)
        }

        override fun onStopped() {
            viewModel.onGpsStopped()
        }
    }

    // Unified 500ms (2 Hz) foreground tick: drives 2x/sec speed updates, staleness checks,
    // stationary auto-dim, and automatic GPS reconnection while disconnected.
    private val displayTickRunnable = object : Runnable {
        override fun run() {
            val now = SystemClock.elapsedRealtime()
            viewModel.onDisplayTick(now)
            handleAutoReconnect(now)
            mainHandler.postDelayed(this, UI_UPDATE_INTERVAL_MS)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        locationManager = getSystemService(LOCATION_SERVICE) as LocationManager
        prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)

        val savedLimit = prefs.getInt(KEY_SPEED_LIMIT, 0).takeIf { it in SPEED_LIMIT_PRESETS }
        val savedSound = prefs.getBoolean(KEY_ALERT_SOUND, true)
        viewModel.configureSpeedAlert(limitKmh = savedLimit, soundEnabled = savedSound)

        binding.btnRotate.setOnClickListener {
            toggleOrientation()
        }

        binding.btnUpdate.setOnClickListener {
            handleUpdateButtonClick()
        }

        binding.btnLimit.setOnClickListener {
            showSpeedLimitDialog()
        }

        binding.cardMaxSpeed.setOnClickListener {
            viewModel.resetMaxSpeed()
        }

        binding.actionButton.setOnClickListener {
            handleActionButtonClick()
        }

        binding.speedContainer.setOnClickListener {
            val enabled = viewModel.togglePureSpeedMode()
            if (enabled) {
                Toast.makeText(this, R.string.pure_speed_mode_enabled, Toast.LENGTH_SHORT).show()
            }
        }

        applyImmersiveMode()
        observeUiState()

        if (!hasFineLocationPermission() && savedInstanceState == null) {
            locationPermissionLauncher.launch(Manifest.permission.ACCESS_FINE_LOCATION)
        }

        if (!viewModel.hasAutoCheckedUpdate) {
            viewModel.hasAutoCheckedUpdate = true
            checkForUpdates(userInitiated = false)
        }
    }

    override fun onResume() {
        super.onResume()
        applyImmersiveMode()
        applyScreenBrightness(viewModel.uiState.value.isScreenDimmed)
        refreshGpsTracking()
        mainHandler.removeCallbacks(displayTickRunnable)
        mainHandler.postDelayed(displayTickRunnable, UI_UPDATE_INTERVAL_MS)
    }

    override fun onPause() {
        super.onPause()
        // Immediately stop GPS & 2 Hz timer when screen turns off or app leaves foreground
        mainHandler.removeCallbacks(displayTickRunnable)
        stopGpsListening()
        applyScreenBrightness(dimmed = false)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            applyImmersiveMode()
        }
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.action == MotionEvent.ACTION_DOWN) {
            viewModel.onUserInteraction(SystemClock.elapsedRealtime())
        }
        return super.dispatchTouchEvent(ev)
    }

    override fun onDestroy() {
        downloadDialog?.dismiss()
        downloadDialog = null
        runCatching { toneGenerator?.release() }
        toneGenerator = null
        super.onDestroy()
    }

    private fun applyImmersiveMode() {
        val isLandscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val isPureMode = viewModel.uiState.value.isPureSpeedMode
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        if (isLandscape || isPureMode) {
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            controller.show(WindowInsetsCompat.Type.systemBars())
        }
    }

    private fun applyScreenBrightness(dimmed: Boolean) {
        val targetBrightness = if (dimmed) {
            DIMMED_SCREEN_BRIGHTNESS
        } else {
            WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        }
        val params = window.attributes
        if (params.screenBrightness != targetBrightness) {
            params.screenBrightness = targetBrightness
            window.attributes = params
        }
        val targetAlpha = if (dimmed) DIMMED_UI_ALPHA else 1.0f
        if (binding.root.alpha != targetAlpha) {
            binding.root.alpha = targetAlpha
        }
    }

    private fun observeUiState() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.uiState.collect { state ->
                    renderState(state)
                }
            }
        }
    }

    private fun renderState(state: SpeedometerUiState) {
        val prev = lastRenderedState

        if (prev == null || prev.speedKmh != state.speedKmh) {
            binding.speedValue.text = state.speedKmh.toString()
        }

        if (prev == null || prev.isOverSpeedLimit != state.isOverSpeedLimit) {
            val speedColor = if (state.isOverSpeedLimit) {
                ContextCompat.getColor(this, R.color.status_disconnected)
            } else {
                ContextCompat.getColor(this, R.color.text_primary)
            }
            binding.speedValue.setTextColor(speedColor)
        }

        if (state.isOverSpeedLimit && state.speedAlertSoundEnabled) {
            maybePlaySpeedAlertBeep(wasOverLimit = prev?.isOverSpeedLimit == true)
        }

        if (prev == null || prev.isScreenDimmed != state.isScreenDimmed) {
            applyScreenBrightness(state.isScreenDimmed)
        }

        if (prev == null || prev.speedLimitKmh != state.speedLimitKmh || prev.isOverSpeedLimit != state.isOverSpeedLimit) {
            val limit = state.speedLimitKmh
            if (limit == null) {
                binding.btnLimit.text = getString(R.string.btn_limit_off)
                binding.btnLimit.setBackgroundResource(R.drawable.bg_info_card)
                binding.btnLimit.setTextColor(ContextCompat.getColor(this, R.color.text_secondary))
            } else {
                binding.btnLimit.text = getString(R.string.btn_limit_value, limit)
                if (state.isOverSpeedLimit) {
                    binding.btnLimit.setBackgroundResource(R.drawable.bg_status_disconnected)
                    binding.btnLimit.setTextColor(ContextCompat.getColor(this, R.color.status_disconnected))
                } else {
                    binding.btnLimit.setBackgroundResource(R.drawable.bg_info_card)
                    binding.btnLimit.setTextColor(ContextCompat.getColor(this, R.color.accent_blue))
                }
            }
        }

        if (prev == null || prev.maxSpeedKmh != state.maxSpeedKmh) {
            binding.maxSpeedValue.text = "${state.maxSpeedKmh} ${getString(R.string.unit_kmh)}"
        }

        if (prev == null || prev.accuracyMeters != state.accuracyMeters) {
            binding.accuracyValue.text = state.accuracyMeters?.let { "±$it m" }
                ?: getString(R.string.value_placeholder)
        }

        if (prev == null || prev.satellitesUsed != state.satellitesUsed || prev.satellitesVisible != state.satellitesVisible) {
            binding.satellitesValue.text = if (state.satellitesUsed != null && state.satellitesVisible != null) {
                "${state.satellitesUsed}/${state.satellitesVisible}"
            } else {
                getString(R.string.value_placeholder)
            }
        }

        if (prev == null || prev.isConnected != state.isConnected) {
            if (state.isConnected) {
                binding.statusContainer.setBackgroundResource(R.drawable.bg_status_connected)
                binding.statusDot.setBackgroundResource(R.drawable.dot_connected)
                binding.statusText.text = getString(R.string.gps_connected)
                binding.statusText.setTextColor(ContextCompat.getColor(this, R.color.status_connected))
            } else {
                binding.statusContainer.setBackgroundResource(R.drawable.bg_status_disconnected)
                binding.statusDot.setBackgroundResource(R.drawable.dot_disconnected)
                binding.statusText.text = getString(R.string.gps_not_connected)
                binding.statusText.setTextColor(ContextCompat.getColor(this, R.color.status_disconnected))
            }
        }

        if (prev == null || prev.isCheckingUpdate != state.isCheckingUpdate || prev.availableUpdate != state.availableUpdate) {
            when {
                state.isCheckingUpdate -> {
                    binding.btnUpdate.setBackgroundResource(R.drawable.bg_info_card)
                    binding.btnUpdate.setTextColor(ContextCompat.getColor(this, R.color.text_secondary))
                    binding.btnUpdate.text = getString(R.string.btn_update_checking)
                }
                state.availableUpdate != null -> {
                    binding.btnUpdate.setBackgroundResource(R.drawable.bg_update_available)
                    binding.btnUpdate.setTextColor(ContextCompat.getColor(this, R.color.accent_blue))
                    binding.btnUpdate.text = getString(R.string.btn_update_available)
                }
                else -> {
                    binding.btnUpdate.setBackgroundResource(R.drawable.bg_info_card)
                    binding.btnUpdate.setTextColor(ContextCompat.getColor(this, R.color.text_primary))
                    binding.btnUpdate.text = getString(R.string.btn_update)
                }
            }
        }

        if (prev == null || prev.isPureSpeedMode != state.isPureSpeedMode) {
            val chromeVisibility = if (state.isPureSpeedMode) View.GONE else View.VISIBLE
            binding.btnUpdate.visibility = chromeVisibility
            binding.btnRotate.visibility = chromeVisibility
            binding.btnLimit.visibility = chromeVisibility
            binding.metricsRow.visibility = chromeVisibility
            applyImmersiveMode()
        }

        if (prev == null || prev.connectionReason != state.connectionReason || prev.isPureSpeedMode != state.isPureSpeedMode) {
            val hideNonActionHint = state.isPureSpeedMode &&
                (state.connectionReason == GpsConnectionReason.CONNECTED ||
                    state.connectionReason == GpsConnectionReason.WAITING_FOR_SIGNAL)
            if (hideNonActionHint) {
                binding.actionContainer.visibility = View.GONE
            } else {
                binding.actionContainer.visibility = View.VISIBLE
                when (state.connectionReason) {
                    GpsConnectionReason.CONNECTED -> {
                        binding.statusHint.visibility = View.GONE
                        binding.actionButton.visibility = View.GONE
                    }
                    GpsConnectionReason.WAITING_FOR_SIGNAL -> {
                        binding.statusHint.visibility = View.VISIBLE
                        binding.statusHint.text = getString(R.string.hint_waiting_gps)
                        binding.actionButton.visibility = View.GONE
                    }
                    GpsConnectionReason.GPS_DISABLED -> {
                        binding.statusHint.visibility = View.VISIBLE
                        binding.statusHint.text = getString(R.string.hint_gps_disabled)
                        binding.actionButton.visibility = View.VISIBLE
                        binding.actionButton.text = getString(R.string.action_enable_gps)
                    }
                    GpsConnectionReason.PERMISSION_REQUIRED -> {
                        binding.statusHint.visibility = View.VISIBLE
                        binding.statusHint.text = getString(R.string.hint_permission_required)
                        binding.actionButton.visibility = View.VISIBLE
                        binding.actionButton.text = if (permissionPermanentlyDenied) {
                            getString(R.string.action_open_settings)
                        } else {
                            getString(R.string.action_grant_permission)
                        }
                    }
                }
            }
        }

        lastRenderedState = state
    }

    private fun maybePlaySpeedAlertBeep(wasOverLimit: Boolean) {
        val now = SystemClock.elapsedRealtime()
        if (!wasOverLimit || now - lastBeepElapsedMs >= SPEED_ALERT_BEEP_COOLDOWN_MS) {
            lastBeepElapsedMs = now
            runCatching {
                if (toneGenerator == null) {
                    toneGenerator = ToneGenerator(AudioManager.STREAM_NOTIFICATION, 80)
                }
                toneGenerator?.startTone(ToneGenerator.TONE_PROP_BEEP, 180)
            }
        }
    }

    private fun showSpeedLimitDialog() {
        val currentState = viewModel.uiState.value
        val presets = listOf<Int?>(null) + SPEED_LIMIT_PRESETS
        val paddingPx = (20 * resources.displayMetrics.density).toInt()

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(paddingPx, paddingPx / 2, paddingPx, paddingPx / 4)
        }

        val radioGroup = RadioGroup(this)
        presets.forEachIndexed { index, limit ->
            val radio = RadioButton(this).apply {
                id = View.generateViewId()
                tag = limit
                text = if (limit == null) {
                    getString(R.string.limit_option_off)
                } else {
                    "$limit ${getString(R.string.unit_kmh)}"
                }
                textSize = 15f
                setPadding(8, 12, 8, 12)
            }
            radioGroup.addView(radio)
            if (limit == currentState.speedLimitKmh) {
                radioGroup.check(radio.id)
            } else if (currentState.speedLimitKmh == null && index == 0) {
                radioGroup.check(radio.id)
            }
        }

        val soundCheckBox = CheckBox(this).apply {
            text = getString(R.string.limit_sound_toggle)
            isChecked = currentState.speedAlertSoundEnabled
            setPadding(8, 18, 8, 8)
        }

        container.addView(radioGroup)
        container.addView(soundCheckBox)

        val saveSelection = {
            val checkedView = radioGroup.findViewById<RadioButton>(radioGroup.checkedRadioButtonId)
            val chosenLimit = checkedView?.tag as? Int
            val soundOn = soundCheckBox.isChecked
            prefs.edit()
                .putInt(KEY_SPEED_LIMIT, chosenLimit ?: 0)
                .putBoolean(KEY_ALERT_SOUND, soundOn)
                .apply()
            viewModel.configureSpeedAlert(limitKmh = chosenLimit, soundEnabled = soundOn)
        }

        radioGroup.setOnCheckedChangeListener { _, _ -> saveSelection() }
        soundCheckBox.setOnCheckedChangeListener { _, _ -> saveSelection() }

        AlertDialog.Builder(this)
            .setTitle(R.string.limit_dialog_title)
            .setView(container)
            .setPositiveButton(R.string.limit_dialog_close) { _, _ ->
                saveSelection()
                applyImmersiveMode()
            }
            .setOnDismissListener {
                applyImmersiveMode()
            }
            .show()
    }

    private fun handleUpdateButtonClick() {
        val existingUpdate = viewModel.uiState.value.availableUpdate
        if (existingUpdate != null) {
            showUpdateDialog(existingUpdate)
        } else if (!viewModel.uiState.value.isCheckingUpdate) {
            checkForUpdates(userInitiated = true)
        }
    }

    private fun checkForUpdates(userInitiated: Boolean) {
        viewModel.setCheckingUpdate(true)
        lifecycleScope.launch {
            when (val result = appUpdater.checkForUpdate(BuildConfig.VERSION_NAME)) {
                is UpdateCheckResult.UpdateAvailable -> {
                    viewModel.setAvailableUpdate(result.release)
                    if (userInitiated) {
                        showUpdateDialog(result.release)
                    }
                }
                is UpdateCheckResult.UpToDate -> {
                    viewModel.setAvailableUpdate(null)
                    if (userInitiated) {
                        Toast.makeText(
                            this@MainActivity,
                            getString(R.string.update_up_to_date, result.currentVersion),
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
                is UpdateCheckResult.Error -> {
                    viewModel.setCheckingUpdate(false)
                    if (userInitiated) {
                        Toast.makeText(
                            this@MainActivity,
                            getString(R.string.update_check_failed, result.message),
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
            }
        }
    }

    private fun showUpdateDialog(release: ReleaseInfo) {
        val messageBuilder = StringBuilder()
        messageBuilder.append("Phiên bản hiện tại: v${BuildConfig.VERSION_NAME}\n")
        messageBuilder.append("Phiên bản mới: v${release.versionName}")
        if (release.releaseNotes.isNotBlank()) {
            messageBuilder.append("\n\n").append(release.releaseNotes)
        }

        AlertDialog.Builder(this)
            .setTitle(R.string.update_dialog_title)
            .setMessage(messageBuilder.toString())
            .setPositiveButton(R.string.update_dialog_action) { _, _ ->
                startUpdateDownload(release)
            }
            .setNegativeButton(R.string.update_dialog_later, null)
            .setOnDismissListener { applyImmersiveMode() }
            .show()
    }

    private fun startUpdateDownload(release: ReleaseInfo) {
        val paddingPx = (24 * resources.displayMetrics.density).toInt()
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(paddingPx, paddingPx / 2, paddingPx, paddingPx / 2)
        }
        val progressText = TextView(this).apply {
            text = "0%"
            setPadding(0, 0, 0, paddingPx / 3)
        }
        val progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = false
            max = 100
            progress = 0
        }
        container.addView(progressText)
        container.addView(progressBar)

        downloadDialog?.dismiss()
        downloadDialog = AlertDialog.Builder(this)
            .setTitle(R.string.update_downloading_title)
            .setView(container)
            .setCancelable(false)
            .create()
        downloadDialog?.show()

        val targetFile = File(File(cacheDir, "updates"), "GPS-Speed-update.apk")
        lifecycleScope.launch {
            try {
                val apkFile = appUpdater.downloadApk(release.downloadUrl, targetFile) { percent ->
                    runOnUiThread {
                        progressBar.progress = percent
                        progressText.text = "$percent%"
                    }
                }
                downloadDialog?.dismiss()
                downloadDialog = null
                installDownloadedApk(apkFile)
            } catch (e: Exception) {
                downloadDialog?.dismiss()
                downloadDialog = null
                Toast.makeText(
                    this@MainActivity,
                    getString(R.string.update_download_failed, e.localizedMessage ?: "Unknown error"),
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun installDownloadedApk(apkFile: File) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !packageManager.canRequestPackageInstalls()) {
            pendingInstallApk = apkFile
            AlertDialog.Builder(this)
                .setTitle(R.string.update_permission_title)
                .setMessage(R.string.update_permission_message)
                .setPositiveButton(R.string.update_permission_open) { _, _ ->
                    val intent = Intent(
                        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:$packageName")
                    )
                    unknownSourcesLauncher.launch(intent)
                }
                .setNegativeButton(R.string.update_dialog_later, null)
                .show()
            return
        }
        launchApkInstaller(apkFile)
    }

    private fun launchApkInstaller(apkFile: File) {
        val apkUri = FileProvider.getUriForFile(
            this,
            "$packageName.fileprovider",
            apkFile
        )
        val installIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(apkUri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        startActivity(installIntent)
    }

    private fun handleActionButtonClick() {
        when (viewModel.uiState.value.connectionReason) {
            GpsConnectionReason.PERMISSION_REQUIRED -> {
                if (permissionPermanentlyDenied && hasAskedPermissionOnce) {
                    val intent = Intent(
                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.fromParts("package", packageName, null)
                    )
                    startActivity(intent)
                } else {
                    locationPermissionLauncher.launch(Manifest.permission.ACCESS_FINE_LOCATION)
                }
            }
            GpsConnectionReason.GPS_DISABLED -> {
                startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
            }
            else -> Unit
        }
    }

    private fun toggleOrientation() {
        when (requestedOrientation) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE,
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT -> {
                requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
                Toast.makeText(this, R.string.orientation_auto, Toast.LENGTH_SHORT).show()
            }
            else -> {
                val currentOrientation = resources.configuration.orientation
                if (currentOrientation == Configuration.ORIENTATION_LANDSCAPE) {
                    requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                    Toast.makeText(this, R.string.orientation_portrait, Toast.LENGTH_SHORT).show()
                } else {
                    requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                    Toast.makeText(this, R.string.orientation_landscape, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun hasFineLocationPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun isGpsProviderEnabled(): Boolean {
        return runCatching {
            locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER)
        }.getOrDefault(false)
    }

    @SuppressLint("MissingPermission")
    private fun refreshGpsTracking(forceRestart: Boolean = false) {
        val now = SystemClock.elapsedRealtime()
        val hasPermission = hasFineLocationPermission()
        val gpsEnabled = isGpsProviderEnabled()

        viewModel.onPermissionAndProviderState(
            hasLocationPermission = hasPermission,
            gpsProviderEnabled = gpsEnabled,
            nowElapsedMs = now
        )

        if (!hasPermission || !gpsEnabled) {
            stopGpsListening()
            return
        }

        if (forceRestart && isListeningGps) {
            stopGpsListening()
        }

        if (!isListeningGps) {
            val hasGpsHardware = locationManager.allProviders.contains(LocationManager.GPS_PROVIDER)
            if (hasGpsHardware) {
                locationManager.requestLocationUpdates(
                    LocationManager.GPS_PROVIDER,
                    GPS_UPDATE_INTERVAL_MS,
                    0f,
                    gpsLocationListener,
                    Looper.getMainLooper()
                )
                registerGnssCallbackCompat()
                isListeningGps = true
                lastGpsReconnectAttemptMs = now
            }
        }
    }

    private fun handleAutoReconnect(nowElapsedMs: Long) {
        val state = viewModel.uiState.value
        if (state.isConnected) {
            lastGpsReconnectAttemptMs = nowElapsedMs
            return
        }

        // Poll GPS provider state every 2s while disconnected so enabling GPS from Quick Settings
        // immediately resumes connecting without needing to leave and reopen the app.
        if (nowElapsedMs - lastProviderPollMs >= PROVIDER_POLL_INTERVAL_MS) {
            lastProviderPollMs = nowElapsedMs
            val hasPermission = hasFineLocationPermission()
            val gpsEnabled = isGpsProviderEnabled()
            if (hasPermission && gpsEnabled && state.connectionReason != GpsConnectionReason.WAITING_FOR_SIGNAL) {
                refreshGpsTracking(forceRestart = true)
                return
            }
        }

        if (state.connectionReason == GpsConnectionReason.WAITING_FOR_SIGNAL) {
            connectingDotStep = (connectingDotStep + 1) % 3
            val dots = when (connectingDotStep) {
                0 -> "."
                1 -> ".."
                else -> "..."
            }
            binding.statusHint.text = "${getString(R.string.hint_waiting_gps)}$dots"

            if (!isListeningGps || nowElapsedMs - lastGpsReconnectAttemptMs >= GPS_RECONNECT_INTERVAL_MS) {
                refreshGpsTracking(forceRestart = true)
            }
        }
    }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    private fun registerGnssCallbackCompat() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            locationManager.registerGnssStatusCallback(
                ContextCompat.getMainExecutor(this),
                gnssStatusCallback
            )
        } else {
            locationManager.registerGnssStatusCallback(gnssStatusCallback, mainHandler)
        }
    }

    private fun stopGpsListening() {
        if (!isListeningGps) return
        runCatching { locationManager.removeUpdates(gpsLocationListener) }
        runCatching { locationManager.unregisterGnssStatusCallback(gnssStatusCallback) }
        isListeningGps = false
    }

    companion object {
        private const val GPS_UPDATE_INTERVAL_MS = 500L
        private const val UI_UPDATE_INTERVAL_MS = 500L
        private const val PROVIDER_POLL_INTERVAL_MS = 2_000L
        private const val GPS_RECONNECT_INTERVAL_MS = 12_000L
        private const val SPEED_ALERT_BEEP_COOLDOWN_MS = 5_000L
        private const val DIMMED_SCREEN_BRIGHTNESS = 0.01f
        private const val DIMMED_UI_ALPHA = 0.45f
        private const val PREFS_NAME = "gps_speed_prefs"
        private const val KEY_SPEED_LIMIT = "speed_limit_kmh"
        private const val KEY_ALERT_SOUND = "speed_alert_sound"
        private val SPEED_LIMIT_PRESETS = listOf(50, 60, 70)
    }
}
