package com.example.bandoora

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DestinationSearchTest {

    private val destination = Destination(
        nama = "Taman Hutan Raya Djuanda",
        wilayah = "Kota Bandung",
        kategori = "Alam",
        harga = "Berbayar"
    )

    @Test
    fun matchesDestinationName() {
        assertTrue(DestinationSearch.matchesQuery(destination, "Hutan Raya"))
    }

    @Test
    fun matchesRegion() {
        assertTrue(DestinationSearch.matchesQuery(destination, "Kota Bandung"))
    }

    @Test
    fun matchesCategory() {
        assertTrue(DestinationSearch.matchesQuery(destination, "Alam"))
    }

    @Test
    fun matchingIsCaseInsensitive() {
        assertTrue(DestinationSearch.matchesQuery(destination, "tAmAn HuTaN"))
    }

    @Test
    fun trimsAndCollapsesWhitespaceInQueryAndFields() {
        val spacedDestination = destination.copy(nama = "  Taman   Hutan Raya  ")

        assertTrue(
            DestinationSearch.matchesQuery(
                spacedDestination,
                "  TAMAN    HUTAN  "
            )
        )
    }

    @Test
    fun emptyQueryMatchesAnyDestination() {
        assertTrue(DestinationSearch.matchesQuery(destination, "   "))
    }

    @Test
    fun unrelatedQueryDoesNotMatch() {
        assertFalse(DestinationSearch.matchesQuery(destination, "pantai"))
    }

    @Test
    fun publicSearchFindsPublishedCatalogDestination() {
        assertEquals(
            listOf("Taman Hutan Raya Djuanda"),
            DestinationSearch.searchPublic("taman hutan", listOf(destination)).map { it.nama }
        )
    }

    @Test
    fun publicSearchEmptyQueryReturnsCurrentPublishedCatalog() {
        val publishedDestinations = listOf(destination)

        assertEquals(publishedDestinations, DestinationSearch.searchPublic("", publishedDestinations))
        assertTrue(DestinationSearch.searchPublic("", publishedDestinations).all { it.statusPublikasi })
    }

    @Test
    fun publicSearchWithoutMatchesReturnsEmptyList() {
        assertTrue(DestinationSearch.searchPublic("not-a-bandung-destination", listOf(destination)).isEmpty())
    }
}
