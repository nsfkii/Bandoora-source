package com.example.bandoora

/** Filters map-only destination markers without mutating catalog state or repository order. */
data class DestinationMapFilters(
    val query: String = "",
    val wilayah: String? = null,
    val kategori: String? = null,
    val harga: String? = null
) {
    fun reset(): DestinationMapFilters = DestinationMapFilters()
}

object DestinationMapFiltering {
    val regions: List<String> get() = DestinationRepository.regions.map { it.name }
    val categories: List<String> get() = DestinationRepository.categories.map { it.name }
    val prices = listOf("Gratis", "Berbayar")

    fun markers(
        destinations: Iterable<Destination>,
        filters: DestinationMapFilters
    ): List<Destination> = destinations.filter { destination ->
        destination.statusPublikasi &&
            destination.geoPoint != null &&
            DestinationSearch.matchesQuery(destination, filters.query) &&
            (filters.wilayah == null || destination.wilayah == filters.wilayah) &&
            (filters.kategori == null || destination.kategori == filters.kategori) &&
            (filters.harga == null || destination.harga == filters.harga)
    }

    fun validatedFilters(
        query: String?,
        wilayah: String?,
        kategori: String?,
        harga: String?,
        availableRegions: List<String> = regions,
        availableCategories: List<String> = categories
    ): DestinationMapFilters = DestinationMapFilters(
        query = query.orEmpty(),
        wilayah = wilayah?.takeIf { it in availableRegions },
        kategori = kategori?.takeIf { it in availableCategories },
        harga = harga?.takeIf { it in prices }
    )
}
