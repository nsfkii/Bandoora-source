package com.example.bandoora

/** A latitude/longitude pair in decimal degrees. */
data class GeoPoint(
    val latitude: Double,
    val longitude: Double
) {
    val isValid: Boolean
        get() = latitude.isFinite() && longitude.isFinite() &&
            latitude in -90.0..90.0 && longitude in -180.0..180.0
}

/** Pure Kotlin straight-line distance calculations; no Android or network dependencies. */
object GeoDistance {

    private const val EARTH_RADIUS_METERS = 6_371_000.0

    /** Returns the Haversine distance in meters, or null when either coordinate is invalid. */
    fun distanceMeters(from: GeoPoint?, to: GeoPoint?): Double? {
        if (from == null || to == null || !from.isValid || !to.isValid) return null

        val latitudeDelta = Math.toRadians(to.latitude - from.latitude)
        val longitudeDelta = Math.toRadians(to.longitude - from.longitude)
        val fromLatitude = Math.toRadians(from.latitude)
        val toLatitude = Math.toRadians(to.latitude)

        val rawA = sinSquared(latitudeDelta / 2.0) +
            kotlin.math.cos(fromLatitude) * kotlin.math.cos(toLatitude) *
            sinSquared(longitudeDelta / 2.0)
        // Clamp rounding drift into the mathematical Haversine domain [0, 1].
        val a = rawA.coerceIn(0.0, 1.0)
        val centralAngle = 2.0 * kotlin.math.atan2(kotlin.math.sqrt(a), kotlin.math.sqrt(1.0 - a))
        val distance = EARTH_RADIUS_METERS * centralAngle

        return distance.takeIf { it.isFinite() && it >= 0.0 }
    }

    private fun sinSquared(value: Double): Double {
        val sine = kotlin.math.sin(value)
        return sine * sine
    }
}

/** A destination is mappable only when both stored values form a valid WGS84 coordinate pair. */
val Destination.geoPoint: GeoPoint?
    get() = if (latitude == null || longitude == null) null else {
        GeoPoint(latitude, longitude).takeIf { it.isValid }
    }
