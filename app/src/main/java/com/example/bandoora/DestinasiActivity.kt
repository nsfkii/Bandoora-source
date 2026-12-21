package com.example.bandoora

import android.Manifest
import androidx.appcompat.app.AppCompatActivity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.location.Location
import android.location.LocationManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat

class DestinasiActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_INITIAL_QUERY = "extra_initial_query"
        const val EXTRA_SORT_MODE = "extra_catalog_sort_mode"
        const val EXTRA_RESET_FILTERS = "extra_catalog_reset_filters"
        private const val STATE_QUERY = "state_catalog_query"
        private const val STATE_REGION = "state_catalog_region"
        private const val STATE_CATEGORY = "state_catalog_category"
        private const val STATE_PRICE = "state_catalog_price"
        private const val STATE_SCROLL = "state_catalog_scroll"
        private const val STATE_SORT = "state_catalog_sort"
        private const val STATE_PERMISSION_REQUESTED = "state_catalog_location_permission_requested"
        private const val STATE_PERMISSION_RETRY = "state_catalog_location_permission_retry"
    }

    private lateinit var scrollView: ScrollView
    private var destinationDataBanner: TextView? = null
    private lateinit var search: EditText
    private val searchHandler = Handler(Looper.getMainLooper())
    private val locationFreshnessHandler = Handler(Looper.getMainLooper())
    private var locationFreshnessRunnable: Runnable? = null
    private val filterRunnable = Runnable { applyFilters() }
    private lateinit var container: LinearLayout
    private lateinit var tvCount: TextView
    private lateinit var tvActive: TextView
    private lateinit var btnReset: TextView
    private lateinit var btnWilayah: TextView
    private lateinit var btnKategori: TextView
    private lateinit var btnHarga: TextView
    private lateinit var btnSortDefault: TextView
    private lateinit var btnSortName: TextView
    private lateinit var btnSortNearest: TextView
    private lateinit var locationStatus: TextView
    private lateinit var locationAction: TextView
    private lateinit var openMapButton: TextView
    private var mapLaunchInProgress = false

    private val locationProvider by lazy { UserLocationProvider(applicationContext) }
    private var locationRequest: UserLocationProvider.RequestHandle? = null
    private var locationRequestGeneration = 0
    private var hasRequestedLocationPermission = false
    private var permissionRequestWasRetry = false
    private var locationState = CatalogLocationState.NOT_ENABLED
    private var selectedSortMode = DestinationSortMode.DEFAULT

    private enum class CatalogLocationState {
        NOT_ENABLED, READY, LOADING, AVAILABLE, STALE, DENIED, PERMISSION_SETTINGS,
        SERVICES_DISABLED, UNAVAILABLE
    }

    private var selectedWilayah = "Semua Wilayah"
    private var selectedKategori = "Semua Kategori"
    private var selectedHarga = "Semua Harga"

    private val wilayahList: List<String>
        get() = listOf("Semua Wilayah") + DestinationRepository.regions.sortedBy { it.displayOrder }.map { it.name }

    private val kategoriList: List<String>
        get() = listOf("Semua Kategori") + DestinationRepository.categories.sortedBy { it.displayOrder }.map { it.name }

    private val hargaList = listOf(
        "Semua Harga",
        "Gratis",
        "Berbayar"
    )

    private val locationPermissionLauncher = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        val granted = result[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            result[Manifest.permission.ACCESS_COARSE_LOCATION] == true
        if (granted) {
            requestCatalogLocation()
        } else {
            TemporaryUserLocationState.clear()
            val canAskAgain = shouldShowRequestPermissionRationale(Manifest.permission.ACCESS_FINE_LOCATION) ||
                shouldShowRequestPermissionRationale(Manifest.permission.ACCESS_COARSE_LOCATION)
            locationState = if (!canAskAgain && permissionRequestWasRetry) {
                CatalogLocationState.PERMISSION_SETTINGS
            } else {
                CatalogLocationState.DENIED
            }
            applyFilters()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ResponsiveUi.configureMenuTransitions(this)

        setContentView(R.layout.activity_destinasi)
        scrollView = findViewById(R.id.destinasiScroll)
        destinationDataBanner = scrollView.installDestinationDataBanner(this)
        ResponsiveUi.applyEdgeToEdgeWithBottomNav(
            this,
            scrollView,
            findViewById(R.id.bottomNav)
        )

        search = findViewById(R.id.etSearchDestination)
        container = findViewById(R.id.destinationContainer)
        tvCount = findViewById(R.id.tvDestinationCount)
        tvActive = findViewById(R.id.tvActiveFilters)
        btnReset = findViewById(R.id.btnResetFilter)

        btnWilayah = findViewById(R.id.btnFilterWilayah)
        btnKategori = findViewById(R.id.btnFilterKategori)
        btnHarga = findViewById(R.id.btnFilterHarga)
        btnSortDefault = findViewById(R.id.btnSortDefault)
        btnSortName = findViewById(R.id.btnSortName)
        btnSortNearest = findViewById(R.id.btnSortNearest)
        locationStatus = findViewById(R.id.tvCatalogLocationStatus)
        locationAction = findViewById(R.id.btnCatalogLocationAction)
        openMapButton = findViewById(R.id.btnOpenMap)
        openMapButton.setOnClickListener { openMap() }
        ResponsiveUi.applyCardTouchFeedback(openMapButton)

        if (savedInstanceState != null) {
            selectedWilayah = savedInstanceState.getString(STATE_REGION, "Semua Wilayah")
            selectedKategori = savedInstanceState.getString(STATE_CATEGORY, "Semua Kategori")
            selectedHarga = savedInstanceState.getString(STATE_PRICE, "Semua Harga")
            selectedSortMode = savedInstanceState.getString(STATE_SORT)
                ?.let { runCatching { DestinationSortMode.valueOf(it) }.getOrNull() }
                ?: DestinationSortMode.DEFAULT
            hasRequestedLocationPermission = savedInstanceState.getBoolean(STATE_PERMISSION_REQUESTED)
            permissionRequestWasRetry = savedInstanceState.getBoolean(STATE_PERMISSION_RETRY)
        } else {
            selectedSortMode = intent.getStringExtra(EXTRA_SORT_MODE)
                ?.let { runCatching { DestinationSortMode.valueOf(it) }.getOrNull() }
                ?: DestinationSortMode.DEFAULT
            if (intent.getBooleanExtra(EXTRA_RESET_FILTERS, false)) {
                selectedWilayah = "Semua Wilayah"
                selectedKategori = "Semua Kategori"
                selectedHarga = "Semua Harga"
            }
        }

        val initialQuery = when {
            savedInstanceState != null -> savedInstanceState.getString(STATE_QUERY).orEmpty()
            intent.hasExtra(EXTRA_INITIAL_QUERY) -> intent.getStringExtra(EXTRA_INITIAL_QUERY).orEmpty()
            else -> ""
        }
        search.setText(initialQuery)
        search.setSelection(search.text.length)

        setupSearch()
        setupFilters()
        setupSorting()
        setupLocationAction()
        setupNavigation()

        syncLocationState()
        applyFilters()
        if (savedInstanceState == null &&
            intent.getStringExtra(EXTRA_SORT_MODE) == DestinationSortMode.NEAREST.name
        ) {
            ensureLocationForNearest()
        }
        savedInstanceState?.let { state ->
            scrollView.post { scrollView.scrollTo(0, state.getInt(STATE_SCROLL, 0)) }
        }
        observeDestinationData { state ->
            destinationDataBanner?.renderDestinationDataState(state)
            applyFilters()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (!::search.isInitialized) return
        val explicitCatalogAction = intent.hasExtra(EXTRA_INITIAL_QUERY) ||
            intent.hasExtra(EXTRA_SORT_MODE) || intent.hasExtra(EXTRA_RESET_FILTERS)
        if (!explicitCatalogAction) {
            syncLocationState()
            applyFilters()
            return
        }
        val explicitNearestRequest = intent.hasExtra(EXTRA_SORT_MODE) &&
            intent.getStringExtra(EXTRA_SORT_MODE) == DestinationSortMode.NEAREST.name

        if (intent.hasExtra(EXTRA_SORT_MODE)) {
            selectedSortMode = intent.getStringExtra(EXTRA_SORT_MODE)
                ?.let { runCatching { DestinationSortMode.valueOf(it) }.getOrNull() }
                ?: selectedSortMode
        }
        if (intent.getBooleanExtra(EXTRA_RESET_FILTERS, false)) {
            selectedWilayah = "Semua Wilayah"
            selectedKategori = "Semua Kategori"
            selectedHarga = "Semua Harga"
        }
        if (intent.hasExtra(EXTRA_INITIAL_QUERY)) {
            if (!intent.getBooleanExtra(EXTRA_RESET_FILTERS, false)) {
                selectedWilayah = "Semua Wilayah"
                selectedKategori = "Semua Kategori"
                selectedHarga = "Semua Harga"
            }
            search.setText(intent.getStringExtra(EXTRA_INITIAL_QUERY).orEmpty().trim())
            search.setSelection(search.text.length)
        }
        searchHandler.removeCallbacks(filterRunnable)
        syncLocationState()
        applyFilters()
        scrollView.post { scrollView.scrollTo(0, 0) }
        if (explicitNearestRequest) ensureLocationForNearest()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString(STATE_QUERY, search.text.toString())
        outState.putString(STATE_REGION, selectedWilayah)
        outState.putString(STATE_CATEGORY, selectedKategori)
        outState.putString(STATE_PRICE, selectedHarga)
        outState.putInt(STATE_SCROLL, scrollView.scrollY)
        outState.putString(STATE_SORT, selectedSortMode.name)
        outState.putBoolean(STATE_PERMISSION_REQUESTED, hasRequestedLocationPermission)
        outState.putBoolean(STATE_PERMISSION_RETRY, permissionRequestWasRetry)
        super.onSaveInstanceState(outState)
    }

    override fun onResume() {
        super.onResume()
        refreshPublicDestinations()
        mapLaunchInProgress = false
        if (::openMapButton.isInitialized) openMapButton.isEnabled = true
        syncLocationState()
        TemporaryUserLocationState.get()?.let(::scheduleFreshnessTransition)
        applyFilters()
    }

    private fun openMap() {
        if (mapLaunchInProgress) return
        mapLaunchInProgress = true
        openMapButton.isEnabled = false
        try {
            startActivity(
                Intent(this, MapActivity::class.java)
                    .putExtra(MapActivity.EXTRA_QUERY, search.text.toString())
                    .putExtra(MapActivity.EXTRA_REGION, selectedWilayah.takeUnless { it == "Semua Wilayah" })
                    .putExtra(MapActivity.EXTRA_CATEGORY, selectedKategori.takeUnless { it == "Semua Kategori" })
                    .putExtra(MapActivity.EXTRA_PRICE, selectedHarga.takeUnless { it == "Semua Harga" })
            )
            ResponsiveUi.applyPageTransition(this)
        } catch (error: Exception) {
            mapLaunchInProgress = false
            openMapButton.isEnabled = true
            throw error
        }
    }

    override fun onStop() {
        locationFreshnessRunnable?.let(locationFreshnessHandler::removeCallbacks)
        locationFreshnessRunnable = null
        if (locationState == CatalogLocationState.LOADING) {
            locationRequestGeneration++
            locationRequest?.cancel()
            locationRequest = null
            locationState = if (TemporaryUserLocationState.get() == null) {
                CatalogLocationState.UNAVAILABLE
            } else {
                CatalogLocationState.STALE
            }
            if (::locationStatus.isInitialized && !isFinishing) applyFilters()
        }
        super.onStop()
    }

    override fun onDestroy() {
        searchHandler.removeCallbacks(filterRunnable)
        locationFreshnessRunnable?.let(locationFreshnessHandler::removeCallbacks)
        locationFreshnessRunnable = null
        if (locationState == CatalogLocationState.LOADING) {
            locationRequestGeneration++
            locationRequest?.cancel()
            locationRequest = null
        }
        super.onDestroy()
    }

    private fun setupSearch() {

        search.addTextChangedListener(object : TextWatcher {

            override fun beforeTextChanged(
                s: CharSequence?,
                start: Int,
                count: Int,
                after: Int
            ) {}

            override fun onTextChanged(
                s: CharSequence?,
                start: Int,
                before: Int,
                count: Int
            ) {
                searchHandler.removeCallbacks(filterRunnable)
                searchHandler.postDelayed(filterRunnable, 120L)
            }

            override fun afterTextChanged(s: Editable?) {}

        })

        search.setOnEditorActionListener { _, actionId, event ->
            val committed = actionId == EditorInfo.IME_ACTION_SEARCH ||
                actionId == EditorInfo.IME_ACTION_DONE ||
                (event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)
            if (committed) RecentSearchRepository.record(this, search.text?.toString().orEmpty())
            false
        }
    }

    private fun setupFilters() {

        btnWilayah.setOnClickListener {
            showFilterDialog(
                "Pilih Wilayah",
                wilayahList,
                selectedWilayah
            ) {
                selectedWilayah = it
                applyFilters()
            }
        }

        btnKategori.setOnClickListener {
            showFilterDialog(
                "Pilih Kategori",
                kategoriList,
                selectedKategori
            ) {
                selectedKategori = it
                applyFilters()
            }
        }

        btnHarga.setOnClickListener {
            showFilterDialog(
                "Pilih Harga",
                hargaList,
                selectedHarga
            ) {
                selectedHarga = it
                applyFilters()
            }
        }

        btnReset.setOnClickListener {

            selectedWilayah = "Semua Wilayah"
            selectedKategori = "Semua Kategori"
            selectedHarga = "Semua Harga"

            search.text.clear()

            applyFilters()
        }
    }

    private fun setupSorting() {
        btnSortDefault.setOnClickListener {
            selectedSortMode = DestinationSortMode.DEFAULT
            applyFilters()
        }
        btnSortName.setOnClickListener {
            selectedSortMode = DestinationSortMode.NAME_ASC
            applyFilters()
        }
        btnSortNearest.setOnClickListener {
            selectedSortMode = DestinationSortMode.NEAREST
            applyFilters()
            ensureLocationForNearest()
        }
    }

    private fun setupLocationAction() {
        locationAction.setOnClickListener {
            when (locationState) {
                CatalogLocationState.PERMISSION_SETTINGS -> openSettings(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.fromParts("package", packageName, null))
                )
                CatalogLocationState.SERVICES_DISABLED -> openSettings(
                    Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
                )
                else -> ensureLocationForNearest(forceRefresh = true)
            }
        }
    }

    private fun ensureLocationForNearest(forceRefresh: Boolean = false) {
        if (!forceRefresh && TemporaryUserLocationState.get() != null) {
            syncLocationState()
            applyFilters()
            return
        }
        if (!hasLocationPermission()) {
            permissionRequestWasRetry = hasRequestedLocationPermission
            hasRequestedLocationPermission = true
            locationPermissionLauncher.launch(arrayOf(
                Manifest.permission.ACCESS_COARSE_LOCATION,
                Manifest.permission.ACCESS_FINE_LOCATION
            ))
            return
        }
        if (!isLocationEnabled()) {
            TemporaryUserLocationState.clear()
            locationState = CatalogLocationState.SERVICES_DISABLED
            applyFilters()
            return
        }
        requestCatalogLocation()
    }

    private fun requestCatalogLocation() {
        if (!hasLocationPermission()) {
            locationState = CatalogLocationState.DENIED
            applyFilters()
            return
        }
        if (!isLocationEnabled()) {
            TemporaryUserLocationState.clear()
            locationState = CatalogLocationState.SERVICES_DISABLED
            applyFilters()
            return
        }

        locationRequestGeneration++
        val requestId = locationRequestGeneration
        locationRequest?.cancel()
        locationState = CatalogLocationState.LOADING
        applyFilters()
        val precise = ContextCompat.checkSelfPermission(
            this, Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        locationRequest = locationProvider.requestCurrentLocation(precise) { result ->
            if (requestId != locationRequestGeneration || isFinishing || isDestroyed) return@requestCurrentLocation
            locationRequest = null
            when (result) {
                is UserLocationResult.Available -> {
                    if (!LocationFreshness.isFresh(
                            result.location.elapsedRealtimeNanos,
                            SystemClock.elapsedRealtimeNanos()
                        )
                    ) {
                        locationState = if (TemporaryUserLocationState.get() != null) {
                            CatalogLocationState.STALE
                        } else CatalogLocationState.UNAVAILABLE
                        applyFilters()
                        return@requestCurrentLocation
                    }
                    val snapshot = TemporaryUserLocation(
                        point = GeoPoint(result.location.latitude, result.location.longitude),
                        fixElapsedRealtimeNanos = result.location.elapsedRealtimeNanos,
                        permissionPrecision = if (precise) {
                            TemporaryUserLocation.PermissionPrecision.PRECISE
                        } else {
                            TemporaryUserLocation.PermissionPrecision.APPROXIMATE
                        }
                    )
                    TemporaryUserLocationState.set(snapshot)
                    locationState = CatalogLocationState.AVAILABLE
                    scheduleFreshnessTransition(snapshot)
                    applyFilters()
                    locationProvider.reverseGeocode(result.location) { areaName ->
                        if (requestId == locationRequestGeneration &&
                            TemporaryUserLocationState.get()?.fixElapsedRealtimeNanos == snapshot.fixElapsedRealtimeNanos
                        ) {
                            TemporaryUserLocationState.updateAreaName(snapshot.fixElapsedRealtimeNanos, areaName)
                            applyFilters()
                        }
                    }
                }
                is UserLocationResult.Unavailable -> {
                    locationState = when (result.reason) {
                        UserLocationResult.Reason.PERMISSION_REVOKED -> {
                            TemporaryUserLocationState.clear()
                            CatalogLocationState.DENIED
                        }
                        UserLocationResult.Reason.SERVICES_DISABLED -> {
                            TemporaryUserLocationState.clear()
                            CatalogLocationState.SERVICES_DISABLED
                        }
                        else -> if (TemporaryUserLocationState.get() != null) {
                            CatalogLocationState.STALE
                        } else CatalogLocationState.UNAVAILABLE
                    }
                    applyFilters()
                }
            }
        }
    }

    private fun syncLocationState() {
        val snapshot = TemporaryUserLocationState.get()
        if (!hasLocationPermission()) {
            if (locationState == CatalogLocationState.LOADING) {
                locationRequestGeneration++
                locationRequest?.cancel()
                locationRequest = null
            }
            if (snapshot != null) TemporaryUserLocationState.clear()
            locationState = if (snapshot != null) CatalogLocationState.DENIED
                else if (locationState == CatalogLocationState.PERMISSION_SETTINGS ||
                    locationState == CatalogLocationState.DENIED
                ) locationState else CatalogLocationState.NOT_ENABLED
            return
        }
        if (!isLocationEnabled()) {
            if (locationState == CatalogLocationState.LOADING) {
                locationRequestGeneration++
                locationRequest?.cancel()
                locationRequest = null
            }
            TemporaryUserLocationState.clear()
            locationState = CatalogLocationState.SERVICES_DISABLED
            return
        }
        val current = TemporaryUserLocationState.get()
        if (locationState == CatalogLocationState.LOADING && locationRequest != null) {
            return
        } else if (current != null) {
            locationState = if (current.isFresh(SystemClock.elapsedRealtimeNanos())) {
                CatalogLocationState.AVAILABLE
            } else {
                CatalogLocationState.STALE
            }
        } else if (locationState != CatalogLocationState.LOADING &&
            locationState != CatalogLocationState.UNAVAILABLE
        ) {
            locationState = CatalogLocationState.READY
        }
    }

    private fun hasLocationPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun isLocationEnabled(): Boolean = try {
        getSystemService(LocationManager::class.java)?.isLocationEnabled == true
    } catch (_: Exception) {
        false
    }

    private fun openSettings(intent: Intent) {
        runCatching { startActivity(intent) }
            .onFailure { locationState = CatalogLocationState.UNAVAILABLE; applyFilters() }
    }

    private fun scheduleFreshnessTransition(snapshot: TemporaryUserLocation) {
        locationFreshnessRunnable?.let(locationFreshnessHandler::removeCallbacks)
        locationFreshnessRunnable = null
        val ageNanos = LocationFreshness.ageNanos(
            snapshot.fixElapsedRealtimeNanos,
            SystemClock.elapsedRealtimeNanos()
        ) ?: return
        val delayMillis = ((LocationFreshness.MAX_FIX_AGE_NANOS - ageNanos).coerceAtLeast(0L) / 1_000_000L)
        val runnable = Runnable {
            if (TemporaryUserLocationState.get()?.fixElapsedRealtimeNanos == snapshot.fixElapsedRealtimeNanos) {
                locationState = CatalogLocationState.STALE
                locationFreshnessRunnable = null
                applyFilters()
            }
        }
        locationFreshnessRunnable = runnable
        locationFreshnessHandler.postDelayed(runnable, delayMillis)
    }

    private fun showFilterDialog(
        title: String,
        options: List<String>,
        selected: String,
        onSelected: (String) -> Unit
    ) {

        val selectedIndex = options.indexOf(selected)

        AlertDialog.Builder(this)
            .setTitle(title)
            .setSingleChoiceItems(
                options.toTypedArray(),
                selectedIndex
            ) { dialog, which ->

                onSelected(options[which])
                dialog.dismiss()

            }
            .setNegativeButton("Batal", null)
            .show()
    }

    private fun applyFilters() {

        syncLocationState()

        val keyword = search.text.toString().trim()

        val destinations = DestinationRepository.destinations
        val filtered = destinations.filter { item ->

            val matchPublished = item.statusPublikasi

            val matchSearch = DestinationSearch.matchesQuery(item, keyword)

            val matchWilayah =
                selectedWilayah == "Semua Wilayah" ||
                item.wilayah == selectedWilayah

            val matchKategori =
                selectedKategori == "Semua Kategori" ||
                item.kategori == selectedKategori

            val matchHarga =
                selectedHarga == "Semua Harga" ||
                item.harga == selectedHarga

            matchPublished &&
            matchSearch &&
            matchWilayah &&
            matchKategori &&
            matchHarga
        }

        val snapshot = TemporaryUserLocationState.get()
        val sorted = DestinationCatalogSorting.sort(
            filtered,
            selectedSortMode,
            snapshot?.point
        )
        val disclosure = DestinationDataPresentation.compactDisclosure(DestinationRepository.state.value)
        tvCount.text = "Menampilkan ${sorted.size} dari ${destinations.size} destinasi" +
            disclosure

        updateFilterInformation()
        updateSortControls()
        updateLocationInformation(snapshot)
        renderDestinations(sorted, snapshot != null)
    }

    private fun updateSortControls() {
        listOf(
            btnSortDefault to DestinationSortMode.DEFAULT,
            btnSortName to DestinationSortMode.NAME_ASC,
            btnSortNearest to DestinationSortMode.NEAREST
        ).forEach { (button, mode) ->
            val selected = selectedSortMode == mode
            button.isSelected = selected
            button.setTextColor(ContextCompat.getColor(
                this,
                if (selected) R.color.cocoa_dark else R.color.cocoa
            ))
            button.setBackgroundResource(if (selected) R.drawable.bg_category_icon else R.drawable.bg_card)
        }
    }

    private fun updateLocationInformation(snapshot: TemporaryUserLocation?) {
        val state = when {
            locationState == CatalogLocationState.LOADING && locationRequest != null -> CatalogLocationState.LOADING
            !hasLocationPermission() -> if (locationState == CatalogLocationState.PERMISSION_SETTINGS ||
                locationState == CatalogLocationState.DENIED
            ) locationState else CatalogLocationState.NOT_ENABLED
            !isLocationEnabled() -> CatalogLocationState.SERVICES_DISABLED
            snapshot != null && !snapshot.isFresh(SystemClock.elapsedRealtimeNanos()) -> CatalogLocationState.STALE
            snapshot != null -> CatalogLocationState.AVAILABLE
            else -> locationState
        }
        locationState = state
        val statusRes = when (state) {
            CatalogLocationState.NOT_ENABLED -> R.string.catalog_location_unavailable
            CatalogLocationState.READY -> R.string.catalog_location_ready
            CatalogLocationState.LOADING -> R.string.catalog_location_loading
            CatalogLocationState.AVAILABLE -> R.string.catalog_location_available
            CatalogLocationState.STALE -> R.string.catalog_location_stale
            CatalogLocationState.DENIED -> R.string.catalog_location_denied
            CatalogLocationState.PERMISSION_SETTINGS -> R.string.catalog_location_denied
            CatalogLocationState.SERVICES_DISABLED -> R.string.catalog_location_services_disabled
            CatalogLocationState.UNAVAILABLE -> R.string.catalog_location_unavailable
        }
        locationStatus.text = buildString {
            append(getString(statusRes))
            snapshot?.areaName?.takeIf { state == CatalogLocationState.AVAILABLE || state == CatalogLocationState.STALE }
                ?.let { append(" Wilayah sekitar: ").append(it).append('.') }
            if (state == CatalogLocationState.LOADING && snapshot != null &&
                !snapshot.isFresh(SystemClock.elapsedRealtimeNanos())
            ) {
                append(" ").append(getString(R.string.catalog_location_stale))
            }
            if (selectedSortMode == DestinationSortMode.NEAREST && snapshot == null) {
                append(" ").append(getString(R.string.catalog_nearest_requires_location))
            }
        }
        val actionRes = when (state) {
            CatalogLocationState.PERMISSION_SETTINGS -> R.string.catalog_location_app_settings
            CatalogLocationState.SERVICES_DISABLED -> R.string.catalog_location_device_settings
            CatalogLocationState.READY, CatalogLocationState.AVAILABLE, CatalogLocationState.STALE -> R.string.catalog_location_refresh
            CatalogLocationState.LOADING -> R.string.location_action_loading
            else -> R.string.catalog_location_enable
        }
        locationAction.setText(actionRes)
        locationAction.isEnabled = state != CatalogLocationState.LOADING
    }

    private fun updateFilterInformation() {

        val active = mutableListOf<String>()

        if (selectedWilayah != "Semua Wilayah") {
            active.add(selectedWilayah)
        }

        if (selectedKategori != "Semua Kategori") {
            active.add(selectedKategori)
        }

        if (selectedHarga != "Semua Harga") {
            active.add(selectedHarga)
        }

        if (active.isEmpty()) {
            tvActive.text = "Belum ada filter yang dipilih"
            btnReset.visibility = View.GONE
        } else {
            tvActive.text = "Filter aktif: " + active.joinToString(" • ")
            btnReset.visibility = View.VISIBLE
        }

        btnWilayah.text =
            if (selectedWilayah == "Semua Wilayah")
                "Wilayah ▾"
            else "Wilayah ✓"

        btnKategori.text =
            if (selectedKategori == "Semua Kategori")
                "Kategori ▾"
            else "Kategori ✓"

        btnHarga.text =
            if (selectedHarga == "Semua Harga")
                "Harga ▾"
            else "Harga ✓"
    }

    private fun renderDestinations(
        items: List<DestinationDistance>,
        showUnavailableDistance: Boolean
    ) {

        container.removeAllViews()

        if (items.isEmpty()) {

            val emptyText = TextView(this).apply {
                text = "Destinasi tidak ditemukan.\nCoba ubah pencarian atau filter."
                textSize = 13f
                setTextColor(Color.parseColor("#897B72"))
                gravity = Gravity.CENTER
                setPadding(20, 50, 20, 50)
            }

            container.addView(emptyText)
            return
        }

        ResponsiveUi.renderResponsiveRows(
            this,
            container,
            items,
            ResponsiveUi.getListColumns(this),
            rowSpacingDp = 12,
            columnSpacingDp = 12
        ) { index, entry ->

            val item = entry.destination

            val card = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(dp(9), dp(9), dp(9), dp(9))
                background = resources.getDrawable(
                    R.drawable.bg_card,
                    theme
                )
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
                minimumHeight = dp(96)
            }
            ResponsiveUi.applyCardTouchFeedback(card)

            card.setOnClickListener {
                openDetail(item)
            }

            // FOTO DESTINASI (PLACEHOLDER)
            val photo = FrameLayout(this).apply {

                background = GradientDrawable().apply {
                    cornerRadius = dp(12).toFloat()
                    setColor(
                        if (index % 2 == 0)
                            Color.parseColor("#B77B65")
                        else
                            Color.parseColor("#E8D8C5")
                    )
                }

                clipToOutline = true
            }

            val photoParams = LinearLayout.LayoutParams(dp(112), dp(63)).apply {
                gravity = Gravity.CENTER_VERTICAL
            }

            card.addView(photo, photoParams)

            val photoLabel = TextView(this).apply {
                text = "FOTO WISATA"
                textSize = 9f
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
            }

            photo.addView(
                photoLabel,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
            )
            PublicDestinationPhotoUi.bindCard(this, photo, item, photoLabel)

            // INFORMASI DESTINASI
            val info = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), 0, 0, 0)
            }

            val infoParams = LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.MATCH_PARENT,
                1f
            )

            card.addView(info, infoParams)

            addInfoText(
                info,
                item.nama,
                14f,
                "#4C3933",
                true
            )

            addInfoText(
                info,
                item.wilayah,
                10f,
                "#897B72"
            )

            addInfoText(
                info,
                item.kategori,
                10f,
                "#B77B65"
            )

            addInfoText(
                info,
                item.harga,
                10f,
                "#6B5148"
            )

            val distanceText = entry.distanceMeters?.let(NearbyDistanceFormatter::format)
                ?: if (showUnavailableDistance || selectedSortMode == DestinationSortMode.NEAREST) {
                    getString(R.string.catalog_distance_missing)
                } else {
                    null
                }
            distanceText?.let {
                addInfoText(
                    info,
                    it,
                    10f,
                    "#6B5148",
                    bold = true
                )
            }

            card
        }
    }

    private fun addInfoText(
        parent: LinearLayout,
        value: String,
        size: Float,
        color: String,
        bold: Boolean = false
    ) {

        val text = TextView(this).apply {
            this.text = value
            textSize = size
            setTextColor(Color.parseColor(color))

            if (bold) {
                setTypeface(null, Typeface.BOLD)
            }

            maxLines = 1
        }

        val params = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        )

        params.bottomMargin = dp(4)

        parent.addView(text, params)
    }

    private fun setupNavigation() {

        findViewById<TextView>(R.id.navHome)
            .setOnClickListener {
                MenuNavigation.open(this, MainActivity::class.java)
            }

        findViewById<TextView>(R.id.navDestination)
            .setOnClickListener {
                scrollView.smoothScrollTo(0, 0)
            }

        findViewById<TextView>(R.id.navRegion)
            .setOnClickListener {
                MenuNavigation.open(this, WilayahActivity::class.java)
            }

        findViewById<TextView>(R.id.navCategory)
            .setOnClickListener {

                MenuNavigation.open(this, KategoriActivity::class.java)
            }

        findViewById<TextView>(R.id.navMore)
            .setOnClickListener {
                MenuNavigation.open(this, LainnyaActivity::class.java)
            }
    }

    private fun openDetail(item: Destination) {

        val intent = Intent(
            this,
            DetailWisataActivity::class.java
        )

        intent.putExtra(
            DetailWisataActivity.EXTRA_DESTINATION_ID,
            item.id
        )

        startActivity(intent)
        ResponsiveUi.applyPageTransition(this)
    }

    private fun dp(value: Int): Int {
        return (value * resources.displayMetrics.density).toInt()
    }
}
