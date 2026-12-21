package com.example.bandoora

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.PointF
import android.location.LocationManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.View
import android.widget.ProgressBar
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.text.HtmlCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.PropertyFactory.circleColor
import org.maplibre.android.style.layers.PropertyFactory.circleRadius
import org.maplibre.android.style.layers.PropertyFactory.circleStrokeColor
import org.maplibre.android.style.layers.PropertyFactory.circleStrokeWidth
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.Point
import kotlin.math.max

class MapActivity : AppCompatActivity() {
    companion object {
        const val EXTRA_QUERY = "extra_map_query"
        const val EXTRA_REGION = "extra_map_region"
        const val EXTRA_CATEGORY = "extra_map_category"
        const val EXTRA_PRICE = "extra_map_price"
        const val EXTRA_FOCUS_DESTINATION = "extra_map_focus_destination"

        private const val STATE_QUERY = "state_map_query"
        private const val STATE_REGION = "state_map_region"
        private const val STATE_CATEGORY = "state_map_category"
        private const val STATE_PRICE = "state_map_price"
        private const val STATE_SELECTED_DESTINATION = "state_map_selected_destination"
        private const val STATE_PERMISSION_REQUESTED = "state_map_permission_requested"
        private const val STATE_PERMISSION_RETRY = "state_map_permission_retry"
        private const val STATE_PERMISSION_IN_PROGRESS = "state_map_permission_in_progress"
        private const val STATE_CAMERA_OMITTED_FOR_LOCATION = "state_camera_omitted_for_user_location"
        private const val SOURCE_MARKERS = "bandoora-destination-markers"
        private const val SOURCE_SELECTED = "bandoora-selected-destination"
        private const val SOURCE_USER_LOCATION = "bandoora-user-location"
        private const val LAYER_MARKERS = "bandoora-destination-marker-layer"
        private const val LAYER_SELECTED = "bandoora-selected-marker-layer"
        private const val LAYER_USER_LOCATION = "bandoora-user-location-layer"
        private const val PROPERTY_ID = "destination_id"
        private const val PROPERTY_USER_LABEL = "user_location_label"
        private const val PROPERTY_USER_FRESHNESS = "user_location_freshness"
        private const val PROPERTY_USER_PRECISION = "user_location_precision"
        private const val CAMERA_USER_LOCATION_SAVE_GUARD_METERS = 30.0
    }

    private lateinit var mapView: MapView
    private lateinit var loadingPanel: View
    private lateinit var errorPanel: View
    private lateinit var tileStatus: View
    private lateinit var attribution: TextView
    private lateinit var markerCount: TextView
    private lateinit var emptyState: TextView
    private lateinit var infoCard: View
    private lateinit var regionButton: TextView
    private lateinit var categoryButton: TextView
    private lateinit var inheritedContext: TextView
    private lateinit var resetButton: TextView
    private lateinit var userLocationButton: TextView
    private lateinit var userLocationStatus: TextView
    private lateinit var userLocationProgress: ProgressBar
    private lateinit var destinationDistance: TextView
    private lateinit var destinationDataStatus: TextView
    private var mapLibreMap: MapLibreMap? = null
    private var filters = DestinationMapFilters()
    private var selectedDestinationId: String? = null
    private var focusDestinationPending = false
    private var displayedMarkers: List<Destination> = emptyList()
    private val handler = Handler(Looper.getMainLooper())
    private var destroyed = false
    private var styleLoaded = false
    private var fullyRendered = false
    private var fitCameraPending = true
    private var loadGeneration = 0
    private var loadTimeout: Runnable? = null
    private var detailLaunchInProgress = false
    private var lastOverlapNames: List<String> = emptyList()
    private var lastOverlapIndex = 0
    private var lastTapX = Float.NaN
    private var lastTapY = Float.NaN
    private var lastTapAt = 0L
    private var userLocationUiState = UserLocationUiState.NOT_ENABLED
    private var hasRequestedLocationPermission = false
    private var permissionRequestWasRetry = false
    private var permissionRequestInProgress = false
    private var locationRequestGeneration = 0
    private var locationRequest: UserLocationProvider.RequestHandle? = null
    private val locationProvider by lazy { UserLocationProvider(applicationContext) }
    private val locationFreshnessHandler = Handler(Looper.getMainLooper())
    private var locationFreshnessRunnable: Runnable? = null
    private var centerAfterLocationRequest = false
    private var pendingUserCenterFix: Long? = null
    private var lastUserCenteredPoint: GeoPoint? = null

    private enum class UserLocationUiState {
        NOT_ENABLED, READY, LOADING, AVAILABLE, STALE, DENIED, PERMISSION_SETTINGS,
        SERVICES_DISABLED, UNAVAILABLE
    }

    private val mapClickListener = MapLibreMap.OnMapClickListener { latLng ->
        handleMapTap(latLng)
    }

    private val locationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        permissionRequestInProgress = false
        val granted = result[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            result[Manifest.permission.ACCESS_COARSE_LOCATION] == true
        if (granted) {
            if (isLocationEnabled()) requestUserLocation(centerAfterSuccess = true)
            else {
                clearSharedLocationForAccessLoss()
                userLocationUiState = UserLocationUiState.SERVICES_DISABLED
                renderUserLocationState()
            }
        } else {
            clearSharedLocationForAccessLoss()
            val canAskAgain = shouldShowRequestPermissionRationale(Manifest.permission.ACCESS_FINE_LOCATION) ||
                shouldShowRequestPermissionRationale(Manifest.permission.ACCESS_COARSE_LOCATION)
            userLocationUiState = if (!canAskAgain && permissionRequestWasRetry) {
                UserLocationUiState.PERMISSION_SETTINGS
            } else {
                UserLocationUiState.DENIED
            }
            renderUserLocationState()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ResponsiveUi.configurePageTransitions(this)
        MapLibre.getInstance(applicationContext)
        ResponsiveUi.setupSystemBars(this)
        setContentView(R.layout.activity_map)

        filters = if (savedInstanceState != null) {
            DestinationMapFiltering.validatedFilters(
                savedInstanceState.getString(STATE_QUERY),
                savedInstanceState.getString(STATE_REGION),
                savedInstanceState.getString(STATE_CATEGORY),
                savedInstanceState.getString(STATE_PRICE)
            )
        } else {
            DestinationMapFiltering.validatedFilters(
                intent.getStringExtra(EXTRA_QUERY),
                intent.getStringExtra(EXTRA_REGION),
                intent.getStringExtra(EXTRA_CATEGORY),
                intent.getStringExtra(EXTRA_PRICE)
            )
        }
        selectedDestinationId = savedInstanceState?.getString(STATE_SELECTED_DESTINATION)
            ?: DestinationDirections.findMappablePublicDestination(
                intent.getStringExtra(EXTRA_FOCUS_DESTINATION),
                DestinationRepository.destinations
            )?.id
        focusDestinationPending = savedInstanceState == null && selectedDestinationId != null
        hasRequestedLocationPermission = savedInstanceState?.getBoolean(STATE_PERMISSION_REQUESTED) ?: false
        permissionRequestWasRetry = savedInstanceState?.getBoolean(STATE_PERMISSION_RETRY) ?: false
        permissionRequestInProgress = savedInstanceState?.getBoolean(STATE_PERMISSION_IN_PROGRESS) ?: false
        val cameraOmittedForLocation = savedInstanceState?.getBoolean(STATE_CAMERA_OMITTED_FOR_LOCATION) == true
        fitCameraPending = savedInstanceState == null || cameraOmittedForLocation

        mapView = findViewById(R.id.mapView)
        loadingPanel = findViewById(R.id.mapLoadingPanel)
        errorPanel = findViewById(R.id.mapErrorPanel)
        tileStatus = findViewById(R.id.mapTileStatus)
        attribution = findViewById(R.id.mapAttribution)
        markerCount = findViewById(R.id.tvMapMarkerCount)
        emptyState = findViewById(R.id.tvMapEmpty)
        infoCard = findViewById(R.id.mapInfoCard)
        regionButton = findViewById(R.id.btnMapRegion)
        categoryButton = findViewById(R.id.btnMapCategory)
        inheritedContext = findViewById(R.id.tvMapInheritedFilters)
        resetButton = findViewById(R.id.btnMapResetFilters)
        userLocationButton = findViewById(R.id.btnMapMyLocation)
        userLocationStatus = findViewById(R.id.tvMapUserLocationStatus)
        userLocationProgress = findViewById(R.id.mapLocationProgress)
        destinationDistance = findViewById(R.id.tvMapDestinationDistance)
        destinationDataStatus = findViewById(R.id.tvMapDataStatus)
        bindDestinationRetry(
            destinationDataStatus,
            findViewById(R.id.pbMapDataRetry),
            findViewById(R.id.mapDataStatusContainer)
        )

        findViewById<View>(R.id.btnMapBack).setOnClickListener {
            finish()
            ResponsiveUi.applyPageTransition(this, isClosing = true)
        }
        findViewById<View>(R.id.btnMapRetry).setOnClickListener { loadStyle() }
        findViewById<View>(R.id.btnMapCloseCard).setOnClickListener { clearSelection() }
        regionButton.setOnClickListener { showRegionPicker() }
        categoryButton.setOnClickListener { showCategoryPicker() }
        resetButton.setOnClickListener {
            filters = filters.reset()
            selectedDestinationId = null
            fitCameraPending = true
            renderFilterState()
            updateMarkersAndSelection()
        }
        findViewById<View>(R.id.btnMapDestinationDetail).setOnClickListener { openSelectedDetail() }
        userLocationButton.setOnClickListener { onUserLocationAction() }

        attribution.text = HtmlCompat.fromHtml(
            getString(R.string.map_attribution), HtmlCompat.FROM_HTML_MODE_LEGACY
        )
        attribution.movementMethod = android.text.method.LinkMovementMethod.getInstance()
        renderFilterState()
        syncUserLocationState()

        val toolbar = findViewById<View>(R.id.mapToolbar)
        val attributionBaseBottom = attribution.paddingBottom
        val infoCardBaseBottomMargin = (infoCard.layoutParams as android.view.ViewGroup.MarginLayoutParams).bottomMargin
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.mapRoot)) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            toolbar.setPadding(
                toolbar.paddingLeft,
                bars.top,
                toolbar.paddingRight,
                toolbar.paddingBottom
            )
            attribution.setPadding(
                attribution.paddingLeft,
                attribution.paddingTop,
                attribution.paddingRight,
                attributionBaseBottom + bars.bottom
            )
            (infoCard.layoutParams as android.view.ViewGroup.MarginLayoutParams).also { params ->
                params.bottomMargin = infoCardBaseBottomMargin + bars.bottom
                infoCard.layoutParams = params
            }
            insets
        }
        ViewCompat.requestApplyInsets(findViewById(R.id.mapRoot))

        mapView.onCreate(if (cameraOmittedForLocation) null else savedInstanceState)
        observeDestinationData { state ->
            destinationDataStatus.renderDestinationDataState(state)
            updateMarkersAndSelection()
            markerCount.text = resources.getQuantityString(
                R.plurals.map_marker_count, displayedMarkers.size, displayedMarkers.size
            ) + DestinationDataPresentation.compactDisclosure(state)
        }
        mapView.addOnDidFailLoadingMapListener {
            if (!destroyed && !fullyRendered) showError()
        }
        mapView.addOnDidFinishRenderingMapListener { fully ->
            if (!destroyed && fully && styleLoaded) {
                fullyRendered = true
                loadTimeout?.let(handler::removeCallbacks)
                loadTimeout = null
                showReady()
            }
        }
        val requestGeneration = ++loadGeneration
        scheduleLoadTimeout(requestGeneration)
        mapView.getMapAsync { map ->
            if (destroyed || requestGeneration != loadGeneration) return@getMapAsync
            mapLibreMap = map
            map.uiSettings.isScrollGesturesEnabled = true
            map.uiSettings.isZoomGesturesEnabled = true
            map.uiSettings.isRotateGesturesEnabled = true
            map.uiSettings.isTiltGesturesEnabled = true
            map.addOnMapClickListener(mapClickListener)
            if (savedInstanceState == null || cameraOmittedForLocation) {
                map.cameraPosition = CameraPosition.Builder()
                    .target(MapConfiguration.INITIAL_CAMERA_CENTER)
                    .zoom(MapConfiguration.INITIAL_ZOOM)
                    .build()
            }
            loadStyle(map)
        }
    }

    private fun renderFilterState() {
        regionButton.text = getString(
            R.string.map_filter_region_value,
            filters.wilayah ?: getString(R.string.map_filter_all)
        )
        categoryButton.text = getString(
            R.string.map_filter_category_value,
            filters.kategori ?: getString(R.string.map_filter_all)
        )
        val contextParts = mutableListOf<String>()
        filters.query.takeIf { it.isNotBlank() }?.let {
            contextParts += getString(R.string.map_inherited_query, it)
        }
        filters.harga?.let { contextParts += getString(R.string.map_inherited_price, it) }
        inheritedContext.text = if (contextParts.isEmpty()) {
            getString(R.string.map_filter_all_context)
        } else {
            contextParts.joinToString(" • ")
        }
    }

    private fun onUserLocationAction() {
        if (userLocationUiState == UserLocationUiState.LOADING) return
        when (userLocationUiState) {
            UserLocationUiState.PERMISSION_SETTINGS -> openLocationSettings(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))
            )
            UserLocationUiState.SERVICES_DISABLED -> openLocationSettings(
                Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
            )
            else -> {
                if (!hasLocationPermission()) {
                    permissionRequestWasRetry = hasRequestedLocationPermission
                    hasRequestedLocationPermission = true
                    permissionRequestInProgress = true
                    locationPermissionLauncher.launch(arrayOf(
                        Manifest.permission.ACCESS_COARSE_LOCATION,
                        Manifest.permission.ACCESS_FINE_LOCATION
                    ))
                    userLocationUiState = UserLocationUiState.LOADING
                    renderUserLocationState()
                    return
                }
                if (!isLocationEnabled()) {
                    clearSharedLocationForAccessLoss()
                    userLocationUiState = UserLocationUiState.SERVICES_DISABLED
                    renderUserLocationState()
                    return
                }
                val snapshot = currentEligibleSnapshot()
                if (snapshot != null && userLocationUiState == UserLocationUiState.AVAILABLE &&
                    isLocationFresh(snapshot)
                ) {
                    centerOnUser(snapshot)
                } else {
                    requestUserLocation(centerAfterSuccess = true)
                }
            }
        }
    }

    private fun requestUserLocation(centerAfterSuccess: Boolean) {
        if (destroyed || isFinishing) return
        if (!hasLocationPermission()) {
            clearSharedLocationForAccessLoss()
            userLocationUiState = UserLocationUiState.DENIED
            renderUserLocationState()
            return
        }
        if (!isLocationEnabled()) {
            clearSharedLocationForAccessLoss()
            userLocationUiState = UserLocationUiState.SERVICES_DISABLED
            renderUserLocationState()
            return
        }

        locationRequestGeneration++
        val requestId = locationRequestGeneration
        locationRequest?.cancel()
        centerAfterLocationRequest = centerAfterSuccess
        userLocationUiState = UserLocationUiState.LOADING
        currentEligibleSnapshot()?.let { scheduleLocationFreshness(it, requestId) }
            ?: run {
                locationFreshnessRunnable?.let(locationFreshnessHandler::removeCallbacks)
                locationFreshnessRunnable = null
            }
        renderUserLocationState()

        val preferPrecise = ContextCompat.checkSelfPermission(
            this, Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        locationRequest = locationProvider.requestCurrentLocation(preferPrecise) { result ->
            if (requestId != locationRequestGeneration || destroyed || isFinishing || isDestroyed) {
                return@requestCurrentLocation
            }
            locationRequest = null
            if (!hasLocationPermission()) {
                centerAfterLocationRequest = false
                clearSharedLocationForAccessLoss()
                userLocationUiState = UserLocationUiState.DENIED
                renderUserLocationState()
                return@requestCurrentLocation
            }
            if (!isLocationEnabled()) {
                centerAfterLocationRequest = false
                clearSharedLocationForAccessLoss()
                userLocationUiState = UserLocationUiState.SERVICES_DISABLED
                renderUserLocationState()
                return@requestCurrentLocation
            }

            when (result) {
                is UserLocationResult.Available -> {
                    val point = GeoPoint(result.location.latitude, result.location.longitude)
                    val fixTime = result.location.elapsedRealtimeNanos
                    if (!point.isValid || !LocationFreshness.isFresh(
                            fixTime,
                            SystemClock.elapsedRealtimeNanos()
                        )
                    ) {
                        userLocationUiState = if (TemporaryUserLocationState.get() != null) {
                            UserLocationUiState.STALE
                        } else {
                            UserLocationUiState.UNAVAILABLE
                        }
                        centerAfterLocationRequest = false
                        renderUserLocationState()
                        return@requestCurrentLocation
                    }

                    val snapshot = TemporaryUserLocation(
                        point = point,
                        fixElapsedRealtimeNanos = fixTime,
                        permissionPrecision = if (preferPrecise) {
                            TemporaryUserLocation.PermissionPrecision.PRECISE
                        } else {
                            TemporaryUserLocation.PermissionPrecision.APPROXIMATE
                        }
                    )
                    TemporaryUserLocationState.set(snapshot)
                    userLocationUiState = UserLocationUiState.AVAILABLE
                    scheduleLocationFreshness(snapshot, requestId)
                    updateUserLocationMarker()
                    renderUserLocationState()
                    if (centerAfterLocationRequest) centerOnUser(snapshot)
                    centerAfterLocationRequest = false

                    locationProvider.reverseGeocode(result.location) { areaName ->
                        if (requestId == locationRequestGeneration && !destroyed &&
                            !isFinishing && hasLocationPermission() && isLocationEnabled() &&
                            TemporaryUserLocationState.get()?.fixElapsedRealtimeNanos == snapshot.fixElapsedRealtimeNanos
                        ) {
                            TemporaryUserLocationState.updateAreaName(snapshot.fixElapsedRealtimeNanos, areaName)
                            renderUserLocationState()
                        }
                    }
                }
                is UserLocationResult.Unavailable -> {
                    centerAfterLocationRequest = false
                    when (result.reason) {
                        UserLocationResult.Reason.PERMISSION_REVOKED -> {
                            clearSharedLocationForAccessLoss()
                            userLocationUiState = UserLocationUiState.DENIED
                        }
                        UserLocationResult.Reason.SERVICES_DISABLED -> {
                            clearSharedLocationForAccessLoss()
                            userLocationUiState = UserLocationUiState.SERVICES_DISABLED
                        }
                        else -> userLocationUiState = if (TemporaryUserLocationState.get() != null) {
                            UserLocationUiState.STALE
                        } else {
                            UserLocationUiState.UNAVAILABLE
                        }
                    }
                    renderUserLocationState()
                }
            }
        }
    }

    private fun syncUserLocationState() {
        if (permissionRequestInProgress) {
            renderUserLocationState()
            return
        }
        if (!hasLocationPermission()) {
            val hadSnapshot = TemporaryUserLocationState.get() != null
            if (hadSnapshot || userLocationUiState == UserLocationUiState.AVAILABLE ||
                userLocationUiState == UserLocationUiState.STALE
            ) clearSharedLocationForAccessLoss()
            if (userLocationUiState != UserLocationUiState.DENIED &&
                userLocationUiState != UserLocationUiState.PERMISSION_SETTINGS
            ) userLocationUiState = UserLocationUiState.NOT_ENABLED
            renderUserLocationState()
            return
        }
        if (!isLocationEnabled()) {
            clearSharedLocationForAccessLoss()
            userLocationUiState = UserLocationUiState.SERVICES_DISABLED
            renderUserLocationState()
            return
        }
        if (locationRequest != null) {
            userLocationUiState = UserLocationUiState.LOADING
            renderUserLocationState()
            return
        }

        val snapshot = TemporaryUserLocationState.get()
        if (snapshot == null || !snapshot.point.isValid) {
            if (snapshot != null) TemporaryUserLocationState.clear()
            userLocationUiState = if (userLocationUiState == UserLocationUiState.UNAVAILABLE) {
                UserLocationUiState.UNAVAILABLE
            } else {
                UserLocationUiState.READY
            }
        } else {
            userLocationUiState = if (isLocationFresh(snapshot)) {
                UserLocationUiState.AVAILABLE
            } else {
                UserLocationUiState.STALE
            }
            scheduleLocationFreshness(snapshot, locationRequestGeneration)
        }
        renderUserLocationState()
    }

    private fun renderUserLocationState() {
        if (!::userLocationButton.isInitialized) return
        val snapshot = currentEligibleSnapshot()
        val isStale = snapshot != null &&
            (userLocationUiState == UserLocationUiState.STALE || !isLocationFresh(snapshot))
        val statusText = when {
            userLocationUiState == UserLocationUiState.LOADING && snapshot != null ->
                getString(R.string.map_location_loading_with_previous)
            userLocationUiState == UserLocationUiState.LOADING -> getString(R.string.map_location_loading_status)
            snapshot != null && isStale -> getString(
                if (snapshot.permissionPrecision == TemporaryUserLocation.PermissionPrecision.PRECISE)
                    R.string.map_location_stale_precise else R.string.map_location_stale_approximate
            )
            snapshot != null -> getString(
                if (snapshot.permissionPrecision == TemporaryUserLocation.PermissionPrecision.PRECISE)
                    R.string.map_location_fresh_precise else R.string.map_location_fresh_approximate
            )
            else -> getString(when (userLocationUiState) {
                UserLocationUiState.NOT_ENABLED -> R.string.map_location_not_enabled
                UserLocationUiState.READY -> R.string.map_location_ready
                UserLocationUiState.LOADING -> R.string.map_location_loading_status
                UserLocationUiState.AVAILABLE -> R.string.map_location_ready
                UserLocationUiState.STALE -> R.string.map_location_unavailable
                UserLocationUiState.DENIED -> R.string.map_location_denied
                UserLocationUiState.PERMISSION_SETTINGS -> R.string.map_location_permission_settings
                UserLocationUiState.SERVICES_DISABLED -> R.string.map_location_services_disabled
                UserLocationUiState.UNAVAILABLE -> R.string.map_location_unavailable
            })
        }
        userLocationStatus.text = buildString {
            append(statusText)
            snapshot?.areaName?.takeIf(String::isNotBlank)?.let {
                append(getString(R.string.map_location_area, it))
            }
        }
        val actionText = when (userLocationUiState) {
            UserLocationUiState.LOADING -> R.string.map_location_loading
            UserLocationUiState.STALE, UserLocationUiState.AVAILABLE -> R.string.map_location_refresh
            UserLocationUiState.PERMISSION_SETTINGS -> R.string.map_location_app_settings
            UserLocationUiState.SERVICES_DISABLED -> R.string.map_location_device_settings
            UserLocationUiState.DENIED, UserLocationUiState.UNAVAILABLE -> R.string.map_location_retry
            else -> R.string.map_location_action
        }
        userLocationButton.setText(actionText)
        userLocationButton.isEnabled = userLocationUiState != UserLocationUiState.LOADING
        userLocationProgress.visibility = if (userLocationUiState == UserLocationUiState.LOADING) View.VISIBLE else View.GONE
        updateUserLocationMarker()
        updateDestinationDistance()
    }

    private fun updateDestinationDistance() {
        if (!::destinationDistance.isInitialized) return
        val destination = displayedMarkers.firstOrNull { it.id == selectedDestinationId }
        val snapshot = currentEligibleSnapshot()
        if (destination == null || snapshot == null) {
            destinationDistance.visibility = View.GONE
            destinationDistance.text = ""
            return
        }
        val details = MapUserLocationPresentation.distanceFor(
            snapshot = snapshot,
            destination = destination,
            permissionGranted = hasLocationPermission(),
            locationServicesEnabled = isLocationEnabled(),
            nowElapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos(),
            forceStale = userLocationUiState == UserLocationUiState.STALE
        )
        if (details == null) {
            destinationDistance.visibility = View.GONE
            destinationDistance.text = ""
            return
        }
        val formattedDistance = NearbyDistanceFormatter.format(details.meters)
        val stringId = when {
            details.freshness == MapLocationFreshness.STALE && details.isApproximate -> R.string.map_distance_stale_approximate
            details.freshness == MapLocationFreshness.STALE -> R.string.map_distance_stale_precise
            details.isApproximate -> R.string.map_distance_fresh_approximate
            else -> R.string.map_distance_fresh_precise
        }
        destinationDistance.text = getString(stringId, formattedDistance)
        destinationDistance.visibility = View.VISIBLE
    }

    private fun currentEligibleSnapshot(): TemporaryUserLocation? =
        MapUserLocationPresentation.eligibleSnapshot(
            TemporaryUserLocationState.get(),
            hasLocationPermission(),
            isLocationEnabled()
        )

    private fun hasLocationPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun isLocationEnabled(): Boolean = try {
        getSystemService(LocationManager::class.java)?.isLocationEnabled == true
    } catch (_: Exception) {
        false
    }

    private fun isLocationFresh(snapshot: TemporaryUserLocation): Boolean =
        snapshot.isFresh(SystemClock.elapsedRealtimeNanos())

    private fun scheduleLocationFreshness(snapshot: TemporaryUserLocation, requestId: Int) {
        locationFreshnessRunnable?.let(locationFreshnessHandler::removeCallbacks)
        locationFreshnessRunnable = null
        val ageNanos = LocationFreshness.ageNanos(
            snapshot.fixElapsedRealtimeNanos,
            SystemClock.elapsedRealtimeNanos()
        ) ?: run {
            userLocationUiState = UserLocationUiState.STALE
            renderUserLocationState()
            return
        }
        val delayMillis = ((LocationFreshness.MAX_FIX_AGE_NANOS - ageNanos)
            .coerceAtLeast(0L) / 1_000_000L)
        locationFreshnessRunnable = Runnable {
            if (!destroyed && TemporaryUserLocationState.get()?.fixElapsedRealtimeNanos ==
                snapshot.fixElapsedRealtimeNanos && requestId == locationRequestGeneration
            ) {
                locationFreshnessRunnable = null
                if (locationRequest == null) userLocationUiState = UserLocationUiState.STALE
                renderUserLocationState()
            }
        }.also { locationFreshnessHandler.postDelayed(it, delayMillis) }
    }

    private fun clearSharedLocationForAccessLoss() {
        locationRequestGeneration++
        locationRequest?.cancel()
        locationRequest = null
        centerAfterLocationRequest = false
        pendingUserCenterFix = null
        locationFreshnessRunnable?.let(locationFreshnessHandler::removeCallbacks)
        locationFreshnessRunnable = null
        TemporaryUserLocationState.clear()
        updateUserLocationMarker()
        if (lastUserCenteredPoint != null) {
            fitCameraPending = true
            if (styleLoaded) {
                fitCameraPending = false
                frameMarkers(displayedMarkers)
            }
        }
    }

    private fun openLocationSettings(settingsIntent: Intent) {
        runCatching { startActivity(settingsIntent) }
            .onFailure {
                userLocationUiState = UserLocationUiState.UNAVAILABLE
                renderUserLocationState()
            }
    }

    private fun centerOnUser(snapshot: TemporaryUserLocation) {
        if (!hasLocationPermission() || !isLocationEnabled() || !isLocationFresh(snapshot)) {
            syncUserLocationState()
            return
        }
        val map = mapLibreMap
        if (map == null || !styleLoaded) {
            pendingUserCenterFix = snapshot.fixElapsedRealtimeNanos
            lastUserCenteredPoint = snapshot.point
            return
        }
        pendingUserCenterFix = null
        lastUserCenteredPoint = snapshot.point
        map.animateCamera(
            CameraUpdateFactory.newLatLngZoom(
                LatLng(snapshot.point.latitude, snapshot.point.longitude),
                max(map.cameraPosition.zoom, MapConfiguration.USER_LOCATION_ZOOM)
            ),
            500
        )
    }

    private fun applyPendingUserCenter() {
        val pendingFix = pendingUserCenterFix ?: return
        val snapshot = currentEligibleSnapshot()
        if (snapshot == null || snapshot.fixElapsedRealtimeNanos != pendingFix || !isLocationFresh(snapshot)) {
            pendingUserCenterFix = null
            return
        }
        centerOnUser(snapshot)
    }

    private fun showRegionPicker() {
        val options = listOf(getString(R.string.map_filter_all)) + DestinationMapFiltering.regions
        val selected = filters.wilayah?.let { options.indexOf(it) } ?: 0
        AlertDialog.Builder(this)
            .setTitle(R.string.map_filter_region_title)
            .setSingleChoiceItems(options.toTypedArray(), selected) { dialog, which ->
                filters = filters.copy(wilayah = options[which].takeIf { which != 0 })
                onFiltersChanged()
                dialog.dismiss()
            }
            .setNegativeButton(R.string.map_filter_cancel, null)
            .show()
    }

    private fun showCategoryPicker() {
        val options = listOf(getString(R.string.map_filter_all)) + DestinationMapFiltering.categories
        val selected = filters.kategori?.let { options.indexOf(it) } ?: 0
        AlertDialog.Builder(this)
            .setTitle(R.string.map_filter_category_title)
            .setSingleChoiceItems(options.toTypedArray(), selected) { dialog, which ->
                filters = filters.copy(kategori = options[which].takeIf { which != 0 })
                onFiltersChanged()
                dialog.dismiss()
            }
            .setNegativeButton(R.string.map_filter_cancel, null)
            .show()
    }

    private fun onFiltersChanged() {
        if (selectedDestinationId !in DestinationMapFiltering.markers(DestinationRepository.destinations, filters).map { it.id }) {
            selectedDestinationId = null
            infoCard.visibility = View.GONE
        }
        fitCameraPending = true
        renderFilterState()
        updateMarkersAndSelection()
    }

    private fun loadStyle(map: MapLibreMap? = mapLibreMap) {
        if (destroyed) return
        val generation = ++loadGeneration
        styleLoaded = false
        fullyRendered = false
        errorPanel.visibility = View.GONE
        loadingPanel.visibility = View.VISIBLE
        tileStatus.visibility = View.GONE
        scheduleLoadTimeout(generation)

        val applyStyle: (MapLibreMap) -> Unit = { readyMap ->
            if (!destroyed && generation == loadGeneration) {
                readyMap.setStyle(Style.Builder().fromUri(MapConfiguration.STYLE_URL)) { style ->
                    if (!destroyed && generation == loadGeneration) {
                        styleLoaded = true
                        errorPanel.visibility = View.GONE
                        loadingPanel.visibility = View.GONE
                        tileStatus.visibility = View.VISIBLE
                        installMarkerSources(style)
                        updateMarkersAndSelection()
                        updateUserLocationMarker()
                        applyPendingUserCenter()
                    }
                }
            }
        }
        if (map != null) applyStyle(map) else mapView.getMapAsync(applyStyle)
    }

    private fun installMarkerSources(style: Style) {
        val empty = FeatureCollection.fromFeatures(emptyArray())
        style.addSource(GeoJsonSource(SOURCE_USER_LOCATION, empty))
        style.addSource(GeoJsonSource(SOURCE_MARKERS, empty))
        style.addSource(GeoJsonSource(SOURCE_SELECTED, empty))
        style.addLayer(
            CircleLayer(LAYER_USER_LOCATION, SOURCE_USER_LOCATION).withProperties(
                circleColor("#1976D2"),
                circleRadius(9f),
                circleStrokeColor("#FFFFFF"),
                circleStrokeWidth(3f)
            )
        )
        style.addLayer(
            CircleLayer(LAYER_MARKERS, SOURCE_MARKERS).withProperties(
                circleColor("#6B5148"),
                circleRadius(8f),
                circleStrokeColor("#FFFFFF"),
                circleStrokeWidth(2f)
            )
        )
        style.addLayer(
            CircleLayer(LAYER_SELECTED, SOURCE_SELECTED).withProperties(
                circleColor("#C8917C"),
                circleRadius(12f),
                circleStrokeColor("#4C3933"),
                circleStrokeWidth(3f)
            )
        )
    }

    private fun updateMarkersAndSelection() {
        val markers = DestinationMapFiltering.markers(DestinationRepository.destinations, filters)
        displayedMarkers = markers
        markerCount.text = resources.getQuantityString(R.plurals.map_marker_count, markers.size, markers.size)
        emptyState.visibility = if (markers.isEmpty()) View.VISIBLE else View.GONE

        val selected = markers.firstOrNull { it.id == selectedDestinationId }
        if (selected == null) {
            selectedDestinationId = null
            infoCard.visibility = View.GONE
        } else {
            showInformationCard(selected)
        }

        if (!styleLoaded || destroyed) return
        val style = mapLibreMap?.style ?: return
        style.getSourceAs<GeoJsonSource>(SOURCE_MARKERS)?.setGeoJson(featureCollection(markers))
        style.getSourceAs<GeoJsonSource>(SOURCE_SELECTED)?.setGeoJson(
            featureCollection(listOfNotNull(selected))
        )
        if (fitCameraPending) {
            fitCameraPending = false
            val focus = if (focusDestinationPending) selected else null
            focusDestinationPending = false
            if (focus != null) focusCameraOnDestination(focus) else frameMarkers(markers)
        }
    }

    private fun focusCameraOnDestination(destination: Destination) {
        val point = destination.geoPoint ?: return
        mapLibreMap?.animateCamera(
            CameraUpdateFactory.newLatLngZoom(
                LatLng(point.latitude, point.longitude),
                MapConfiguration.SINGLE_MARKER_ZOOM + 1.0
            ),
            450
        )
    }

    private fun updateUserLocationMarker() {
        val source = mapLibreMap?.style?.getSourceAs<GeoJsonSource>(SOURCE_USER_LOCATION) ?: return
        val snapshot = currentEligibleSnapshot()
        if (snapshot == null) {
            source.setGeoJson(FeatureCollection.fromFeatures(emptyArray()))
            updateDestinationDistance()
            return
        }
        val feature = Feature.fromGeometry(
            Point.fromLngLat(snapshot.point.longitude, snapshot.point.latitude)
        ).apply {
            addStringProperty(PROPERTY_USER_LABEL, getString(R.string.map_user_marker_label))
            addStringProperty(
                PROPERTY_USER_FRESHNESS,
                if (isLocationFresh(snapshot)) "fresh" else "stale"
            )
            addStringProperty(
                PROPERTY_USER_PRECISION,
                snapshot.permissionPrecision.name.lowercase()
            )
        }
        source.setGeoJson(FeatureCollection.fromFeatures(arrayOf(feature)))
        updateDestinationDistance()
    }

    private fun featureCollection(destinations: List<Destination>): FeatureCollection {
        val features = destinations.mapNotNull { destination ->
            val point = destination.geoPoint ?: return@mapNotNull null
            Feature.fromGeometry(Point.fromLngLat(point.longitude, point.latitude)).apply {
                addStringProperty(PROPERTY_ID, destination.id)
            }
        }
        return FeatureCollection.fromFeatures(features)
    }

    private fun frameMarkers(markers: List<Destination>) {
        val map = mapLibreMap ?: return
        if (markers.isEmpty()) {
            map.animateCamera(
                CameraUpdateFactory.newLatLngZoom(MapConfiguration.INITIAL_CAMERA_CENTER, MapConfiguration.INITIAL_ZOOM),
                450
            )
            return
        }
        val points = markers.mapNotNull { it.geoPoint?.let { point -> LatLng(point.latitude, point.longitude) } }
        if (points.size == 1) {
            map.animateCamera(
                CameraUpdateFactory.newLatLngZoom(points.first(), MapConfiguration.SINGLE_MARKER_ZOOM),
                450
            )
            return
        }
        val boundsBuilder = org.maplibre.android.geometry.LatLngBounds.Builder()
        points.forEach(boundsBuilder::include)
        val cardPadding = if (infoCard.visibility == View.VISIBLE) infoCard.height else 0
        map.animateCamera(
            CameraUpdateFactory.newLatLngBounds(
                boundsBuilder.build(),
                dp(36),
                dp(48),
                dp(36),
                dp(48) + cardPadding
            ),
            500
        )
    }

    private fun handleMapTap(latLng: LatLng): Boolean {
        val map = mapLibreMap ?: return false
        val screenPoint = map.projection.toScreenLocation(latLng)
        val features = map.queryRenderedFeatures(screenPoint, LAYER_SELECTED, LAYER_MARKERS)
        val ids = features.mapNotNull { feature ->
            if (feature.hasProperty(PROPERTY_ID)) feature.getStringProperty(PROPERTY_ID) else null
        }.distinct().filter { id -> displayedMarkers.any { it.id == id } }.sorted()
        if (ids.isEmpty()) {
            clearSelection()
            return false
        }

        val now = android.os.SystemClock.elapsedRealtime()
        val sameTap = kotlin.math.abs(screenPoint.x - lastTapX) < dp(18) &&
            kotlin.math.abs(screenPoint.y - lastTapY) < dp(18) && now - lastTapAt < 2_000
        lastOverlapIndex = if (sameTap && ids == lastOverlapNames) {
            (lastOverlapIndex + 1) % ids.size
        } else {
            0
        }
        lastOverlapNames = ids
        lastTapX = screenPoint.x
        lastTapY = screenPoint.y
        lastTapAt = now

        val destination = displayedMarkers.firstOrNull { it.id == ids[lastOverlapIndex] } ?: return false
        selectedDestinationId = destination.id
        infoCard.visibility = View.VISIBLE
        showInformationCard(destination)
        updateMarkersAndSelection()
        map.animateCamera(
            CameraUpdateFactory.newLatLngZoom(
                LatLng(destination.latitude!!, destination.longitude!!),
                max(map.cameraPosition.zoom, MapConfiguration.SINGLE_MARKER_ZOOM)
            ),
            300
        )
        return true
    }

    private fun showInformationCard(destination: Destination) {
        infoCard.visibility = View.VISIBLE
        PublicDestinationPhotoUi.bindMain(
            this,
            findViewById(R.id.mapDestinationPhotoFrame),
            destination,
            findViewById(R.id.ivMapDestinationPhoto),
            findViewById(R.id.tvMapPhotoPlaceholder),
            maxEdge = 700
        )
        findViewById<TextView>(R.id.tvMapDestinationName).text = destination.nama
        findViewById<TextView>(R.id.tvMapDestinationMetadata).text =
            getString(R.string.map_destination_metadata, destination.wilayah, destination.kategori)
        findViewById<TextView>(R.id.tvMapDestinationPrice).text =
            getString(R.string.map_destination_price, destination.harga, destination.informasiHarga)
        findViewById<TextView>(R.id.tvMapDestinationStatus).text =
            getString(R.string.map_destination_status, destination.statusOperasional, destination.jamOperasional)
        updateDestinationDistance()
    }

    private fun clearSelection() {
        selectedDestinationId = null
        PublicDestinationPhotoUi.clear(findViewById(R.id.ivMapDestinationPhoto), findViewById(R.id.tvMapPhotoPlaceholder))
        infoCard.visibility = View.GONE
        updateMarkersAndSelection()
    }

    private fun openSelectedDetail() {
        if (detailLaunchInProgress) return
        val destination = displayedMarkers.firstOrNull { it.id == selectedDestinationId } ?: return
        detailLaunchInProgress = true
        findViewById<View>(R.id.btnMapDestinationDetail).isEnabled = false
        startActivity(
            android.content.Intent(this, DetailWisataActivity::class.java)
                .putExtra(DetailWisataActivity.EXTRA_DESTINATION_ID, destination.id)
                .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
        )
        ResponsiveUi.applyPageTransition(this)
    }

    private fun scheduleLoadTimeout(generation: Int) {
        loadTimeout?.let(handler::removeCallbacks)
        loadTimeout = Runnable {
            if (!destroyed && generation == loadGeneration && !fullyRendered) showError()
        }.also { handler.postDelayed(it, MapConfiguration.STYLE_LOAD_TIMEOUT_MS) }
    }

    private fun showReady() {
        loadingPanel.visibility = View.GONE
        errorPanel.visibility = View.GONE
        tileStatus.visibility = View.GONE
    }

    private fun showError() {
        if (destroyed) return
        loadTimeout?.let(handler::removeCallbacks)
        loadTimeout = null
        loadingPanel.visibility = View.GONE
        tileStatus.visibility = View.GONE
        errorPanel.visibility = View.VISIBLE
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    override fun onStart() {
        super.onStart()
        if (::mapView.isInitialized) mapView.onStart()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val focused = DestinationDirections.findMappablePublicDestination(
            intent.getStringExtra(EXTRA_FOCUS_DESTINATION),
            DestinationRepository.destinations
        ) ?: return
        filters = DestinationMapFilters()
        selectedDestinationId = focused.id
        fitCameraPending = true
        focusDestinationPending = true
        renderFilterState()
        updateMarkersAndSelection()
    }

    override fun onResume() {
        super.onResume()
        refreshPublicDestinations()
        if (::mapView.isInitialized) mapView.onResume()
        detailLaunchInProgress = false
        if (::mapView.isInitialized) findViewById<View>(R.id.btnMapDestinationDetail).isEnabled = true
        if (::userLocationButton.isInitialized) syncUserLocationState()
    }

    override fun onPause() {
        if (::mapView.isInitialized) mapView.onPause()
        super.onPause()
    }

    override fun onStop() {
        locationFreshnessRunnable?.let(locationFreshnessHandler::removeCallbacks)
        locationFreshnessRunnable = null
        if (locationRequest != null) {
            locationRequestGeneration++
            locationRequest?.cancel()
            locationRequest = null
            centerAfterLocationRequest = false
            userLocationUiState = when {
                !hasLocationPermission() -> UserLocationUiState.DENIED
                !isLocationEnabled() -> UserLocationUiState.SERVICES_DISABLED
                currentEligibleSnapshot() != null -> UserLocationUiState.STALE
                else -> UserLocationUiState.UNAVAILABLE
            }
            if (::userLocationButton.isInitialized && !isFinishing) renderUserLocationState()
        }
        if (::mapView.isInitialized) mapView.onStop()
        super.onStop()
    }

    override fun onLowMemory() {
        super.onLowMemory()
        if (::mapView.isInitialized) mapView.onLowMemory()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString(STATE_QUERY, filters.query)
        outState.putString(STATE_REGION, filters.wilayah)
        outState.putString(STATE_CATEGORY, filters.kategori)
        outState.putString(STATE_PRICE, filters.harga)
        outState.putString(STATE_SELECTED_DESTINATION, selectedDestinationId)
        outState.putBoolean(STATE_PERMISSION_REQUESTED, hasRequestedLocationPermission)
        outState.putBoolean(STATE_PERMISSION_RETRY, permissionRequestWasRetry)
        outState.putBoolean(STATE_PERMISSION_IN_PROGRESS, permissionRequestInProgress)
        if (::mapView.isInitialized) {
            val mapState = Bundle()
            mapView.onSaveInstanceState(mapState)
            val cameraTarget = mapLibreMap?.cameraPosition?.target
            val cameraIsAtUserLocation = lastUserCenteredPoint?.let { lastPoint ->
                cameraTarget?.let { target ->
                    (GeoDistance.distanceMeters(
                        lastPoint,
                        GeoPoint(target.latitude, target.longitude)
                    ) ?: Double.MAX_VALUE) <= CAMERA_USER_LOCATION_SAVE_GUARD_METERS
                }
            } ?: false
            outState.putBoolean(STATE_CAMERA_OMITTED_FOR_LOCATION, cameraIsAtUserLocation)
            if (!cameraIsAtUserLocation) outState.putAll(mapState)
        }
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        destroyed = true
        loadGeneration++
        locationRequestGeneration++
        loadTimeout?.let(handler::removeCallbacks)
        loadTimeout = null
        locationFreshnessRunnable?.let(locationFreshnessHandler::removeCallbacks)
        locationFreshnessRunnable = null
        locationRequest?.cancel()
        locationRequest = null
        mapLibreMap?.removeOnMapClickListener(mapClickListener)
        if (::mapView.isInitialized) mapView.onDestroy()
        super.onDestroy()
    }
}
