package com.example.bandoora

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NearbyDestinationsTest {

    private val origin = GeoPoint(-6.9, 107.6)

    @Test
    fun sortsEligibleDestinationsByNumericDistance() {
        val results = NearbyDestinations.recommend(
            origin,
            listOf(destination("Far", -6.92, 107.6), destination("Near", -6.901, 107.6))
        )

        assertEquals(listOf("Near", "Far"), results.map { it.destination.nama })
        assertTrue(results.first().distanceMeters < results.last().distanceMeters)
    }

    @Test
    fun capsResultsAtFiveAndDoesNotDuplicateNames() {
        val candidates = (1..7).map { destination("Place $it", -6.9 - it * 0.001, 107.6) } +
            destination("Place 1", -6.901, 107.6)

        val results = NearbyDestinations.recommend(origin, candidates)

        assertEquals(5, results.size)
        assertEquals(5, results.map { it.destination.nama }.distinct().size)
    }

    @Test
    fun returnsAllAvailableResultsWhenFewerThanFive() {
        val results = NearbyDestinations.recommend(
            origin,
            listOf(destination("A", -6.901, 107.6), destination("B", -6.902, 107.6))
        )

        assertEquals(2, results.size)
    }

    @Test
    fun excludesMissingPartialAndInvalidCoordinates() {
        val results = NearbyDestinations.recommend(
            origin,
            listOf(
                destination("Valid", -6.901, 107.6),
                Destination("Missing", "Kota Bandung", "Alam", "Gratis"),
                Destination("Partial", "Kota Bandung", "Alam", "Gratis", latitude = -6.9),
                destination("Invalid", 91.0, 107.6)
            )
        )

        assertEquals(listOf("Valid"), results.map { it.destination.nama })
    }

    @Test
    fun excludesUnpublishedDestinations() {
        val hidden = destination("Hidden", -6.901, 107.6).copy(statusPublikasi = false)
        val results = NearbyDestinations.recommend(origin, listOf(hidden))

        assertTrue(results.isEmpty())
    }

    @Test
    fun invalidOrUnavailableUserLocationReturnsNoResults() {
        val candidates = listOf(destination("Valid", -6.901, 107.6))

        assertTrue(NearbyDestinations.recommend(null, candidates).isEmpty())
        assertTrue(NearbyDestinations.recommend(GeoPoint(Double.NaN, 107.6), candidates).isEmpty())
    }

    @Test
    fun noEligibleDestinationsReturnsNoResults() {
        val candidates = listOf(
            Destination("No coordinates", "Bandung", "Alam", "Gratis"),
            destination("Not public", -6.901, 107.6).copy(statusPublikasi = false)
        )

        assertTrue(NearbyDestinations.recommend(origin, candidates).isEmpty())
    }

    @Test
    fun distanceTiesUseDeterministicNameOrdering() {
        val candidates = listOf(
            destination("Zulu", -6.901, 107.6),
            destination("alpha", -6.901, 107.6),
            destination("Beta", -6.901, 107.6)
        )

        val first = NearbyDestinations.recommend(origin, candidates)
        val second = NearbyDestinations.recommend(origin, candidates.reversed())

        assertEquals(first.map { it.destination.nama }, second.map { it.destination.nama })
        assertEquals(listOf("alpha", "Beta", "Zulu"), first.map { it.destination.nama })
    }

    @Test
    fun includesDestinationsAcrossRegions() {
        val outsideUserRegion = destination("Different region", -6.901, 107.6)
            .copy(wilayah = "Kabupaten Bandung Barat")

        assertEquals(
            listOf("Different region"),
            NearbyDestinations.recommend(origin, listOf(outsideUserRegion))
                .map { it.destination.nama }
        )
    }

    @Test
    fun formatsMetersAndKilometersUsingIndonesianDecimalSeparator() {
        assertEquals("250 m", NearbyDistanceFormatter.format(250.0))
        assertEquals("1 km", NearbyDistanceFormatter.format(1_000.0))
        assertEquals("1,6 km", NearbyDistanceFormatter.format(1_550.0))
    }

    private fun destination(name: String, latitude: Double, longitude: Double) =
        Destination(
            nama = name,
            wilayah = "Kota Bandung",
            kategori = "Alam",
            harga = "Gratis",
            latitude = latitude,
            longitude = longitude
        )
}
