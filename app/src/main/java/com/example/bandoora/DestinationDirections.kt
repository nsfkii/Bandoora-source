package com.example.bandoora

import java.net.URLEncoder
import java.util.Locale

/** Pure URL helpers for handing a destination to an external navigation app. */
object DestinationDirections {
    private const val GOOGLE_NAVIGATION_SCHEME = "google.navigation:q="

    fun navigationUri(point: GeoPoint?): String? = point?.takeIf { it.isValid }?.let {
        "$GOOGLE_NAVIGATION_SCHEME${coordinatePair(it)}"
    }

    fun fallbackDirectionsUrl(point: GeoPoint?): String? = point?.takeIf { it.isValid }?.let {
        val encodedDestination = URLEncoder.encode(coordinatePair(it), Charsets.UTF_8.name())
        "https://www.google.com/maps/dir/?api=1&destination=$encodedDestination&travelmode=driving"
    }

    fun findMappablePublicDestination(
        destinationId: String?,
        destinations: Iterable<Destination>
    ): Destination? {
        val requestedId = destinationId?.trim()?.takeIf(String::isNotEmpty) ?: return null
        return destinations.firstOrNull {
            it.statusPublikasi && it.id == requestedId && it.geoPoint != null
        }
    }

    private fun coordinatePair(point: GeoPoint): String = String.format(
        Locale.US,
        "%.6f,%.6f",
        point.latitude,
        point.longitude
    )
}
