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
    fun projectMidpointSpeed_isDampedAndNeverProjectsAboveZeroWhenStopped() {
        assertEquals(42, SpeedCalculator.projectMidpointSpeed(latestSpeed = 40, previousSpeed = 34))
        assertEquals(38, SpeedCalculator.projectMidpointSpeed(latestSpeed = 40, previousSpeed = 46))
        assertEquals(44, SpeedCalculator.projectMidpointSpeed(latestSpeed = 40, previousSpeed = 10)) // clamped +4
        assertEquals(40, SpeedCalculator.projectMidpointSpeed(latestSpeed = 40, previousSpeed = 40))
        assertEquals(0, SpeedCalculator.projectMidpointSpeed(latestSpeed = 0, previousSpeed = 20))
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

        // Moving at 72 km/h (20 m/s) -> immediately displays 72 with zero lag, triggers alert & auto Pure Mode
        vm.onLocationUpdate(true, 20f, true, 5f, nowElapsedMs = 17_000L)
        assertFalse(vm.uiState.value.isScreenDimmed)
        assertEquals(72, vm.uiState.value.speedKmh)
        assertTrue(vm.uiState.value.isOverSpeedLimit)
        assertTrue(vm.uiState.value.isPureSpeedMode)

        // User taps to exit Pure Speed Mode while moving -> stays exited during 10s grace period
        assertFalse(vm.togglePureSpeedMode(nowElapsedMs = 18_000L))
        assertFalse(vm.uiState.value.isPureSpeedMode)
        vm.onDisplayTick(nowElapsedMs = 22_000L)
        assertFalse(vm.uiState.value.isPureSpeedMode)

        // After 10s grace period while still moving -> auto re-enters Pure Speed Mode
        vm.onLocationUpdate(true, 20f, true, 5f, nowElapsedMs = 28_000L)
        assertTrue(vm.uiState.value.isPureSpeedMode)

        // Vehicle stops (0 km/h) -> immediately shows 0 and exits auto Pure Speed Mode after 3s
        vm.onLocationUpdate(true, 0f, true, 5f, nowElapsedMs = 29_000L)
        assertEquals(0, vm.uiState.value.speedKmh)
        vm.onDisplayTick(nowElapsedMs = 32_500L) // >= 3s stopped
        assertFalse(vm.uiState.value.isPureSpeedMode)
    }

    @Test
    fun viewModel_transitionsBetweenConnectedAndNotConnectedWithImmediateSpeed() {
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

        // First GPS fix arrives (54 km/h) -> immediately Connected with 54 km/h (zero delay)
        vm.onLocationUpdate(
            hasSpeed = true,
            speedMps = 15f, // 54 km/h
            hasAccuracy = true,
            accuracyMeters = 4.2f,
            nowElapsedMs = 3_000L
        )
        assertTrue(vm.uiState.value.isConnected)
        assertEquals(GpsConnectionReason.CONNECTED, vm.uiState.value.connectionReason)
        assertEquals(54, vm.uiState.value.speedKmh)
        assertEquals(54, vm.uiState.value.maxSpeedKmh)
        assertEquals(4, vm.uiState.value.accuracyMeters)

        // Second fix accelerating to 63 km/h (17.5 m/s) -> immediate 63, +500ms tick projects 66
        vm.onLocationUpdate(true, 17.5f, true, 4.0f, nowElapsedMs = 4_000L)
        assertEquals(63, vm.uiState.value.speedKmh)
        vm.onDisplayTick(nowElapsedMs = 4_500L)
        assertEquals(66, vm.uiState.value.speedKmh)

        vm.onDisplayTick(nowElapsedMs = 15_000L)
        assertFalse(vm.uiState.value.isConnected)
        assertEquals(GpsConnectionReason.WAITING_FOR_SIGNAL, vm.uiState.value.connectionReason)
        assertEquals(0, vm.uiState.value.speedKmh)
        assertEquals(66, vm.uiState.value.maxSpeedKmh)
        assertNull(vm.uiState.value.accuracyMeters)

        vm.resetMaxSpeed()
        assertEquals(0, vm.uiState.value.maxSpeedKmh)
    }
}
