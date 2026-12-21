package com.example.bandoora

import org.maplibre.android.geometry.LatLng

/** Public basemap configuration. Camera center is a Bandung Raya view, never a user location. */
object MapConfiguration {
    const val STYLE_URL = "https://tiles.openfreemap.org/styles/liberty"
    const val INITIAL_ZOOM = 9.0
    const val SINGLE_MARKER_ZOOM = 12.0
    const val USER_LOCATION_ZOOM = 14.0
    const val STYLE_LOAD_TIMEOUT_MS = 25_000L

    val INITIAL_CAMERA_CENTER = LatLng(-6.9147, 107.6098)
}
