package com.gpsspeed

import kotlin.math.abs
import kotlin.math.roundToInt

enum class GpsConnectionReason {
    CONNECTED,
    WAITING_FOR_SIGNAL,
    GPS_DISABLED,
    PERMISSION_REQUIRED
}

data class SpeedometerUiState(
    val speedKmh: Int = 0,
    val maxSpeedKmh: Int = 0,
    val isConnected: Boolean = false,
    val connectionReason: GpsConnectionReason = GpsConnectionReason.WAITING_FOR_SIGNAL,
    val accuracyMeters: Int? = null,
    val satellitesUsed: Int? = null,
    val satellitesVisible: Int? = null,
    val availableUpdate: ReleaseInfo? = null,
    val isCheckingUpdate: Boolean = false,
    val speedLimitKmh: Int? = null,
    val speedAlertSoundEnabled: Boolean = true,
    val isOverSpeedLimit: Boolean = false,
    val isScreenDimmed: Boolean = false,
    val isPureSpeedMode: Boolean = false
)

object SpeedCalculator {
    const val MPS_TO_KMH = 3.6f
    const val STATIONARY_THRESHOLD_KMH = 0.5f
    const val STATIONARY_DIM_MAX_KMH = 2
    const val AUTO_PURE_MODE_SPEED_KMH = 5
    const val AUTO_PURE_MODE_EXIT_DELAY_MS = 3_000L
    const val MANUAL_PURE_MODE_OVERRIDE_MS = 10_000L
    const val GPS_FIX_TIMEOUT_MS = 10_000L
    const val AUTO_DIM_DELAY_MS = 15_000L

    fun metersPerSecondToKmh(speedMps: Float): Int {
        if (!speedMps.isFinite() || speedMps <= 0f) return 0
        val kmh = speedMps * MPS_TO_KMH
        if (kmh < STATIONARY_THRESHOLD_KMH) return 0
        return kmh.roundToInt()
    }

    fun isFixFresh(
        lastFixElapsedMs: Long?,
        nowElapsedMs: Long,
        timeoutMs: Long = GPS_FIX_TIMEOUT_MS
    ): Boolean {
        if (lastFixElapsedMs == null) return false
        val age = nowElapsedMs - lastFixElapsedMs
        return age in 0..timeoutMs
    }

    /**
     * Computes a light, damped intermediate speed for the +500ms tick between 1 Hz GPS fixes
     * when the vehicle is actively accelerating or decelerating, without adding input lag.
     */
    fun projectMidpointSpeed(
        latestSpeed: Int,
        previousSpeed: Int
    ): Int {
        if (latestSpeed <= 0) return 0
        val delta = latestSpeed - previousSpeed
        if (abs(delta) < 2) return latestSpeed
        val step = (delta / 3).coerceIn(-4, 4)
        return (latestSpeed + step).coerceAtLeast(0)
    }

    fun isOverSpeedLimit(speedKmh: Int, speedLimitKmh: Int?): Boolean {
        return speedLimitKmh != null && speedLimitKmh > 0 && speedKmh > speedLimitKmh
    }

    fun shouldDimScreen(
        stationarySinceElapsedMs: Long?,
        nowElapsedMs: Long,
        delayMs: Long = AUTO_DIM_DELAY_MS
    ): Boolean {
        if (stationarySinceElapsedMs == null) return false
        val elapsed = nowElapsedMs - stationarySinceElapsedMs
        return elapsed >= delayMs
    }
}
