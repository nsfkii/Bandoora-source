package com.example.bandoora

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotNull
import org.junit.Test

class MapUserLocationPresentationTest {
    private val fixTime = 10_000_000_000L
    private val userPoint = GeoPoint(-6.9, 107.6)
    private val destination = Destination(
        nama = "Tujuan",
        wilayah = "Kota Bandung",
        kategori = "Alam",
        harga = "Gratis",
        latitude = -6.91,
        longitude = 107.6
    )

    private fun snapshot(
        precision: TemporaryUserLocation.PermissionPrecision =
            TemporaryUserLocation.PermissionPrecision.PRECISE,
        point: GeoPoint = userPoint,
        timestamp: Long = fixTime
    ) = TemporaryUserLocation(point, timestamp, permissionPrecision = precision)

    @Test
    fun markerSnapshotRequiresGrantedPermissionEnabledServicesAndValidPoint() {
        assertNotNull(MapUserLocationPresentation.eligibleSnapshot(snapshot(), true, true))
        assertNull(MapUserLocationPresentation.eligibleSnapshot(snapshot(), false, true))
        assertNull(MapUserLocationPresentation.eligibleSnapshot(snapshot(), true, false))
        assertNull(MapUserLocationPresentation.eligibleSnapshot(snapshot(point = GeoPoint(91.0, 0.0)), true, true))
    }

    @Test
    fun distancePresentationDistinguishesFreshAndStaleUsingMonotonicFixTime() {
        val fresh = MapUserLocationPresentation.distanceFor(
            snapshot(), destination, true, true, fixTime + 1_000_000_000L
        )
        val stale = MapUserLocationPresentation.distanceFor(
            snapshot(), destination, true, true,
            fixTime + LocationFreshness.MAX_FIX_AGE_NANOS + 1L
        )

        assertEquals(MapLocationFreshness.FRESH, fresh?.freshness)
        assertEquals(MapLocationFreshness.STALE, stale?.freshness)
        assertEquals(1_111.95, fresh?.meters ?: 0.0, 1.0)
    }

    @Test
    fun approximatePermissionAndRefreshFailureCanBePresentedWithoutClaimingFreshness() {
        val result = MapUserLocationPresentation.distanceFor(
            snapshot(TemporaryUserLocation.PermissionPrecision.APPROXIMATE),
            destination,
            permissionGranted = true,
            locationServicesEnabled = true,
            nowElapsedRealtimeNanos = fixTime + 1L,
            forceStale = true
        )

        assertEquals(true, result?.isApproximate)
        assertEquals(MapLocationFreshness.STALE, result?.freshness)
    }

    @Test
    fun unavailableAccessOrDestinationCoordinatesNeverProduceDistance() {
        assertNull(
            MapUserLocationPresentation.distanceFor(
                snapshot(), destination, false, true, fixTime
            )
        )
        assertNull(
            MapUserLocationPresentation.distanceFor(
                snapshot(), destination, true, false, fixTime
            )
        )
        assertNull(
            MapUserLocationPresentation.distanceFor(
                snapshot(), destination.copy(latitude = null), true, true, fixTime
            )
        )
    }
}
