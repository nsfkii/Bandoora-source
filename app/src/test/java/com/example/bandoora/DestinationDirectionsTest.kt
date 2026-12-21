package com.example.bandoora

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class DestinationDirectionsTest {
    @Test
    fun navigationUriUsesValidatedDestinationCoordinate() {
        assertEquals(
            "google.navigation:q=-6.900710,107.621496",
            DestinationDirections.navigationUri(GeoPoint(-6.90071, 107.621496))
        )
    }

    @Test
    fun fallbackUrlEncodesCoordinatePairAndUsesHttps() {
        assertEquals(
            "https://www.google.com/maps/dir/?api=1&destination=-6.900710%2C107.621496&travelmode=driving",
            DestinationDirections.fallbackDirectionsUrl(GeoPoint(-6.90071, 107.621496))
        )
    }

    @Test
    fun invalidOrMissingCoordinateCannotCreateDirections() {
        assertNull(DestinationDirections.navigationUri(null))
        assertNull(DestinationDirections.fallbackDirectionsUrl(GeoPoint(Double.NaN, 0.0)))
        assertNull(DestinationDirections.fallbackDirectionsUrl(GeoPoint(91.0, 0.0)))
    }

    @Test
    fun destinationResolutionRequiresPublishedCoordinateBackedEntry() {
        val sudirman = TestDestinationFixtures.canonical.first { it.nama == "Sudirman Street" }
        assertNull(DestinationDirections.findMappablePublicDestination(sudirman.id, TestDestinationFixtures.canonical))
        assertNull(DestinationDirections.findMappablePublicDestination("unknown", TestDestinationFixtures.canonical))
        assertSame(
            TestDestinationFixtures.canonical.first { it.nama == "Gedung Sate" },
            DestinationDirections.findMappablePublicDestination(" a22f4e93-2724-5b36-a261-6bd88bb1a002 ", TestDestinationFixtures.canonical)
        )
    }
}
