package com.example.bandoora

/** Ephemeral process-only location snapshot. It deliberately contains no Activity or Context. */
data class TemporaryUserLocation(
    val point: GeoPoint,
    val fixElapsedRealtimeNanos: Long,
    val areaName: String? = null,
    val permissionPrecision: PermissionPrecision
) {
    enum class PermissionPrecision { APPROXIMATE, PRECISE }

    fun isFresh(nowElapsedRealtimeNanos: Long): Boolean =
        point.isValid && LocationFreshness.isFresh(
            fixElapsedRealtimeNanos,
            nowElapsedRealtimeNanos
        )
}

object TemporaryUserLocationState {
    @Volatile
    private var current: TemporaryUserLocation? = null

    @Synchronized
    fun get(): TemporaryUserLocation? = current

    @Synchronized
    fun set(location: TemporaryUserLocation) {
        require(location.point.isValid)
        require(location.fixElapsedRealtimeNanos > 0L)
        current = location
    }

    @Synchronized
    fun updateAreaName(fixElapsedRealtimeNanos: Long, areaName: String?) {
        val existing = current ?: return
        if (existing.fixElapsedRealtimeNanos == fixElapsedRealtimeNanos) {
            current = existing.copy(areaName = areaName?.takeIf(String::isNotBlank))
        }
    }

    @Synchronized
    fun clear() {
        current = null
    }
}
