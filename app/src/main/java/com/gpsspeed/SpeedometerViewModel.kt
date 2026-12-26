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
    var hasAutoCheckedUpdate: Boolean = false

    fun onPermissionAndProviderState(
        hasLocationPermission: Boolean,
        gpsProviderEnabled: Boolean,
        nowElapsedMs: Long
    ) {
        hasPermission = hasLocationPermission
        isGpsProviderEnabled = gpsProviderEnabled

        if (!hasPermission) {
            clearFixState()
            _uiState.update {
                if (!it.isConnected &&
                    it.connectionReason == GpsConnectionReason.PERMISSION_REQUIRED &&
                    it.speedKmh == 0 &&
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
                        satellitesVisible = null
                    )
                }
            }
            return
        }

        if (!isGpsProviderEnabled) {
            clearFixState()
            _uiState.update {
                if (!it.isConnected &&
                    it.connectionReason == GpsConnectionReason.GPS_DISABLED &&
                    it.speedKmh == 0 &&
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
                        satellitesVisible = null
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
                state.accuracyMeters == null
            ) {
                state
            } else {
                state.copy(
                    speedKmh = 0,
                    isConnected = false,
                    connectionReason = reason,
                    accuracyMeters = null
                )
            }
        }
    }

    /**
     * Invoked every 500ms (2 times per second) while the Activity is in the foreground.
     * Handles both GPS connection staleness checks and 2 Hz displayed speed updates.
     */
    fun onDisplayTick(nowElapsedMs: Long) {
        if (!hasPermission) {
            _uiState.update {
                if (!it.isConnected && it.connectionReason == GpsConnectionReason.PERMISSION_REQUIRED && it.speedKmh == 0) {
                    it
                } else {
                    it.copy(
                        speedKmh = 0,
                        isConnected = false,
                        connectionReason = GpsConnectionReason.PERMISSION_REQUIRED
                    )
                }
            }
            return
        }

        if (!isGpsProviderEnabled) {
            _uiState.update {
                if (!it.isConnected && it.connectionReason == GpsConnectionReason.GPS_DISABLED && it.speedKmh == 0) {
                    it
                } else {
                    it.copy(
                        speedKmh = 0,
                        isConnected = false,
                        connectionReason = GpsConnectionReason.GPS_DISABLED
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
            _uiState.update { state ->
                if (!state.isConnected &&
                    state.connectionReason == GpsConnectionReason.WAITING_FOR_SIGNAL &&
                    state.speedKmh == 0 &&
                    state.accuracyMeters == null
                ) {
                    state
                } else {
                    state.copy(
                        speedKmh = 0,
                        isConnected = false,
                        connectionReason = GpsConnectionReason.WAITING_FOR_SIGNAL,
                        accuracyMeters = null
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
        if (currentState.isConnected &&
            currentState.connectionReason == GpsConnectionReason.CONNECTED &&
            currentState.speedKmh == nextSpeed &&
            currentState.maxSpeedKmh == nextMax &&
            currentState.accuracyMeters == latestAccuracyMeters
        ) {
            return
        }

        _uiState.update { state ->
            state.copy(
                speedKmh = nextSpeed,
                maxSpeedKmh = nextMax,
                isConnected = true,
                connectionReason = GpsConnectionReason.CONNECTED,
                accuracyMeters = latestAccuracyMeters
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

    private fun clearFixState() {
        lastFixElapsedMs = null
        targetSpeedKmh = 0
        latestAccuracyMeters = null
        pendingFirstHalfStep = false
    }
}
