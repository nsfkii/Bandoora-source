package com.example.bandoora

import java.util.Locale

enum class DestinationSortMode { DEFAULT, NAME_ASC, NEAREST }

data class DestinationDistance(
    val destination: Destination,
    val distanceMeters: Double?
)

/** Pure public-catalog sorting. The caller supplies the already searched/filtered entries. */
object DestinationCatalogSorting {
    fun sort(
        destinations: Iterable<Destination>,
        mode: DestinationSortMode,
        userLocation: GeoPoint?
    ): List<DestinationDistance> {
        val entries = destinations.asSequence()
            .filter { it.statusPublikasi }
            .map { destination ->
                DestinationDistance(
                    destination,
                    GeoDistance.distanceMeters(userLocation, destination.geoPoint)
                )
            }
            .toList()

        return when (mode) {
            DestinationSortMode.DEFAULT -> entries
            DestinationSortMode.NAME_ASC -> entries.sortedWith(nameComparator())
            DestinationSortMode.NEAREST -> {
                if (userLocation == null || !userLocation.isValid) entries
                else entries.sortedWith(
                    compareBy<DestinationDistance> { it.distanceMeters == null }
                        .thenBy { it.distanceMeters ?: Double.POSITIVE_INFINITY }
                        .thenBy { it.destination.nama.lowercase(Locale.ROOT) }
                        .thenBy { it.destination.nama }
                        .thenBy { it.destination.id }
                )
            }
        }
    }

    private fun nameComparator(): Comparator<DestinationDistance> =
        compareBy<DestinationDistance> { it.destination.nama.lowercase(Locale.ROOT) }
            .thenBy { it.destination.nama }
            .thenBy { it.destination.id }
}
