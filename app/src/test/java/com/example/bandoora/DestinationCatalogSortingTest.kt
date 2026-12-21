package com.example.bandoora

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DestinationCatalogSortingTest {
    private val origin = GeoPoint(-6.9, 107.6)

    @Test fun nearestSortUsesNumericDistanceAndReturnsAllEntries() {
        val input = listOf(place("Far", -6.92), place("Near", -6.901))
        val result = DestinationCatalogSorting.sort(input, DestinationSortMode.NEAREST, origin)
        assertEquals(listOf("Near", "Far"), result.map { it.destination.nama })
        assertEquals(2, result.size)
    }

    @Test fun destinationsWithoutCoordinatesStayAtBottomAndRemainAvailable() {
        val input = listOf(place("No coordinates"), place("Located", -6.901))
        val result = DestinationCatalogSorting.sort(input, DestinationSortMode.NEAREST, origin)
        assertEquals(listOf("Located", "No coordinates"), result.map { it.destination.nama })
        assertNull(result.last().distanceMeters)
    }

    @Test fun invalidCoordinatesStayAtBottomWithoutDistance() {
        val input = listOf(place("Invalid", 91.0), place("Located", -6.901))
        val result = DestinationCatalogSorting.sort(input, DestinationSortMode.NEAREST, origin)
        assertEquals("Invalid", result.last().destination.nama)
        assertNull(result.last().distanceMeters)
    }

    @Test fun unpublishedDestinationsAreExcluded() {
        val result = DestinationCatalogSorting.sort(
            listOf(place("Public", -6.901), place("Draft", -6.9, published = false)),
            DestinationSortMode.DEFAULT,
            origin
        )
        assertEquals(listOf("Public"), result.map { it.destination.nama })
    }

    @Test fun equalDistancesUseDeterministicNameOrdering() {
        val result = DestinationCatalogSorting.sort(
            listOf(place("Zulu", -6.901), place("alpha", -6.901)),
            DestinationSortMode.NEAREST,
            origin
        )
        assertEquals(listOf("alpha", "Zulu"), result.map { it.destination.nama })
    }

    @Test fun nameModeSortsAlphabetically() {
        val result = DestinationCatalogSorting.sort(
            listOf(place("Zulu"), place("alpha")), DestinationSortMode.NAME_ASC, null
        )
        assertEquals(listOf("alpha", "Zulu"), result.map { it.destination.nama })
    }

    @Test fun defaultModePreservesInputOrder() {
        val input = listOf(place("Zulu"), place("alpha"))
        assertEquals(input.map { it.nama }, DestinationCatalogSorting.sort(
            input, DestinationSortMode.DEFAULT, null
        ).map { it.destination.nama })
    }

    @Test fun nearestWithoutValidLocationPreservesInputOrderAndHasNoDistances() {
        val input = listOf(place("Zulu", -6.9), place("alpha", -6.901))
        val result = DestinationCatalogSorting.sort(input, DestinationSortMode.NEAREST, null)
        assertEquals(input.map { it.nama }, result.map { it.destination.nama })
        assertTrue(result.all { it.distanceMeters == null })
        assertTrue(DestinationCatalogSorting.sort(input, DestinationSortMode.NEAREST,
            GeoPoint(Double.NaN, 107.0)).all { it.distanceMeters == null })
    }

    @Test fun filteredInputIsNotExpandedBySorting() {
        val alreadyFiltered = listOf(place("Matching", -6.901))
        assertEquals(listOf("Matching"), DestinationCatalogSorting.sort(
            alreadyFiltered, DestinationSortMode.NAME_ASC, origin
        ).map { it.destination.nama })
    }

    @Test fun emptyInputRemainsEmpty() {
        assertTrue(DestinationCatalogSorting.sort(emptyList(), DestinationSortMode.NEAREST, origin).isEmpty())
    }

    private fun place(name: String, latitude: Double? = null, published: Boolean = true) =
        Destination(
            nama = name,
            wilayah = "Kota Bandung",
            kategori = "Alam",
            harga = "Gratis",
            statusPublikasi = published,
            latitude = latitude,
            longitude = latitude?.let { 107.6 }
        )
}
