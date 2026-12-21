package com.example.bandoora

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DestinationMapFilteringTest {
    private val valid = Destination(
        nama = "Taman Uji",
        wilayah = "Kota Bandung",
        kategori = "Alam",
        harga = "Gratis",
        latitude = -6.9,
        longitude = 107.6
    )

    @Test
    fun onlyPublishedDestinationsWithValidCoordinatePairsBecomeMarkers() {
        val unpublished = valid.copy(nama = "Draft", statusPublikasi = false, publicationStatus = "DRAFT")
        val noPoint = valid.copy(nama = "No point", latitude = null, longitude = null)
        val incomplete = valid.copy(nama = "Incomplete", latitude = -6.8, longitude = null)
        val invalid = valid.copy(nama = "Invalid", latitude = 91.0)
        val invalidLongitude = valid.copy(nama = "Invalid longitude", longitude = -181.0)
        val nonFinite = valid.copy(nama = "Non finite", longitude = Double.NaN)

        assertEquals(
            listOf("Taman Uji"),
            DestinationMapFiltering.markers(
                listOf(valid, unpublished, noPoint, incomplete, invalid, invalidLongitude, nonFinite),
                DestinationMapFilters()
            ).map { it.nama }
        )
    }

    @Test
    fun regionCategoryPriceAndQueryFiltersCombineWithAndLogic() {
        val matching = valid.copy(nama = "Taman Alam", harga = "Berbayar")
        val wrongRegion = matching.copy(nama = "Wilayah lain", wilayah = "Kota Cimahi")
        val wrongCategory = matching.copy(nama = "Kategori lain", kategori = "Rekreasi")
        val wrongPrice = matching.copy(nama = "Gratis", harga = "Gratis")
        val wrongQuery = matching.copy(nama = "Nama lain")
        val filters = DestinationMapFilters(
            query = "taman alam",
            wilayah = "Kota Bandung",
            kategori = "Alam",
            harga = "Berbayar"
        )

        assertEquals(
            listOf("Taman Alam"),
            DestinationMapFiltering.markers(
                listOf(matching, wrongRegion, wrongCategory, wrongPrice, wrongQuery), filters
            ).map { it.nama }
        )
    }

    @Test
    fun queryUsesSharedCatalogMatchingAndCanMatchRegionOrCategory() {
        assertEquals(
            listOf("Taman Uji"),
            DestinationMapFiltering.markers(listOf(valid), DestinationMapFilters(query = "  kota   bandung ")).map { it.nama }
        )
        assertTrue(DestinationMapFiltering.markers(listOf(valid), DestinationMapFilters(query = "museum")).isEmpty())
    }

    @Test
    fun sudirmanStreetRemainsCatalogDataButIsNotMapEligibleWithoutCoordinates() {
        val sudirman = TestDestinationFixtures.canonical.single { it.nama == "Sudirman Street" }
        assertTrue(sudirman.statusPublikasi)
        assertTrue(sudirman.geoPoint == null)
        assertFalse(DestinationMapFiltering.markers(listOf(sudirman), DestinationMapFilters()).contains(sudirman))
        assertTrue(TestDestinationFixtures.canonical.contains(sudirman))
    }

    @Test
    fun canonicalTestSnapshotHasElevenPublicMarkersAndTwelveCatalogEntries() {
        assertEquals(12, TestDestinationFixtures.canonical.size)
        assertEquals(
            12,
            TestDestinationFixtures.canonical.count { it.statusPublikasi }
        )
        assertEquals(
            11,
            DestinationMapFiltering.markers(
                TestDestinationFixtures.canonical,
                DestinationMapFilters()
            ).size
        )
    }

    @Test
    fun filtersRejectUnknownValuesAndResetToAll() {
        val validated = DestinationMapFiltering.validatedFilters(
            "search", "Wilayah palsu", "Kategori palsu", "Harga palsu",
            availableRegions = listOf("Kota Bandung", "Kota Cimahi"),
            availableCategories = listOf("Alam", "Rekreasi")
        )
        assertEquals(DestinationMapFilters(query = "search"), validated)
        assertEquals(DestinationMapFilters(), validated.reset())
        assertEquals(
            listOf("Taman Uji"),
            DestinationMapFiltering.markers(listOf(valid), validated.reset()).map { it.nama }
        )
    }
}
