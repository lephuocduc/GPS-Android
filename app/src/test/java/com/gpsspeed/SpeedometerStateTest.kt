package com.gpsspeed

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeedometerStateTest {

    @Test
    fun metersPerSecondToKmh_convertsAndClampsNoise() {
        assertEquals(0, SpeedCalculator.metersPerSecondToKmh(-1f))
        assertEquals(0, SpeedCalculator.metersPerSecondToKmh(0f))
        assertEquals(0, SpeedCalculator.metersPerSecondToKmh(0.1f)) // 0.36 km/h < 0.5 threshold
        assertEquals(0, SpeedCalculator.metersPerSecondToKmh(Float.NaN))
        assertEquals(0, SpeedCalculator.metersPerSecondToKmh(Float.POSITIVE_INFINITY))
        assertEquals(36, SpeedCalculator.metersPerSecondToKmh(10f))
        assertEquals(100, SpeedCalculator.metersPerSecondToKmh(27.7778f))
    }

    @Test
    fun isFixFresh_checksTimeoutBoundary() {
        assertFalse(SpeedCalculator.isFixFresh(null, 10_000L))
        assertTrue(SpeedCalculator.isFixFresh(10_000L, 10_000L))
        assertTrue(SpeedCalculator.isFixFresh(10_000L, 20_000L))
        assertFalse(SpeedCalculator.isFixFresh(10_000L, 20_001L))
        assertFalse(SpeedCalculator.isFixFresh(10_000L, 9_999L))
    }

    @Test
    fun stepDisplayedSpeed_updatesTwicePerSecondSmoothly() {
        assertEquals(42, SpeedCalculator.stepDisplayedSpeed(40, 44, isFirstHalfStep = true))
        assertEquals(44, SpeedCalculator.stepDisplayedSpeed(42, 44, isFirstHalfStep = false))
        assertEquals(41, SpeedCalculator.stepDisplayedSpeed(40, 41, isFirstHalfStep = true))
        assertEquals(40, SpeedCalculator.stepDisplayedSpeed(40, 40, isFirstHalfStep = true))
    }

    @Test
    fun speedLimitAndAutoDimHelpers_behaveCorrectly() {
        assertFalse(SpeedCalculator.isOverSpeedLimit(60, null))
        assertFalse(SpeedCalculator.isOverSpeedLimit(60, 60))
        assertTrue(SpeedCalculator.isOverSpeedLimit(61, 60))

        assertFalse(SpeedCalculator.shouldDimScreen(null, 20_000L))
        assertFalse(SpeedCalculator.shouldDimScreen(1_000L, 15_999L))
        assertTrue(SpeedCalculator.shouldDimScreen(1_000L, 16_000L))
    }

    @Test
    fun versionComparator_detectsNewerVersions() {
        assertTrue(VersionComparator.isNewer("v1.0.2", "1.0.1"))
        assertTrue(VersionComparator.isNewer("1.0.10", "1.0.2"))
        assertTrue(VersionComparator.isNewer("1.1.0", "1.0.99"))
        assertTrue(VersionComparator.isNewer("2.0.0", "1.9.9"))
        assertFalse(VersionComparator.isNewer("1.0.2", "1.0.2"))
        assertFalse(VersionComparator.isNewer("v1.0.1", "1.0.2"))
        assertFalse(VersionComparator.isNewer("", "1.0.2"))
    }

    @Test
    fun viewModel_speedLimitAlertAndAutoDimLifecycle() {
        val vm = SpeedometerViewModel()
        vm.configureSpeedAlert(limitKmh = 50, soundEnabled = true)
        vm.onPermissionAndProviderState(true, true, nowElapsedMs = 1_000L)

        // Stationary for 15s -> dims screen
        vm.onDisplayTick(nowElapsedMs = 16_000L)
        assertTrue(vm.uiState.value.isScreenDimmed)

        // User touches screen -> brightens immediately
        vm.onUserInteraction(nowElapsedMs = 16_500L)
        assertFalse(vm.uiState.value.isScreenDimmed)

        // Moving at 72 km/h (20 m/s) -> stays bright, auto-enters Pure Speed Mode, triggers speed alert > 50
        vm.onLocationUpdate(true, 20f, true, 5f, nowElapsedMs = 17_000L)
        assertFalse(vm.uiState.value.isScreenDimmed)
        // First half-step: 0 -> 36 (<= 50), already >= 5 km/h -> auto Pure Speed Mode ON
        assertEquals(36, vm.uiState.value.speedKmh)
        assertFalse(vm.uiState.value.isOverSpeedLimit)
        assertTrue(vm.uiState.value.isPureSpeedMode)
        // Second 500ms tick: 36 -> 72 (> 50) -> alert active
        vm.onDisplayTick(nowElapsedMs = 17_500L)
        assertEquals(72, vm.uiState.value.speedKmh)
        assertTrue(vm.uiState.value.isOverSpeedLimit)

        // User taps to exit Pure Speed Mode while moving -> stays exited during 10s grace period
        assertFalse(vm.togglePureSpeedMode(nowElapsedMs = 18_000L))
        assertFalse(vm.uiState.value.isPureSpeedMode)
        vm.onDisplayTick(nowElapsedMs = 22_000L)
        assertFalse(vm.uiState.value.isPureSpeedMode)

        // After 10s grace period while still moving -> auto re-enters Pure Speed Mode
        vm.onLocationUpdate(true, 20f, true, 5f, nowElapsedMs = 28_000L)
        vm.onDisplayTick(nowElapsedMs = 28_500L)
        assertTrue(vm.uiState.value.isPureSpeedMode)

        // Vehicle stops (0 km/h) -> after 3s stationary, auto Pure Speed Mode exits
        vm.onLocationUpdate(true, 0f, true, 5f, nowElapsedMs = 29_000L)
        vm.onDisplayTick(nowElapsedMs = 29_500L)
        vm.onDisplayTick(nowElapsedMs = 30_000L) // reaches 0 km/h
        vm.onDisplayTick(nowElapsedMs = 33_500L) // >= 3s stopped
        assertFalse(vm.uiState.value.isPureSpeedMode)
    }

    @Test
    fun viewModel_transitionsBetweenConnectedAndNotConnectedWith2HzTicks() {
        val vm = SpeedometerViewModel()

        vm.onPermissionAndProviderState(
            hasLocationPermission = false,
            gpsProviderEnabled = true,
            nowElapsedMs = 1_000L
        )
        assertFalse(vm.uiState.value.isConnected)
        assertEquals(GpsConnectionReason.PERMISSION_REQUIRED, vm.uiState.value.connectionReason)

        vm.onPermissionAndProviderState(
            hasLocationPermission = true,
            gpsProviderEnabled = true,
            nowElapsedMs = 2_000L
        )
        assertFalse(vm.uiState.value.isConnected)
        assertEquals(GpsConnectionReason.WAITING_FOR_SIGNAL, vm.uiState.value.connectionReason)

        vm.onLocationUpdate(
            hasSpeed = true,
            speedMps = 15f, // 54 km/h
            hasAccuracy = true,
            accuracyMeters = 4.2f,
            nowElapsedMs = 3_000L
        )
        assertTrue(vm.uiState.value.isConnected)
        assertEquals(GpsConnectionReason.CONNECTED, vm.uiState.value.connectionReason)
        assertEquals(27, vm.uiState.value.speedKmh)
        assertEquals(54, vm.uiState.value.maxSpeedKmh)
        assertEquals(4, vm.uiState.value.accuracyMeters)

        vm.onDisplayTick(nowElapsedMs = 3_500L)
        assertEquals(54, vm.uiState.value.speedKmh)

        vm.onDisplayTick(nowElapsedMs = 14_000L)
        assertFalse(vm.uiState.value.isConnected)
        assertEquals(GpsConnectionReason.WAITING_FOR_SIGNAL, vm.uiState.value.connectionReason)
        assertEquals(0, vm.uiState.value.speedKmh)
        assertEquals(54, vm.uiState.value.maxSpeedKmh)
        assertNull(vm.uiState.value.accuracyMeters)

        vm.resetMaxSpeed()
        assertEquals(0, vm.uiState.value.maxSpeedKmh)
    }
}
