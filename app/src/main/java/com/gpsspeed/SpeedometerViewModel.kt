package com.gpsspeed

import androidx.lifecycle.ViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlin.math.max
import kotlin.math.roundToInt

class SpeedometerViewModel : ViewModel() {

    private val _uiState = MutableStateFlow(SpeedometerUiState())
    val uiState: StateFlow<SpeedometerUiState> = _uiState.asStateFlow()

    private var hasPermission: Boolean = false
    private var isGpsProviderEnabled: Boolean = false
    private var lastFixElapsedMs: Long? = null
    private var targetSpeedKmh: Int = 0
    private var latestAccuracyMeters: Int? = null
    private var pendingFirstHalfStep: Boolean = false
    private var stationarySinceElapsedMs: Long? = null
    var hasAutoCheckedUpdate: Boolean = false

    fun configureSpeedAlert(limitKmh: Int?, soundEnabled: Boolean) {
        val normalizedLimit = limitKmh?.takeIf { it > 0 }
        _uiState.update { state ->
            val over = SpeedCalculator.isOverSpeedLimit(state.speedKmh, normalizedLimit)
            if (state.speedLimitKmh == normalizedLimit &&
                state.speedAlertSoundEnabled == soundEnabled &&
                state.isOverSpeedLimit == over
            ) {
                state
            } else {
                state.copy(
                    speedLimitKmh = normalizedLimit,
                    speedAlertSoundEnabled = soundEnabled,
                    isOverSpeedLimit = over
                )
            }
        }
    }

    fun onUserInteraction(nowElapsedMs: Long) {
        if (_uiState.value.speedKmh <= SpeedCalculator.STATIONARY_DIM_MAX_KMH) {
            stationarySinceElapsedMs = nowElapsedMs
        }
        if (_uiState.value.isScreenDimmed) {
            _uiState.update { it.copy(isScreenDimmed = false) }
        }
    }

    fun togglePureSpeedMode(): Boolean {
        val next = !_uiState.value.isPureSpeedMode
        _uiState.update { it.copy(isPureSpeedMode = next) }
        return next
    }

    fun onPermissionAndProviderState(
        hasLocationPermission: Boolean,
        gpsProviderEnabled: Boolean,
        nowElapsedMs: Long
    ) {
        hasPermission = hasLocationPermission
        isGpsProviderEnabled = gpsProviderEnabled

        if (!hasPermission) {
            clearFixState()
            val shouldDim = updateStationaryAndShouldDim(speedKmh = 0, nowElapsedMs = nowElapsedMs)
            _uiState.update {
                if (!it.isConnected &&
                    it.connectionReason == GpsConnectionReason.PERMISSION_REQUIRED &&
                    it.speedKmh == 0 &&
                    !it.isOverSpeedLimit &&
                    it.isScreenDimmed == shouldDim &&
                    it.accuracyMeters == null &&
                    it.satellitesUsed == null
                ) {
                    it
                } else {
                    it.copy(
                        speedKmh = 0,
                        isConnected = false,
                        connectionReason = GpsConnectionReason.PERMISSION_REQUIRED,
                        accuracyMeters = null,
                        satellitesUsed = null,
                        satellitesVisible = null,
                        isOverSpeedLimit = false,
                        isScreenDimmed = shouldDim
                    )
                }
            }
            return
        }

        if (!isGpsProviderEnabled) {
            clearFixState()
            val shouldDim = updateStationaryAndShouldDim(speedKmh = 0, nowElapsedMs = nowElapsedMs)
            _uiState.update {
                if (!it.isConnected &&
                    it.connectionReason == GpsConnectionReason.GPS_DISABLED &&
                    it.speedKmh == 0 &&
                    !it.isOverSpeedLimit &&
                    it.isScreenDimmed == shouldDim &&
                    it.accuracyMeters == null &&
                    it.satellitesUsed == null
                ) {
                    it
                } else {
                    it.copy(
                        speedKmh = 0,
                        isConnected = false,
                        connectionReason = GpsConnectionReason.GPS_DISABLED,
                        accuracyMeters = null,
                        satellitesUsed = null,
                        satellitesVisible = null,
                        isOverSpeedLimit = false,
                        isScreenDimmed = shouldDim
                    )
                }
            }
            return
        }

        onDisplayTick(nowElapsedMs)
    }

    /**
     * Records the latest GPS fix without forcing an immediate UI redraw;
     * the 500ms (2 Hz) display tick consumes this value to keep UI work minimal and steady.
     */
    fun onLocationUpdate(
        hasSpeed: Boolean,
        speedMps: Float,
        hasAccuracy: Boolean,
        accuracyMeters: Float,
        nowElapsedMs: Long
    ) {
        if (!hasPermission || !isGpsProviderEnabled) return

        val wasDisconnected = !_uiState.value.isConnected
        lastFixElapsedMs = nowElapsedMs
        targetSpeedKmh = if (hasSpeed) {
            SpeedCalculator.metersPerSecondToKmh(speedMps)
        } else {
            0
        }
        latestAccuracyMeters = if (hasAccuracy && accuracyMeters.isFinite() && accuracyMeters >= 0f) {
            accuracyMeters.roundToInt()
        } else {
            null
        }
        pendingFirstHalfStep = true

        // Immediately reflect transition from Not connected -> Connected on first fix
        if (wasDisconnected) {
            onDisplayTick(nowElapsedMs)
        }
    }

    fun onSatellitesChanged(usedInFix: Int, visibleTotal: Int) {
        _uiState.update { state ->
            if (state.satellitesUsed == usedInFix && state.satellitesVisible == visibleTotal) {
                state
            } else {
                state.copy(
                    satellitesUsed = usedInFix,
                    satellitesVisible = visibleTotal
                )
            }
        }
    }

    fun onGpsStopped() {
        clearFixState()
        val reason = when {
            !hasPermission -> GpsConnectionReason.PERMISSION_REQUIRED
            !isGpsProviderEnabled -> GpsConnectionReason.GPS_DISABLED
            else -> GpsConnectionReason.WAITING_FOR_SIGNAL
        }
        _uiState.update { state ->
            if (!state.isConnected &&
                state.connectionReason == reason &&
                state.speedKmh == 0 &&
                !state.isOverSpeedLimit &&
                state.accuracyMeters == null
            ) {
                state
            } else {
                state.copy(
                    speedKmh = 0,
                    isConnected = false,
                    connectionReason = reason,
                    accuracyMeters = null,
                    isOverSpeedLimit = false
                )
            }
        }
    }

    /**
     * Invoked every 500ms (2 times per second) while the Activity is in the foreground.
     * Handles GPS staleness, 2 Hz displayed speed updates, speed limit alerts, and stationary auto-dim.
     */
    fun onDisplayTick(nowElapsedMs: Long) {
        if (!hasPermission) {
            val shouldDim = updateStationaryAndShouldDim(speedKmh = 0, nowElapsedMs = nowElapsedMs)
            _uiState.update {
                if (!it.isConnected &&
                    it.connectionReason == GpsConnectionReason.PERMISSION_REQUIRED &&
                    it.speedKmh == 0 &&
                    !it.isOverSpeedLimit &&
                    it.isScreenDimmed == shouldDim
                ) {
                    it
                } else {
                    it.copy(
                        speedKmh = 0,
                        isConnected = false,
                        connectionReason = GpsConnectionReason.PERMISSION_REQUIRED,
                        isOverSpeedLimit = false,
                        isScreenDimmed = shouldDim
                    )
                }
            }
            return
        }

        if (!isGpsProviderEnabled) {
            val shouldDim = updateStationaryAndShouldDim(speedKmh = 0, nowElapsedMs = nowElapsedMs)
            _uiState.update {
                if (!it.isConnected &&
                    it.connectionReason == GpsConnectionReason.GPS_DISABLED &&
                    it.speedKmh == 0 &&
                    !it.isOverSpeedLimit &&
                    it.isScreenDimmed == shouldDim
                ) {
                    it
                } else {
                    it.copy(
                        speedKmh = 0,
                        isConnected = false,
                        connectionReason = GpsConnectionReason.GPS_DISABLED,
                        isOverSpeedLimit = false,
                        isScreenDimmed = shouldDim
                    )
                }
            }
            return
        }

        val fresh = SpeedCalculator.isFixFresh(lastFixElapsedMs, nowElapsedMs)
        if (!fresh) {
            targetSpeedKmh = 0
            latestAccuracyMeters = null
            pendingFirstHalfStep = false
            val shouldDim = updateStationaryAndShouldDim(speedKmh = 0, nowElapsedMs = nowElapsedMs)
            _uiState.update { state ->
                if (!state.isConnected &&
                    state.connectionReason == GpsConnectionReason.WAITING_FOR_SIGNAL &&
                    state.speedKmh == 0 &&
                    !state.isOverSpeedLimit &&
                    state.isScreenDimmed == shouldDim &&
                    state.accuracyMeters == null
                ) {
                    state
                } else {
                    state.copy(
                        speedKmh = 0,
                        isConnected = false,
                        connectionReason = GpsConnectionReason.WAITING_FOR_SIGNAL,
                        accuracyMeters = null,
                        isOverSpeedLimit = false,
                        isScreenDimmed = shouldDim
                    )
                }
            }
            return
        }

        val currentState = _uiState.value
        val nextSpeed = SpeedCalculator.stepDisplayedSpeed(
            currentDisplayed = currentState.speedKmh,
            targetSpeed = targetSpeedKmh,
            isFirstHalfStep = pendingFirstHalfStep
        )
        pendingFirstHalfStep = false

        val nextMax = max(currentState.maxSpeedKmh, max(nextSpeed, targetSpeedKmh))
        val isOverLimit = SpeedCalculator.isOverSpeedLimit(nextSpeed, currentState.speedLimitKmh)
        val shouldDim = updateStationaryAndShouldDim(speedKmh = nextSpeed, nowElapsedMs = nowElapsedMs)

        if (currentState.isConnected &&
            currentState.connectionReason == GpsConnectionReason.CONNECTED &&
            currentState.speedKmh == nextSpeed &&
            currentState.maxSpeedKmh == nextMax &&
            currentState.accuracyMeters == latestAccuracyMeters &&
            currentState.isOverSpeedLimit == isOverLimit &&
            currentState.isScreenDimmed == shouldDim
        ) {
            return
        }

        _uiState.update { state ->
            state.copy(
                speedKmh = nextSpeed,
                maxSpeedKmh = nextMax,
                isConnected = true,
                connectionReason = GpsConnectionReason.CONNECTED,
                accuracyMeters = latestAccuracyMeters,
                isOverSpeedLimit = isOverLimit,
                isScreenDimmed = shouldDim
            )
        }
    }

    fun resetMaxSpeed() {
        _uiState.update { state ->
            state.copy(maxSpeedKmh = state.speedKmh)
        }
    }

    fun setCheckingUpdate(checking: Boolean) {
        _uiState.update {
            if (it.isCheckingUpdate == checking) it else it.copy(isCheckingUpdate = checking)
        }
    }

    fun setAvailableUpdate(release: ReleaseInfo?) {
        _uiState.update { it.copy(availableUpdate = release, isCheckingUpdate = false) }
    }

    private fun updateStationaryAndShouldDim(speedKmh: Int, nowElapsedMs: Long): Boolean {
        if (speedKmh > SpeedCalculator.STATIONARY_DIM_MAX_KMH) {
            stationarySinceElapsedMs = null
            return false
        }
        if (stationarySinceElapsedMs == null) {
            stationarySinceElapsedMs = nowElapsedMs
        }
        return SpeedCalculator.shouldDimScreen(stationarySinceElapsedMs, nowElapsedMs)
    }

    private fun clearFixState() {
        lastFixElapsedMs = null
        targetSpeedKmh = 0
        latestAccuracyMeters = null
        pendingFirstHalfStep = false
    }
}
