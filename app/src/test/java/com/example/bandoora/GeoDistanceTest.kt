package com.example.bandoora

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GeoDistanceTest {

    @Test
    fun acceptsValidCoordinateBoundaries() {
        assertTrue(GeoPoint(-90.0, -180.0).isValid)
        assertTrue(GeoPoint(90.0, 180.0).isValid)
    }

    @Test
    fun rejectsLatitudeOutsideRange() {
        assertFalse(GeoPoint(-90.000001, 0.0).isValid)
        assertFalse(GeoPoint(90.000001, 0.0).isValid)
    }

    @Test
    fun rejectsLongitudeOutsideRange() {
        assertFalse(GeoPoint(0.0, -180.000001).isValid)
        assertFalse(GeoPoint(0.0, 180.000001).isValid)
    }

    @Test
    fun rejectsNanAndInfiniteValues() {
        assertFalse(GeoPoint(Double.NaN, 0.0).isValid)
        assertFalse(GeoPoint(0.0, Double.NaN).isValid)
        assertFalse(GeoPoint(Double.POSITIVE_INFINITY, 0.0).isValid)
        assertFalse(GeoPoint(0.0, Double.NEGATIVE_INFINITY).isValid)
    }

    @Test
    fun incompleteDestinationCoordinatePairIsUnavailable() {
        assertNull(Destination("X", "Y", "Z", "Gratis", latitude = -6.0).geoPoint)
        assertNull(Destination("X", "Y", "Z", "Gratis", longitude = 107.0).geoPoint)
        assertNull(Destination("X", "Y", "Z", "Gratis").geoPoint)
    }

    @Test
    fun identicalPointsHaveZeroDistance() {
        assertEquals(0.0, GeoDistance.distanceMeters(GeoPoint(-6.9, 107.6), GeoPoint(-6.9, 107.6))!!, 0.0)
    }

    @Test
    fun distinctPointsHavePositiveDistance() {
        assertTrue(GeoDistance.distanceMeters(GeoPoint(-6.9, 107.6), GeoPoint(-6.8, 107.7))!! > 0.0)
    }

    @Test
    fun distanceIsSymmetric() {
        val a = GeoPoint(-6.9, 107.6)
        val b = GeoPoint(-7.1, 107.4)
        assertEquals(GeoDistance.distanceMeters(a, b)!!, GeoDistance.distanceMeters(b, a)!!, 1e-8)
    }

    @Test
    fun oneLatitudeDegreeAtEquatorMatchesReferenceWithinTolerance() {
        val distance = GeoDistance.distanceMeters(GeoPoint(0.0, 0.0), GeoPoint(1.0, 0.0))!!
        assertEquals(111_195.0, distance, 100.0)
    }

    @Test
    fun handlesAntimeridianWithShortArc() {
        val distance = GeoDistance.distanceMeters(GeoPoint(0.0, 179.9), GeoPoint(0.0, -179.9))!!
        assertTrue(distance in 22_000.0..22_500.0)
    }

    @Test
    fun antipodalPointsRemainFiniteAndNonNegative() {
        val distance = GeoDistance.distanceMeters(GeoPoint(0.0, 0.0), GeoPoint(0.0, 180.0))!!
        assertTrue(distance.isFinite())
        assertTrue(distance > 20_000_000.0)
    }

    @Test
    fun invalidOrMissingPointDoesNotProduceDistance() {
        assertNull(GeoDistance.distanceMeters(null, GeoPoint(0.0, 0.0)))
        assertNull(GeoDistance.distanceMeters(GeoPoint(0.0, 0.0), null))
        assertNull(GeoDistance.distanceMeters(GeoPoint(91.0, 0.0), GeoPoint(0.0, 0.0)))
    }
}
