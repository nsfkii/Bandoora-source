package com.example.bandoora

enum class MapLocationFreshness { FRESH, STALE }

data class MapDestinationDistance(
    val meters: Double,
    val freshness: MapLocationFreshness,
    val isApproximate: Boolean
)

/** Pure checks used by the map; callers supply live permission/service state and monotonic time. */
object MapUserLocationPresentation {
    fun eligibleSnapshot(
        snapshot: TemporaryUserLocation?,
        permissionGranted: Boolean,
        locationServicesEnabled: Boolean
    ): TemporaryUserLocation? = snapshot?.takeIf {
        permissionGranted && locationServicesEnabled && it.point.isValid
    }

    fun distanceFor(
        snapshot: TemporaryUserLocation?,
        destination: Destination,
        permissionGranted: Boolean,
        locationServicesEnabled: Boolean,
        nowElapsedRealtimeNanos: Long,
        forceStale: Boolean = false
    ): MapDestinationDistance? {
        val eligible = eligibleSnapshot(snapshot, permissionGranted, locationServicesEnabled)
            ?: return null
        val distance = GeoDistance.distanceMeters(eligible.point, destination.geoPoint)
            ?: return null
        val freshness = if (!forceStale && eligible.isFresh(nowElapsedRealtimeNanos)) {
            MapLocationFreshness.FRESH
        } else {
            MapLocationFreshness.STALE
        }
        return MapDestinationDistance(
            meters = distance,
            freshness = freshness,
            isApproximate = eligible.permissionPrecision ==
                TemporaryUserLocation.PermissionPrecision.APPROXIMATE
        )
    }
}
