package com.example.bandoora

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TemporaryUserLocationStateTest {
    @Test fun storesValidPointOnlyInProcessState() {
        TemporaryUserLocationState.clear()
        val snapshot = location()
        TemporaryUserLocationState.set(snapshot)
        assertEquals(snapshot, TemporaryUserLocationState.get())
        TemporaryUserLocationState.clear()
    }

    @Test fun areaNameUpdateAppliesOnlyToMatchingFix() {
        TemporaryUserLocationState.clear()
        TemporaryUserLocationState.set(location())
        TemporaryUserLocationState.updateAreaName(10L, "Kota Bandung")
        assertEquals("Kota Bandung", TemporaryUserLocationState.get()?.areaName)
        TemporaryUserLocationState.updateAreaName(11L, "Other")
        assertEquals("Kota Bandung", TemporaryUserLocationState.get()?.areaName)
        TemporaryUserLocationState.clear()
    }

    @Test fun validatesFreshnessWithoutMutatingOrPersistingCoordinates() {
        val snapshot = location()
        assertTrue(snapshot.isFresh(100L))
        assertFalse(snapshot.isFresh(LocationFreshness.MAX_FIX_AGE_NANOS + 11L))
        assertEquals(GeoPoint(-6.9, 107.6), snapshot.point)
    }

    @Test fun clearRemovesCurrentProcessSnapshot() {
        TemporaryUserLocationState.set(location())
        TemporaryUserLocationState.clear()
        assertNull(TemporaryUserLocationState.get())
    }

    private fun location() = TemporaryUserLocation(
        point = GeoPoint(-6.9, 107.6),
        fixElapsedRealtimeNanos = 10L,
        permissionPrecision = TemporaryUserLocation.PermissionPrecision.APPROXIMATE
    )
}
