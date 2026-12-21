package com.example.bandoora

import java.text.NumberFormat
import java.util.Locale
import kotlin.math.roundToInt

data class NearbyDestination(
    val destination: Destination,
    val distanceMeters: Double
)

/** Public, coordinate-valid destinations ordered by straight-line distance. */
object NearbyDestinations {

    fun recommend(
        userLocation: GeoPoint?,
        destinations: Iterable<Destination>,
        limit: Int = DEFAULT_LIMIT
    ): List<NearbyDestination> {
        if (userLocation == null || !userLocation.isValid || limit <= 0) return emptyList()

        return destinations.asSequence()
            .filter { it.statusPublikasi }
            .distinctBy { if (it.id.isNotBlank()) it.id else it.nama }
            .mapNotNull { destination ->
                val destinationPoint = destination.geoPoint ?: return@mapNotNull null
                val distance = GeoDistance.distanceMeters(userLocation, destinationPoint)
                    ?: return@mapNotNull null
                NearbyDestination(destination, distance)
            }
            .sortedWith(
                compareBy<NearbyDestination> { it.distanceMeters }
                    .thenBy { it.destination.nama.lowercase(Locale.ROOT) }
                    .thenBy { it.destination.id }
            )
            .take(limit)
            .toList()
    }

    const val DEFAULT_LIMIT = 5
}

/** Indonesian display format for an already-calculated straight-line distance. */
object NearbyDistanceFormatter {

    fun format(distanceMeters: Double): String {
        require(distanceMeters.isFinite() && distanceMeters >= 0.0) {
            "Distance must be finite and non-negative"
        }
        if (distanceMeters < 1_000.0) return "${distanceMeters.roundToInt()} m"

        val format = NumberFormat.getNumberInstance(Locale.forLanguageTag("id-ID")).apply {
            maximumFractionDigits = 1
            minimumFractionDigits = 0
        }
        return "${format.format(distanceMeters / 1_000.0)} km"
    }
}
