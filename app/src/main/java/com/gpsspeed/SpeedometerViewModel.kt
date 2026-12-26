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
    var hasAutoCheckedUpdate: Boolean = false

    fun onPermissionAndProviderState(
        hasLocationPermission: Boolean,
        gpsProviderEnabled: Boolean,
        nowElapsedMs: Long
    ) {
        hasPermission = hasLocationPermission
        isGpsProviderEnabled = gpsProviderEnabled

        if (!hasPermission) {
            lastFixElapsedMs = null
            _uiState.update {
                it.copy(
                    speedKmh = 0,
                    isConnected = false,
                    connectionReason = GpsConnectionReason.PERMISSION_REQUIRED,
                    accuracyMeters = null,
                    satellitesUsed = null,
                    satellitesVisible = null
                )
            }
            return
        }

        if (!isGpsProviderEnabled) {
            lastFixElapsedMs = null
            _uiState.update {
                it.copy(
                    speedKmh = 0,
                    isConnected = false,
                    connectionReason = GpsConnectionReason.GPS_DISABLED,
                    accuracyMeters = null,
                    satellitesUsed = null,
                    satellitesVisible = null
                )
            }
            return
        }

        evaluateConnection(nowElapsedMs)
    }

    fun onLocationUpdate(
        hasSpeed: Boolean,
        speedMps: Float,
        hasAccuracy: Boolean,
        accuracyMeters: Float,
        nowElapsedMs: Long
    ) {
        if (!hasPermission || !isGpsProviderEnabled) return

        lastFixElapsedMs = nowElapsedMs
        val currentKmh = if (hasSpeed) {
            SpeedCalculator.metersPerSecondToKmh(speedMps)
        } else {
            0
        }
        val roundedAccuracy = if (hasAccuracy && accuracyMeters.isFinite() && accuracyMeters >= 0f) {
            accuracyMeters.roundToInt()
        } else {
            null
        }

        _uiState.update { state ->
            state.copy(
                speedKmh = currentKmh,
                maxSpeedKmh = max(state.maxSpeedKmh, currentKmh),
                isConnected = true,
                connectionReason = GpsConnectionReason.CONNECTED,
                accuracyMeters = roundedAccuracy
            )
        }
    }

    fun onSatellitesChanged(usedInFix: Int, visibleTotal: Int) {
        _uiState.update { state ->
            state.copy(
                satellitesUsed = usedInFix,
                satellitesVisible = visibleTotal
            )
        }
    }

    fun onGpsStopped() {
        lastFixElapsedMs = null
        _uiState.update { state ->
            state.copy(
                speedKmh = 0,
                isConnected = false,
                connectionReason = when {
                    !hasPermission -> GpsConnectionReason.PERMISSION_REQUIRED
                    !isGpsProviderEnabled -> GpsConnectionReason.GPS_DISABLED
                    else -> GpsConnectionReason.WAITING_FOR_SIGNAL
                },
                accuracyMeters = null
            )
        }
    }

    fun evaluateConnection(nowElapsedMs: Long) {
        if (!hasPermission) {
            _uiState.update {
                it.copy(
                    speedKmh = 0,
                    isConnected = false,
                    connectionReason = GpsConnectionReason.PERMISSION_REQUIRED
                )
            }
            return
        }

        if (!isGpsProviderEnabled) {
            _uiState.update {
                it.copy(
                    speedKmh = 0,
                    isConnected = false,
                    connectionReason = GpsConnectionReason.GPS_DISABLED
                )
            }
            return
        }

        val fresh = SpeedCalculator.isFixFresh(lastFixElapsedMs, nowElapsedMs)
        if (!fresh) {
            _uiState.update { state ->
                if (!state.isConnected && state.connectionReason == GpsConnectionReason.WAITING_FOR_SIGNAL && state.speedKmh == 0) {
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
        }
    }

    fun resetMaxSpeed() {
        _uiState.update { state ->
            state.copy(maxSpeedKmh = state.speedKmh)
        }
    }

    fun setCheckingUpdate(checking: Boolean) {
        _uiState.update { it.copy(isCheckingUpdate = checking) }
    }

    fun setAvailableUpdate(release: ReleaseInfo?) {
        _uiState.update { it.copy(availableUpdate = release, isCheckingUpdate = false) }
    }
}
