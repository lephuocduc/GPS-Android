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
        assertTrue(SpeedCalculator.isFixFresh(10_000L, 15_000L))
        assertFalse(SpeedCalculator.isFixFresh(10_000L, 15_001L))
        assertFalse(SpeedCalculator.isFixFresh(10_000L, 9_999L))
    }

    @Test
    fun stepDisplayedSpeed_updatesTwicePerSecondSmoothly() {
        // First 500ms tick moves halfway (40 -> 42), second 500ms tick snaps to target (42 -> 44)
        assertEquals(42, SpeedCalculator.stepDisplayedSpeed(40, 44, isFirstHalfStep = true))
        assertEquals(44, SpeedCalculator.stepDisplayedSpeed(42, 44, isFirstHalfStep = false))

        // Small diff (<= 1 km/h) snaps immediately
        assertEquals(41, SpeedCalculator.stepDisplayedSpeed(40, 41, isFirstHalfStep = true))
        assertEquals(40, SpeedCalculator.stepDisplayedSpeed(40, 40, isFirstHalfStep = true))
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
    fun viewModel_transitionsBetweenConnectedAndNotConnectedWith2HzTicks() {
        val vm = SpeedometerViewModel()

        // Missing permission -> Not connected
        vm.onPermissionAndProviderState(
            hasLocationPermission = false,
            gpsProviderEnabled = true,
            nowElapsedMs = 1_000L
        )
        assertFalse(vm.uiState.value.isConnected)
        assertEquals(GpsConnectionReason.PERMISSION_REQUIRED, vm.uiState.value.connectionReason)

        // Permission granted, GPS enabled, waiting for first fix -> Not connected
        vm.onPermissionAndProviderState(
            hasLocationPermission = true,
            gpsProviderEnabled = true,
            nowElapsedMs = 2_000L
        )
        assertFalse(vm.uiState.value.isConnected)
        assertEquals(GpsConnectionReason.WAITING_FOR_SIGNAL, vm.uiState.value.connectionReason)

        // First fresh GPS fix arrives (54 km/h) -> immediately Connected, first half-step shown (27 km/h)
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

        // Next 500ms tick snaps to full target speed (54 km/h)
        vm.onDisplayTick(nowElapsedMs = 3_500L)
        assertEquals(54, vm.uiState.value.speedKmh)

        // Signal goes stale after timeout -> Not connected & speed resets to 0, max speed kept
        vm.onDisplayTick(nowElapsedMs = 9_000L)
        assertFalse(vm.uiState.value.isConnected)
        assertEquals(GpsConnectionReason.WAITING_FOR_SIGNAL, vm.uiState.value.connectionReason)
        assertEquals(0, vm.uiState.value.speedKmh)
        assertEquals(54, vm.uiState.value.maxSpeedKmh)
        assertNull(vm.uiState.value.accuracyMeters)

        // Reset max speed
        vm.resetMaxSpeed()
        assertEquals(0, vm.uiState.value.maxSpeedKmh)
    }
}
