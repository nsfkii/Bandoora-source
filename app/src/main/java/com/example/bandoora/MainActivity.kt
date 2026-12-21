package com.example.bandoora

import android.Manifest
import android.content.ActivityNotFoundException
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.GradientDrawable
import android.location.Location
import android.location.LocationManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var favoritesShortcut: TextView
    private lateinit var notificationsShortcut: View
    private lateinit var notificationBadge: TextView
    private lateinit var mainScroll: ScrollView
    private lateinit var searchField: EditText
    private lateinit var searchResults: LinearLayout
    private lateinit var locationStatus: TextView
    private lateinit var locationDescription: TextView
    private lateinit var locationAction: ImageButton
    private lateinit var nearbyStatus: TextView
    private lateinit var nearbyScroll: HorizontalScrollView
    private lateinit var nearbyCards: LinearLayout
    private lateinit var featuredSectionHeader: View
    private lateinit var featuredScroll: HorizontalScrollView
    private lateinit var featuredCards: LinearLayout
    private lateinit var exploreMapButton: View
    private var destinationDataBanner: View? = null
    private var mapLaunchInProgress = false
    private var adminPreviewCheckInFlight = false
    private val locationProvider by lazy { UserLocationProvider(applicationContext) }
    private val pushPermissionLauncher = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (UserSession.isAdmin(this)) return@registerForActivityResult
        if (granted) {
            PushNotificationManager.setEnabled(this, true)
            PushNotificationManager.requestTokenAndSync(this)
        } else {
            PushNotificationManager.setEnabled(this, false)
            Snackbar.make(mainScroll, R.string.notification_push_permission_denied, Snackbar.LENGTH_LONG).show()
        }
    }
    private val locationExpiryHandler = Handler(Looper.getMainLooper())
    private val adminPreviewExecutor = java.util.concurrent.Executors.newSingleThreadExecutor()
    private var locationExpiryRunnable: Runnable? = null
    private var locationRequest: UserLocationProvider.RequestHandle? = null
    private var locationRequestGeneration = 0
    private var hasRequestedLocationPermissionBefore = false
    private var permissionRequestWasRetry = false
    private var authSuccessEventConsumed = false
    private var locationUiState = LocationUiState.NOT_ENABLED

    private enum class LocationUiState {
        NOT_ENABLED, READY, LOADING, AVAILABLE, STALE, DENIED, PERMISSION_SETTINGS,
        SERVICES_DISABLED, UNAVAILABLE
    }

    companion object {
        private const val LOCATION_LOG_TAG = "BandooraLocation"
        private const val STATE_HOME_QUERY = "state_home_query"
        private const val STATE_LOCATION_PERMISSION_REQUESTED = "state_location_permission_requested"
        private const val STATE_LOCATION_PERMISSION_RETRY = "state_location_permission_retry"
        private const val STATE_AUTH_SUCCESS_EVENT_CONSUMED = "state_auth_success_event_consumed"
        const val EXTRA_AUTH_SUCCESS_EVENT = "extra_auth_success_event"
        const val AUTH_SUCCESS_LOGIN = "login_success"
        const val AUTH_SUCCESS_REGISTER = "register_success"
        const val AUTH_SUCCESS_LOGOUT = "logout_success"
        const val AUTH_LOGOUT_LOCAL_ONLY = "logout_local_only"
    }

    private val locationPermissionLauncher = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        val granted = result[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            result[Manifest.permission.ACCESS_COARSE_LOCATION] == true
        if (granted) {
            beginLocationRequest()
        } else {
            clearCurrentLocation()
            val canAskAgain = shouldShowRequestPermissionRationale(Manifest.permission.ACCESS_FINE_LOCATION) ||
                shouldShowRequestPermissionRationale(Manifest.permission.ACCESS_COARSE_LOCATION)
            locationUiState = if (!canAskAgain && permissionRequestWasRetry) {
                LocationUiState.PERMISSION_SETTINGS
            } else {
                LocationUiState.DENIED
            }
            renderLocationState()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ResponsiveUi.configureMenuTransitions(this)

        setContentView(R.layout.activity_main)
        mainScroll = findViewById(R.id.mainScroll)
        featuredSectionHeader = findViewById(R.id.featuredSectionHeader)
        featuredScroll = findViewById(R.id.featuredScroll)
        featuredCards = findViewById(R.id.featuredCards)
        destinationDataBanner = findViewById(R.id.homeDestinationDataIndicator)
        bindDestinationRetry(
            findViewById(R.id.btnDestinationDataRetry),
            findViewById(R.id.pbDestinationDataRetry),
            destinationDataBanner!!
        )
        searchField = findViewById(R.id.etSearch)
        searchResults = findViewById(R.id.homeSearchResults)
        locationStatus = findViewById(R.id.tvLocationStatus)
        locationDescription = findViewById(R.id.tvLocationDescription)
        locationAction = findViewById<ImageButton>(R.id.btnLocationAction)
        nearbyStatus = findViewById(R.id.tvNearbyState)
        nearbyScroll = findViewById(R.id.nearbyScroll)
        nearbyCards = findViewById(R.id.nearbyCards)
        exploreMapButton = findViewById(R.id.btnExploreMap)
        exploreMapButton.setOnClickListener { openMap() }
        ResponsiveUi.applyCardTouchFeedback(exploreMapButton)
        ResponsiveUi.applyEdgeToEdgeWithBottomNav(
            this,
            mainScroll,
            findViewById(R.id.bottomNav)
        )
        findViewById<View>(R.id.adminPublicPreviewBanner).visibility = View.GONE
        findViewById<View>(R.id.btnReturnAdminDashboard).setOnClickListener { returnToAdminDashboard() }

        searchField.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit

            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                renderSearchSuggestions(s?.toString().orEmpty())
            }

            override fun afterTextChanged(s: Editable?) = Unit
        })
        searchField.setOnFocusChangeListener { _, hasFocus ->
            if (hasFocus && searchField.text.isNullOrBlank()) renderSearchSuggestions("")
            else if (searchField.text.isNullOrBlank()) searchResults.visibility = View.GONE
        }

        if (savedInstanceState != null) {
            val query = savedInstanceState.getString(STATE_HOME_QUERY).orEmpty()
            searchField.setText(query)
            searchField.setSelection(searchField.text.length)
            renderSearchSuggestions(query)
        }

        searchField.setOnEditorActionListener { _, actionId, event ->
            val isSearchAction = actionId == EditorInfo.IME_ACTION_SEARCH ||
                actionId == EditorInfo.IME_ACTION_DONE ||
                (event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)
            if (isSearchAction) {
                val query = searchField.text.toString().trim()
                openCatalogSearch(query)
                true
            } else {
                false
            }
        }

        // Menu Beranda (scroll ke atas)
        findViewById<LinearLayout>(R.id.navHome)
            .setOnClickListener {
                mainScroll.smoothScrollTo(0, 0)
            }

        // Menu Destinasi
        findViewById<LinearLayout>(R.id.navDestination)
            .setOnClickListener {
                MenuNavigation.open(this, DestinasiActivity::class.java)
            }

        // Lihat semua destinasi unggulan
        findViewById<TextView>(R.id.tvSeeFeatured)
            .setOnClickListener {
                MenuNavigation.open(this, DestinasiActivity::class.java) {
                    putExtra(DestinasiActivity.EXTRA_INITIAL_QUERY, "")
                }
            }

        findViewById<TextView>(R.id.btnSeeAllNearby).setOnClickListener {
            MenuNavigation.open(this, DestinasiActivity::class.java) {
                putExtra(DestinasiActivity.EXTRA_INITIAL_QUERY, "")
                putExtra(DestinasiActivity.EXTRA_RESET_FILTERS, true)
                putExtra(DestinasiActivity.EXTRA_SORT_MODE, DestinationSortMode.NEAREST.name)
            }
        }

        bindRegionCard(R.id.cardRegionKotaBandung, "Kota Bandung", "kota-bandung")
        bindRegionCard(
            R.id.cardRegionKabupatenBandung,
            "Kabupaten Bandung",
            "kabupaten-bandung"
        )
        bindRegionCard(
            R.id.cardRegionKabupatenBandungBarat,
            "Kabupaten Bandung Barat",
            "kabupaten-bandung-barat"
        )
        bindRegionCard(R.id.cardRegionKotaCimahi, "Kota Cimahi", "kota-cimahi")

        bindCategoryCard(R.id.cardCategoryAlam, "Alam", "alam")
        bindCategoryCard(R.id.cardCategoryKeluarga, "Keluarga", "keluarga")
        bindCategoryCard(R.id.cardCategoryEdukasi, "Edukasi", "edukasi")
        bindCategoryCard(R.id.cardCategorySejarah, "Sejarah", "sejarah")
        bindCategoryCard(R.id.cardCategoryRekreasi, "Rekreasi", "rekreasi")
        bindCategoryCard(R.id.cardCategoryKuliner, "Kuliner", "kuliner")

        listOf(R.id.cardLatestAlunAlunCimahi, R.id.cardLatestGreatAsiaAfrica,
            R.id.cardLatestTamanHutanRaya, R.id.cardLatestSituPatenggang).forEach(::bindDestinationCard)

        // Navigasi
        findViewById<LinearLayout>(R.id.navRegion)
            .setOnClickListener {
                MenuNavigation.open(this, WilayahActivity::class.java)
            }

        findViewById<LinearLayout>(R.id.navCategory)
            .setOnClickListener {
                MenuNavigation.open(this, KategoriActivity::class.java)
            }

        findViewById<LinearLayout>(R.id.navMore)
            .setOnClickListener {
                MenuNavigation.open(this, LainnyaActivity::class.java)
            }

        favoritesShortcut = findViewById(R.id.btnOpenFavorites)
        favoritesShortcut.setOnClickListener {
            if (UserSession.isAdmin(this)) return@setOnClickListener

            startActivity(Intent(this, FavoritActivity::class.java))
            ResponsiveUi.applyPageTransition(this)
        }
        notificationsShortcut = findViewById(R.id.btnOpenNotifications)
        notificationBadge = findViewById(R.id.tvNotificationUnreadBadge)
        notificationsShortcut.setOnClickListener {
            if (UserSession.isAdmin(this) && !UserSession.isAdminPublicPreviewActive(this)) return@setOnClickListener
            startActivity(Intent(this, NotificationActivity::class.java))
            ResponsiveUi.applyPageTransition(this)
        }

        locationAction.setOnClickListener { onLocationAction() }
        ResponsiveUi.applyCardTouchFeedback(locationAction)
        if (savedInstanceState != null) {
            hasRequestedLocationPermissionBefore = savedInstanceState.getBoolean(
                STATE_LOCATION_PERMISSION_REQUESTED, false
            )
            permissionRequestWasRetry = savedInstanceState.getBoolean(
                STATE_LOCATION_PERMISSION_RETRY, false
            )
            authSuccessEventConsumed = savedInstanceState.getBoolean(
                STATE_AUTH_SUCCESS_EVENT_CONSUMED, true
            )
        }
        refreshLocationUiAfterResume = true
        renderLocationState()
        consumeAuthenticationSuccessEvent(savedInstanceState)
        observeDestinationData { state ->
            destinationDataBanner?.renderHomeDestinationDataState(state)
            renderDestinationHighlights()
            renderSearchSuggestions(searchField.text?.toString().orEmpty())
            renderNearbySection()
        }

    }

    private var refreshLocationUiAfterResume = false

    override fun onResume() {
        super.onResume()
        FavoriteCloudSyncCoordinator.enqueue(this)
        PushNotificationManager.ensureChannel(this)
        val permissionFlowHandled = maybeRequestFirstHomePushPermission()
        if (!permissionFlowHandled) PushNotificationManager.syncStoredSubscription(this)
        refreshNotificationBadge()
        verifyAdminPreviewRequest()
        refreshPublicDestinations()
        mapLaunchInProgress = false
        if (::exploreMapButton.isInitialized) exploreMapButton.isEnabled = true
        if (::favoritesShortcut.isInitialized) {
            favoritesShortcut.visibility = if (UserSession.isAdmin(this)) {
                View.GONE
            } else {
                View.VISIBLE
            }
        }
        if (::notificationsShortcut.isInitialized) {
            notificationsShortcut.visibility = if (UserSession.isAdmin(this) && !UserSession.isAdminPublicPreviewActive(this)) View.GONE else View.VISIBLE
        }
        if (refreshLocationUiAfterResume && ::locationAction.isInitialized) {
            refreshLocationUiAfterResume = false
            val permissionGranted = hasLocationPermission()
            if (!permissionGranted) {
                locationRequestGeneration++
                locationRequest?.cancel()
                locationRequest = null
                clearCurrentLocation()
                locationUiState = when (locationUiState) {
                    LocationUiState.AVAILABLE, LocationUiState.STALE,
                    LocationUiState.READY, LocationUiState.LOADING ->
                        LocationUiState.NOT_ENABLED
                    else -> locationUiState
                }
            } else if (!isLocationEnabled()) {
                locationRequestGeneration++
                locationRequest?.cancel()
                locationRequest = null
                clearCurrentLocation()
                locationUiState = LocationUiState.SERVICES_DISABLED
            } else if (locationUiState == LocationUiState.LOADING && locationRequest != null) {
                // Keep the foreground request's loading state while the Activity resumes.
            } else if (TemporaryUserLocationState.get() != null) {
                val snapshot = TemporaryUserLocationState.get()!!
                locationAreaName = snapshot.areaName
                locationUiState = if (snapshot.isFresh(SystemClock.elapsedRealtimeNanos())) {
                    LocationUiState.AVAILABLE
                } else {
                    LocationUiState.STALE
                }
                scheduleLocationExpiry(snapshot, locationRequestGeneration)
            } else if (locationUiState == LocationUiState.PERMISSION_SETTINGS ||
                locationUiState == LocationUiState.NOT_ENABLED || locationUiState == LocationUiState.DENIED ||
                locationUiState == LocationUiState.SERVICES_DISABLED
            ) {
                locationUiState = if (isLocationEnabled()) LocationUiState.READY
                else LocationUiState.SERVICES_DISABLED
            }
            renderLocationState()
        }
    }

    /** Returns true when this resume launched the dialog or started its opt-in sync. */
    private fun maybeRequestFirstHomePushPermission(): Boolean {
        val role = UserSession.getRole(this)
        val adminPreview = UserSession.isAdminPublicPreviewActive(this)
        val granted = ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        val alreadyAttempted = PushNotificationManager.firstHomePermissionAttempted(this)
        if (!NotificationPermissionPolicy.shouldRequestOnFirstHome(role, adminPreview, granted, alreadyAttempted)) {
            // Preserve an existing in-app opt-out even when Android permission was previously granted.
            if (granted && !alreadyAttempted) {
                PushNotificationManager.markFirstHomePermissionHandled(this)
                if (!PushNotificationManager.hasOwnerPreference(this)) {
                    PushNotificationManager.setEnabled(this, true)
                    PushNotificationManager.requestTokenAndSync(this)
                    return true
                }
            }
            return false
        }
        if (!PushNotificationManager.claimFirstHomePermissionPrompt(this)) return false
        pushPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        return true
    }

    private fun refreshNotificationBadge() {
        if (!::notificationBadge.isInitialized) return
        lifecycleScope.launch {
            val result = NotificationRepository().fetch(this@MainActivity)
            val events = (result as? NotificationFeedRead.Ready)?.events.orEmpty()
            val count = NotificationReadStateStore.unreadCount(this@MainActivity, events)
            val label = NotificationEventPolicy.badgeLabel(count)
            notificationBadge.visibility = if (label == null) View.GONE else View.VISIBLE
            notificationBadge.text = label.orEmpty()
        }
    }

    private fun openMap() {
        if (mapLaunchInProgress) return
        mapLaunchInProgress = true
        exploreMapButton.isEnabled = false
        try {
            startActivity(Intent(this, MapActivity::class.java))
            ResponsiveUi.applyPageTransition(this)
        } catch (error: Exception) {
            mapLaunchInProgress = false
            exploreMapButton.isEnabled = true
            throw error
        }
    }

    override fun onPause() {
        refreshLocationUiAfterResume = true
        super.onPause()
    }

    override fun onStop() {
        if (locationUiState == LocationUiState.LOADING) {
            locationRequestGeneration++
            locationRequest?.cancel()
            locationRequest = null
            locationUiState = if (TemporaryUserLocationState.get() != null) LocationUiState.STALE
                else LocationUiState.UNAVAILABLE
            if (::locationAction.isInitialized && !isFinishing) renderLocationState()
        }
        super.onStop()
    }

    override fun onDestroy() {
        adminPreviewExecutor.shutdownNow()
        locationExpiryRunnable?.let(locationExpiryHandler::removeCallbacks)
        locationExpiryRunnable = null
        if (locationUiState == LocationUiState.LOADING) {
            locationRequestGeneration++
            locationRequest?.cancel()
            locationRequest = null
        }
        super.onDestroy()
    }

    private fun bindDestinationCard(viewId: Int) = bindDestinationCard(findViewById(viewId))

    private fun bindDestinationCard(card: View) {
        card.apply {
            ResponsiveUi.applyCardTouchFeedback(this)
            setOnClickListener {
                val destination = DestinationRepository.findPublicById(tag as? String)

                if (destination == null) {
                    Toast.makeText(
                        this@MainActivity,
                        "Destinasi belum tersedia.",
                        Toast.LENGTH_SHORT
                    ).show()
                    return@setOnClickListener
                }

                startActivity(
                    Intent(this@MainActivity, DetailWisataActivity::class.java)
                        .putExtra(DetailWisataActivity.EXTRA_DESTINATION_ID, destination.id)
                )
                ResponsiveUi.applyPageTransition(this@MainActivity)
            }
        }
    }

    private fun renderDestinationHighlights() {
        bindHomeReferencePhotos()
        val previousScroll = featuredScroll.scrollX
        val anchorId = (0 until featuredCards.childCount)
            .map(featuredCards::getChildAt)
            .firstOrNull { it.right > previousScroll }
            ?.tag as? String
        val featured = DestinationOrdering.featuredCarousel(DestinationRepository.destinations)
        val hasFeatured = featured.isNotEmpty()
        featuredSectionHeader.visibility = if (hasFeatured) View.VISIBLE else View.GONE
        featuredScroll.visibility = if (hasFeatured) View.VISIBLE else View.GONE
        featuredCards.removeAllViews()

        val tablet = resources.configuration.smallestScreenWidthDp >= 600
        val cardWidth = dp(if (tablet) 340 else 290)
        val cardSpacing = dp(if (tablet) 14 else 12)
        featured.forEachIndexed { index, destination ->
            val card = createFeaturedCard(destination, index + 1, tablet)
            val params = LinearLayout.LayoutParams(cardWidth, LinearLayout.LayoutParams.MATCH_PARENT).apply {
                marginEnd = if (index == featured.lastIndex) 0 else cardSpacing
            }
            featuredCards.addView(card, params)
            bindDestinationCard(card)
        }
        featuredScroll.post {
            val anchorIndex = featured.indexOfFirst { it.id == anchorId }
            val target = if (anchorIndex >= 0) anchorIndex * (cardWidth + cardSpacing) else 0
            featuredScroll.scrollTo(target, 0)
        }

        val latestIds = listOf(R.id.cardLatestAlunAlunCimahi, R.id.cardLatestGreatAsiaAfrica,
            R.id.cardLatestTamanHutanRaya, R.id.cardLatestSituPatenggang)
        latestIds.forEachIndexed { index, viewId ->
            val card = findViewById<View>(viewId)
            val item = DestinationRepository.latest(4).getOrNull(index)
            card.visibility = if (item == null) View.GONE else View.VISIBLE
            card.tag = item?.id
            if (item != null && card is LinearLayout) {
                (card.getChildAt(1) as? TextView)?.text = item.nama
                (card.getChildAt(2) as? TextView)?.text = item.wilayah
                (card.getChildAt(0) as? android.widget.FrameLayout)?.let {
                    PublicDestinationPhotoUi.bindCard(this, it, item)
                    PublicDestinationPhotoUi.setAspectRatio(it, 4f / 3f)
                }
            }
        }
    }

    private fun createFeaturedCard(destination: Destination, order: Int, tablet: Boolean): android.widget.FrameLayout {
        val card = android.widget.FrameLayout(this).apply {
            setBackgroundResource(R.drawable.bg_photo_featured)
            clipToOutline = true
            tag = destination.id
            contentDescription = "Buka ${destination.nama}, destinasi unggulan urutan $order"
        }
        val fallback = TextView(this).apply {
            text = "FOTO WISATA"
            gravity = android.view.Gravity.CENTER
            setTextColor(getColor(R.color.text_secondary))
            textSize = 11f
            contentDescription = "Foto ${destination.nama} belum tersedia"
        }
        card.addView(fallback, android.widget.FrameLayout.LayoutParams(-1, -1))
        PublicDestinationPhotoUi.bindCard(this, card, destination, fallback, "FOTO WISATA")

        val scrim = View(this).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.BOTTOM_TOP,
                intArrayOf(getColor(R.color.cocoa_dark), android.graphics.Color.TRANSPARENT)
            )
        }
        card.addView(scrim, android.widget.FrameLayout.LayoutParams(-1, -1))

        val labels = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = android.view.Gravity.BOTTOM
            val horizontalPadding = dp(if (tablet) 18 else 17)
            setPadding(horizontalPadding, dp(16), horizontalPadding, dp(if (tablet) 18 else 17))
        }
        labels.addView(TextView(this).apply {
            text = "DESTINASI UNGGULAN $order"
            setTextColor(android.graphics.Color.WHITE)
            textSize = if (tablet) 10f else 9f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        })
        labels.addView(TextView(this).apply {
            text = destination.nama
            setTextColor(android.graphics.Color.WHITE)
            textSize = if (tablet) 22f else 21f
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(0, dp(5), 0, 0)
        })
        labels.addView(TextView(this).apply {
            text = "${destination.wilayah} - ${destination.kategori}"
            setTextColor(android.graphics.Color.WHITE)
            textSize = if (tablet) 12f else 11f
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(0, dp(3), 0, 0)
        })
        card.addView(labels, android.widget.FrameLayout.LayoutParams(-1, -2, android.view.Gravity.BOTTOM))
        return card
    }
    private fun bindRegionCard(viewId: Int, region: String, ownerCode: String) {
        findViewById<View>(viewId).apply {
            bindHomeReferencePhoto(this, PublicReferencePhotoPolicy.REGION, ownerCode, 16f / 9f)
            ResponsiveUi.applyCardTouchFeedback(this)
            setOnClickListener {
                MenuNavigation.open(this@MainActivity, WilayahActivity::class.java) {
                    putExtra(WilayahActivity.EXTRA_INITIAL_REGION, region)
                }
            }
        }
    }

    private fun bindCategoryCard(viewId: Int, category: String, ownerCode: String) {
        findViewById<View>(viewId).apply {
            bindHomeReferencePhoto(this, PublicReferencePhotoPolicy.CATEGORY, ownerCode, 1f)
            ResponsiveUi.applyCardTouchFeedback(this)
            setOnClickListener {
                MenuNavigation.open(this@MainActivity, KategoriActivity::class.java) {
                    putExtra(KategoriActivity.EXTRA_INITIAL_CATEGORY, category)
                }
            }
        }
    }

    private fun bindHomeReferencePhotos() {
        listOf(
            Triple(R.id.cardRegionKotaBandung, PublicReferencePhotoPolicy.REGION, "kota-bandung"),
            Triple(R.id.cardRegionKabupatenBandung, PublicReferencePhotoPolicy.REGION, "kabupaten-bandung"),
            Triple(R.id.cardRegionKabupatenBandungBarat, PublicReferencePhotoPolicy.REGION, "kabupaten-bandung-barat"),
            Triple(R.id.cardRegionKotaCimahi, PublicReferencePhotoPolicy.REGION, "kota-cimahi"),
            Triple(R.id.cardCategoryAlam, PublicReferencePhotoPolicy.CATEGORY, "alam"),
            Triple(R.id.cardCategoryKeluarga, PublicReferencePhotoPolicy.CATEGORY, "keluarga"),
            Triple(R.id.cardCategoryEdukasi, PublicReferencePhotoPolicy.CATEGORY, "edukasi"),
            Triple(R.id.cardCategorySejarah, PublicReferencePhotoPolicy.CATEGORY, "sejarah"),
            Triple(R.id.cardCategoryRekreasi, PublicReferencePhotoPolicy.CATEGORY, "rekreasi"),
            Triple(R.id.cardCategoryKuliner, PublicReferencePhotoPolicy.CATEGORY, "kuliner")
        ).forEach { (id, type, code) ->
            val root = findViewById<View>(id)
            bindHomeReferencePhoto(root, type, code, if (type == PublicReferencePhotoPolicy.REGION) 16f / 9f else 1f)
        }
    }

    private fun bindHomeReferencePhoto(view: View, type: String, code: String, ratio: Float) {
        val root = view as? android.view.ViewGroup ?: return
        if (type == PublicReferencePhotoPolicy.REGION) {
            (root.getChildAt(0) as? android.widget.FrameLayout)?.let { frame ->
                PublicReferencePhotoUi.bind(this, frame, type, code, widthOverHeight = ratio)
            }
            return
        }
        val frame = when (val first = root.getChildAt(0)) {
            is android.widget.FrameLayout -> first
            is TextView -> {
                val index = root.indexOfChild(first)
                val originalParams = first.layoutParams
                val previousBackground = first.background
                first.background = null
                root.removeView(first)
                android.widget.FrameLayout(this).apply {
                    background = previousBackground
                    clipToOutline = true
                    addView(first, android.widget.FrameLayout.LayoutParams(-1, -1))
                    setTag(R.id.public_reference_photo_fallback, first)
                    root.addView(this, index, originalParams)
                }
            }
            else -> return
        }
        PublicReferencePhotoUi.bind(
            this, frame, type, code,
            frame.getTag(R.id.public_reference_photo_fallback) as? View,
            ratio
        )
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        verifyAdminPreviewRequest()
    }

    private fun verifyAdminPreviewRequest() {
        val banner = findViewById<View>(R.id.adminPublicPreviewBanner) ?: return
        if (!UserSession.isAdminPublicPreviewActive(this)) {
            banner.visibility = View.GONE
            return
        }
        if (adminPreviewCheckInFlight) return
        adminPreviewCheckInFlight = true
        val expectedAdminId = UserSession.getUserId(this)
        adminPreviewExecutor.execute {
            val check = runCatching { kotlinx.coroutines.runBlocking { AuthRepository.verifyAdminAccess() } }
                .getOrElse { AdminAccessVerification.TemporarilyUnavailable }
            runOnUiThread {
                adminPreviewCheckInFlight = false
                if (isFinishing || isDestroyed) return@runOnUiThread
                when (check) {
                    is AdminAccessVerification.Verified -> {
                        if (check.identity.id == expectedAdminId && UserSession.isAdminPublicPreviewActive(this)) {
                            banner.visibility = View.VISIBLE
                        } else {
                            UserSession.clearAdminPublicPreview(this)
                            banner.visibility = View.GONE
                        }
                    }
                    AdminAccessVerification.Denied -> {
                        UserSession.clearAdminPublicPreview(this)
                        banner.visibility = View.GONE
                    }
                    AdminAccessVerification.TemporarilyUnavailable -> {
                        // Preview is public navigation context. The dashboard itself re-verifies before showing data.
                        banner.visibility = View.VISIBLE
                    }
                }
                if (::favoritesShortcut.isInitialized) {
                    favoritesShortcut.visibility = if (UserSession.isAdmin(this)) View.GONE else View.VISIBLE
                }
                if (::notificationsShortcut.isInitialized) {
                    notificationsShortcut.visibility = if (UserSession.isAdmin(this) && !UserSession.isAdminPublicPreviewActive(this)) View.GONE else View.VISIBLE
                }
            }
        }
    }

    private fun returnToAdminDashboard() {
        if (UserSession.adminPreviewReturnLanding(this) != AdminDashboardPolicy.Landing.ADMIN_DASHBOARD) return
        UserSession.clearAdminPublicPreview(this)
        startActivity(Intent(this, AdminDashboardActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        })
        finish()
        ResponsiveUi.applyTabTransition(this)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString(STATE_HOME_QUERY, searchField.text.toString())
        outState.putBoolean(STATE_AUTH_SUCCESS_EVENT_CONSUMED, authSuccessEventConsumed)
        outState.putBoolean(STATE_LOCATION_PERMISSION_REQUESTED, hasRequestedLocationPermissionBefore)
        outState.putBoolean(STATE_LOCATION_PERMISSION_RETRY, permissionRequestWasRetry)
        super.onSaveInstanceState(outState)
    }

    private fun consumeAuthenticationSuccessEvent(savedInstanceState: Bundle?) {
        if (savedInstanceState != null || authSuccessEventConsumed) {
            intent.removeExtra(EXTRA_AUTH_SUCCESS_EVENT)
            return
        }

        val authEvent = intent.getStringExtra(EXTRA_AUTH_SUCCESS_EVENT)
        val message = when (authEvent) {
            AUTH_SUCCESS_LOGIN -> getString(R.string.auth_login_success)
            AUTH_SUCCESS_REGISTER -> getString(R.string.auth_register_success)
            AUTH_SUCCESS_LOGOUT -> getString(R.string.auth_logout_success)
            AUTH_LOGOUT_LOCAL_ONLY -> getString(R.string.auth_logout_local_only)
            else -> null
        }
        intent.removeExtra(EXTRA_AUTH_SUCCESS_EVENT)
        if (message == null) return

        authSuccessEventConsumed = true
        mainScroll.post {
            if (isFinishing || isDestroyed) return@post
            Snackbar.make(mainScroll, message, Snackbar.LENGTH_SHORT)
                .setAnchorView(findViewById(R.id.bottomNav))
                .setBackgroundTint(ContextCompat.getColor(this, R.color.cocoa_dark))
                .setTextColor(ContextCompat.getColor(this, R.color.white))
                .show()
        }
        if (authEvent == AUTH_SUCCESS_LOGIN || authEvent == AUTH_SUCCESS_REGISTER) {
            mainScroll.postDelayed({ promptGuestFavoriteMergeIfNeeded() }, 350L)
        }
    }

    private fun promptGuestFavoriteMergeIfNeeded() {
        if (isFinishing || isDestroyed || !UserSession.isUser(this)) return
        lifecycleScope.launch {
            val identity = AuthRepository.restoreSession() ?: return@launch
            if (identity.role != "USER" || identity.id != UserSession.getUserId(this@MainActivity)) return@launch
            val guestIds = FavoriteRepository.guestFavoritesForConfirmedUser(this@MainActivity, identity)
            if (guestIds.isEmpty() || isFinishing || isDestroyed) return@launch
            AlertDialog.Builder(this@MainActivity)
                .setTitle("Favorit Guest tersimpan")
                .setMessage("Salin ${guestIds.size} favorit Guest ke akun ini? Favorit Guest tetap tersimpan dan tidak akan dihapus.")
                .setPositiveButton("Salin ke akun") { _, _ ->
                    lifecycleScope.launch {
                        val result = FavoriteCloudSyncCoordinator.mergeGuestFavoritesAfterConfirmation(this@MainActivity, identity)
                        val text = when (result) {
                            FavoriteCloudSyncResult.SYNCED -> "Favorit berhasil disinkronkan ke akun. Favorit Guest tetap tersimpan."
                            FavoriteCloudSyncResult.PARTIAL -> "Sebagian favorit belum tersinkron. Salinan lokal tetap tersimpan dan akan dicoba lagi."
                            FavoriteCloudSyncResult.UNAVAILABLE -> "Koneksi belum tersedia. Favorit Guest tetap tersimpan; coba lagi nanti."
                            FavoriteCloudSyncResult.UNAUTHORIZED, FavoriteCloudSyncResult.NOT_CONFIGURED -> "Akun belum dapat diverifikasi. Favorit Guest tetap tersimpan."
                        }
                        Snackbar.make(mainScroll, text, Snackbar.LENGTH_LONG)
                            .setAnchorView(findViewById(R.id.bottomNav))
                            .setBackgroundTint(ContextCompat.getColor(this@MainActivity, R.color.cocoa_dark))
                            .setTextColor(ContextCompat.getColor(this@MainActivity, R.color.white))
                            .show()
                    }
                }
                .setNegativeButton("Nanti", null)
                .show()
        }
    }

    private var locationAreaName: String? = null

    private fun onLocationAction() {
        when (locationUiState) {
            LocationUiState.PERMISSION_SETTINGS -> openSettings(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))
            )
            LocationUiState.SERVICES_DISABLED -> openSettings(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
            else -> {
                if (!hasLocationPermission()) {
                    permissionRequestWasRetry = hasRequestedLocationPermissionBefore
                    hasRequestedLocationPermissionBefore = true
                    locationPermissionLauncher.launch(arrayOf(
                        Manifest.permission.ACCESS_COARSE_LOCATION,
                        Manifest.permission.ACCESS_FINE_LOCATION
                    ))
                } else {
                    beginLocationRequest()
                }
            }
        }
    }

    private fun beginLocationRequest() {
        if (!hasLocationPermission()) {
            clearCurrentLocation()
            locationUiState = LocationUiState.DENIED
            renderLocationState()
            return
        }
        if (!isLocationEnabled()) {
            clearCurrentLocation()
            locationUiState = LocationUiState.SERVICES_DISABLED
            renderLocationState()
            return
        }
        locationRequestGeneration++
        val requestId = locationRequestGeneration
        locationRequest?.cancel()
        locationExpiryRunnable?.let(locationExpiryHandler::removeCallbacks)
        locationExpiryRunnable = null
        locationUiState = LocationUiState.LOADING
        renderLocationState()
        val preferPrecise = ContextCompat.checkSelfPermission(
            this, Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        if (BuildConfig.DEBUG) Log.d(LOCATION_LOG_TAG, "Location refresh requested; precise permission=$preferPrecise")
        locationRequest = locationProvider.requestCurrentLocation(preferPrecise) { result ->
            if (requestId != locationRequestGeneration || isFinishing || isDestroyed) return@requestCurrentLocation
            locationRequest = null
            when (result) {
                is UserLocationResult.Available -> {
                    if (!isFreshLocation(result.location)) {
                    val fixAge = LocationFreshness.ageNanos(
                        result.location.elapsedRealtimeNanos,
                        SystemClock.elapsedRealtimeNanos()
                    )
                    if (BuildConfig.DEBUG) Log.d(LOCATION_LOG_TAG, "Received fix rejected by freshness policy; ageNanos=$fixAge")
                        locationUiState = if (TemporaryUserLocationState.get() != null) {
                            LocationUiState.STALE
                        } else {
                            LocationUiState.UNAVAILABLE
                        }
                        renderLocationState()
                        return@requestCurrentLocation
                    }
                    val snapshot = TemporaryUserLocation(
                        point = GeoPoint(result.location.latitude, result.location.longitude),
                        fixElapsedRealtimeNanos = result.location.elapsedRealtimeNanos,
                        permissionPrecision = if (preferPrecise) {
                            TemporaryUserLocation.PermissionPrecision.PRECISE
                        } else {
                            TemporaryUserLocation.PermissionPrecision.APPROXIMATE
                        }
                    )
                    TemporaryUserLocationState.set(snapshot)
                    locationAreaName = snapshot.areaName
                    locationUiState = LocationUiState.AVAILABLE
                    if (BuildConfig.DEBUG) Log.d(LOCATION_LOG_TAG, "Valid fresh location fix accepted")
                    scheduleLocationExpiry(snapshot, requestId)
                    renderLocationState()
                    locationProvider.reverseGeocode(result.location) { areaName ->
                        if (requestId == locationRequestGeneration &&
                            TemporaryUserLocationState.get()?.fixElapsedRealtimeNanos == snapshot.fixElapsedRealtimeNanos
                        ) {
                            TemporaryUserLocationState.updateAreaName(snapshot.fixElapsedRealtimeNanos, areaName)
                            locationAreaName = TemporaryUserLocationState.get()?.areaName
                            renderLocationState()
                        }
                    }
                }
                is UserLocationResult.Unavailable -> {
                    locationUiState = when (result.reason) {
                        UserLocationResult.Reason.PERMISSION_REVOKED -> {
                            clearCurrentLocation()
                            LocationUiState.DENIED
                        }
                        UserLocationResult.Reason.SERVICES_DISABLED -> {
                            clearCurrentLocation()
                            LocationUiState.SERVICES_DISABLED
                        }
                        else -> if (TemporaryUserLocationState.get() != null) {
                            LocationUiState.STALE
                        } else {
                            LocationUiState.UNAVAILABLE
                        }
                    }
                    if (BuildConfig.DEBUG) Log.d(LOCATION_LOG_TAG, "Location request unavailable; reason=${result.reason}")
                    renderLocationState()
                }
            }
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

    private fun renderLocationState() {
        if (!::locationStatus.isInitialized) return
        val (status, description, action) = when (locationUiState) {
            LocationUiState.NOT_ENABLED -> Triple(R.string.location_status_not_enabled, R.string.location_description_not_enabled, R.string.location_action_enable)
            LocationUiState.READY -> Triple(R.string.location_status_ready, R.string.location_description_ready, R.string.location_action_refresh)
            LocationUiState.LOADING -> Triple(R.string.location_status_loading, R.string.location_description_loading, R.string.location_action_loading)
            LocationUiState.AVAILABLE -> Triple(R.string.location_status_available, locationAreaName?.let { R.string.location_description_area } ?: R.string.location_description_available, R.string.location_action_refresh)
            LocationUiState.STALE -> Triple(R.string.location_status_stale, R.string.location_description_stale, R.string.location_action_refresh)
            LocationUiState.DENIED -> Triple(R.string.location_status_denied, R.string.location_description_denied, R.string.location_action_retry)
            LocationUiState.PERMISSION_SETTINGS -> Triple(R.string.location_status_permission_settings, R.string.location_description_permission_settings, R.string.location_action_app_settings)
            LocationUiState.SERVICES_DISABLED -> Triple(R.string.location_status_services_disabled, R.string.location_description_services_disabled, R.string.location_action_location_settings)
            LocationUiState.UNAVAILABLE -> Triple(R.string.location_status_unavailable, R.string.location_description_unavailable, R.string.location_action_retry)
        }
        locationStatus.setText(status)
        locationDescription.text = if (locationUiState == LocationUiState.AVAILABLE && locationAreaName != null) {
            getString(description, locationAreaName)
        } else {
            getString(description)
        }
        locationAction.contentDescription = getString(action)
        locationAction.setImageResource(
            when (locationUiState) {
                LocationUiState.NOT_ENABLED, LocationUiState.DENIED, LocationUiState.UNAVAILABLE -> R.drawable.ic_my_location
                LocationUiState.PERMISSION_SETTINGS, LocationUiState.SERVICES_DISABLED -> R.drawable.ic_settings_cocoa
                else -> R.drawable.ic_refresh_cocoa
            }
        )
        locationAction.isEnabled = locationUiState != LocationUiState.LOADING
        renderNearbySection()
    }

    private fun clearCurrentLocation() {
        locationExpiryRunnable?.let(locationExpiryHandler::removeCallbacks)
        locationExpiryRunnable = null
        TemporaryUserLocationState.clear()
        locationAreaName = null
        renderNearbySection()
    }

    private fun scheduleLocationExpiry(location: TemporaryUserLocation, requestId: Int) {
        locationExpiryRunnable?.let(locationExpiryHandler::removeCallbacks)
        locationExpiryRunnable = null
        val ageNanos = LocationFreshness.ageNanos(
            location.fixElapsedRealtimeNanos,
            SystemClock.elapsedRealtimeNanos()
        ) ?: 0L
        val delayMillis = ((LocationFreshness.MAX_FIX_AGE_NANOS - ageNanos).coerceAtLeast(0L) / 1_000_000L)
        val expiry = Runnable {
            if (TemporaryUserLocationState.get()?.fixElapsedRealtimeNanos == location.fixElapsedRealtimeNanos &&
                requestId == locationRequestGeneration
            ) {
                locationExpiryRunnable = null
                locationUiState = LocationUiState.STALE
                if (BuildConfig.DEBUG) Log.d(LOCATION_LOG_TAG, "Accepted location aged out; retained as stale in memory")
                renderLocationState()
            }
        }
        locationExpiryRunnable = expiry
        locationExpiryHandler.postDelayed(expiry, delayMillis)
    }

    private fun isFreshLocation(location: Location): Boolean {
        return LocationFreshness.isFresh(
            location.elapsedRealtimeNanos,
            SystemClock.elapsedRealtimeNanos()
        )
    }

    private fun renderNearbySection() {
        if (!::nearbyStatus.isInitialized) return
        val location = TemporaryUserLocationState.get()
        if (location == null) {
            nearbyCards.removeAllViews()
            nearbyScroll.visibility = View.GONE
            nearbyStatus.visibility = View.VISIBLE
            nearbyStatus.setText(
                when (locationUiState) {
                    LocationUiState.LOADING -> R.string.nearby_loading
                    LocationUiState.UNAVAILABLE, LocationUiState.SERVICES_DISABLED -> R.string.nearby_unavailable
                    else -> R.string.nearby_no_location
                }
            )
            return
        }

        val userPoint = location.point.takeIf { it.isValid }
        val results = NearbyDestinations.recommend(userPoint, DestinationRepository.destinations)
        if (BuildConfig.DEBUG) Log.d(LOCATION_LOG_TAG, "Nearby recommendations calculated; count=${results.size}")
        nearbyCards.removeAllViews()
        if (results.isEmpty()) {
            nearbyScroll.visibility = View.GONE
            nearbyStatus.visibility = View.VISIBLE
            nearbyStatus.setText(R.string.nearby_empty)
            return
        }

        nearbyStatus.visibility = if (locationUiState == LocationUiState.STALE ||
            locationUiState == LocationUiState.LOADING
        ) View.VISIBLE else View.GONE
        if (locationUiState == LocationUiState.STALE) {
            nearbyStatus.setText(R.string.nearby_stale)
        } else if (locationUiState == LocationUiState.LOADING) {
            nearbyStatus.setText(R.string.nearby_refreshing_with_previous)
        }
        nearbyScroll.visibility = View.VISIBLE
        val cardWidth = dp(224)
        results.forEach { nearby ->
            val destination = nearby.destination
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(10), dp(10), dp(10), dp(10))
                background = ContextCompat.getDrawable(this@MainActivity, R.drawable.bg_card)
                contentDescription = getString(
                    R.string.nearby_card_content_description,
                    destination.nama,
                    destination.wilayah,
                    NearbyDistanceFormatter.format(nearby.distanceMeters)
                )
            }
            ResponsiveUi.applyCardTouchFeedback(card)

            val nearbyPhoto = android.widget.FrameLayout(this).apply {
                background = ContextCompat.getDrawable(this@MainActivity, R.drawable.bg_photo_soft)
                clipToOutline = true
            }
            val nearbyFallback = TextView(this).apply {
                text = destination.kategori
                gravity = android.view.Gravity.CENTER
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.cocoa_dark))
                textSize = 14f
                setTypeface(null, android.graphics.Typeface.BOLD)
            }
            nearbyPhoto.addView(nearbyFallback, android.widget.FrameLayout.LayoutParams(-1, -1))
            card.addView(nearbyPhoto, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(140)))
            PublicDestinationPhotoUi.bindCard(this, nearbyPhoto, destination, nearbyFallback)

            card.addView(TextView(this).apply {
                text = destination.nama
                maxLines = 2
                setTypeface(null, android.graphics.Typeface.BOLD)
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.cocoa_dark))
                textSize = 13f
                setPadding(0, dp(8), 0, 0)
            })
            card.addView(TextView(this).apply {
                text = destination.wilayah
                maxLines = 1
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_secondary))
                textSize = 10f
                setPadding(0, dp(3), 0, 0)
            })
            card.addView(TextView(this).apply {
                text = NearbyDistanceFormatter.format(nearby.distanceMeters)
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.cocoa))
                setTypeface(null, android.graphics.Typeface.BOLD)
                textSize = 12f
                setPadding(0, dp(6), 0, 0)
            })
            card.setOnClickListener { openSuggestion(destination) }

            val params = LinearLayout.LayoutParams(cardWidth, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = dp(10)
            }
            nearbyCards.addView(card, params)
        }
    }

    private fun openSettings(intent: Intent) {
        try {
            startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, R.string.location_settings_unavailable, Toast.LENGTH_SHORT).show()
        } catch (_: SecurityException) {
            Toast.makeText(this, R.string.location_settings_unavailable, Toast.LENGTH_SHORT).show()
        }
    }

    private fun renderSearchSuggestions(query: String) {
        searchResults.removeAllViews()
        val normalizedQuery = query.trim()
        if (normalizedQuery.isEmpty()) {
            if (searchField.hasFocus()) renderRecentSearches() else searchResults.visibility = View.GONE
            return
        }

        searchResults.visibility = View.VISIBLE
        val matches = DestinationSearch.searchPublic(normalizedQuery)
        if (matches.isEmpty()) {
            searchResults.addView(TextView(this).apply {
                text = "Destinasi tidak ditemukan. Coba kata kunci lain."
                textSize = 12f
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_secondary))
                setPadding(dp(14), dp(14), dp(14), dp(14))
                background = ContextCompat.getDrawable(this@MainActivity, R.drawable.bg_card)
            })
            return
        }

        val heading = TextView(this).apply {
            text = "Saran destinasi"
            textSize = 12f
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.cocoa))
            setPadding(dp(2), dp(5), dp(2), dp(7))
        }
        searchResults.addView(heading)

        matches.take(5).forEach { destination ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                setPadding(dp(14), dp(11), dp(14), dp(11))
                background = ContextCompat.getDrawable(this@MainActivity, R.drawable.bg_card)
                contentDescription = "Buka ${destination.nama}, ${destination.wilayah}, ${destination.kategori}"
            }
            ResponsiveUi.applyCardTouchFeedback(row)

            val labels = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
            }
            labels.addView(TextView(this).apply {
                text = destination.nama
                textSize = 13f
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.cocoa_dark))
                setTypeface(null, android.graphics.Typeface.BOLD)
                maxLines = 1
            })
            labels.addView(TextView(this).apply {
                text = "${destination.wilayah} Â· ${destination.kategori}"
                textSize = 10f
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_secondary))
                maxLines = 1
            })
            row.addView(labels, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(TextView(this).apply {
                text = "Buka"
                textSize = 10f
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.clay))
            })

            val rowParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(7) }
            searchResults.addView(row, rowParams)
            row.setOnClickListener { openSuggestion(destination) }
        }

        val showAll = TextView(this).apply {
            text = "Lihat semua ${matches.size} hasil"
            textSize = 12f
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.cocoa))
            gravity = android.view.Gravity.CENTER
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = ContextCompat.getDrawable(this@MainActivity, R.drawable.bg_category_icon)
        }
        ResponsiveUi.applyCardTouchFeedback(showAll)
        showAll.setOnClickListener { openCatalogSearch(normalizedQuery) }
        searchResults.addView(showAll)
    }

    private fun renderRecentSearches() {
        val queries = RecentSearchRepository.recent(this)
        if (queries.isEmpty()) {
            searchResults.visibility = View.GONE
            return
        }
        searchResults.visibility = View.VISIBLE
        val heading = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
        }
        heading.addView(TextView(this).apply {
            text = "Pencarian terbaru"
            textSize = 12f
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.cocoa))
            setTypeface(null, android.graphics.Typeface.BOLD)
        }, LinearLayout.LayoutParams(0, dp(40), 1f))
        heading.addView(TextView(this).apply {
            text = "Hapus"
            textSize = 11f
            minHeight = dp(48)
            gravity = android.view.Gravity.CENTER
            setPadding(dp(12), 0, dp(12), 0)
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.clay))
            contentDescription = "Hapus riwayat pencarian terbaru"
            isClickable = true
            isFocusable = true
            setOnClickListener {
                RecentSearchRepository.clearCurrent(this@MainActivity)
                renderRecentSearches()
            }
        })
        searchResults.addView(heading)

        val scroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            clipToPadding = false
        }
        val chips = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        queries.forEachIndexed { index, query ->
            val chip = TextView(this).apply {
                text = query
                textSize = 11f
                minHeight = dp(48)
                gravity = android.view.Gravity.CENTER
                setPadding(dp(14), dp(8), dp(14), dp(8))
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.cocoa_dark))
                background = ContextCompat.getDrawable(this@MainActivity, R.drawable.bg_category_icon)
                contentDescription = "Cari kembali: $query"
                isClickable = true
                isFocusable = true
                ResponsiveUi.applyCardTouchFeedback(this)
                setOnClickListener { openCatalogSearch(query) }
            }
            chips.addView(chip, LinearLayout.LayoutParams(-2, -2).apply {
                marginEnd = if (index == queries.lastIndex) 0 else dp(8)
            })
        }
        scroll.addView(chips)
        searchResults.addView(scroll)
    }

    private fun openSuggestion(destination: Destination) {
        RecentSearchRepository.record(this, searchField.text?.toString().orEmpty())
        hideSearchKeyboard()
        startActivity(
            Intent(this, DetailWisataActivity::class.java)
                .putExtra(DetailWisataActivity.EXTRA_DESTINATION_ID, destination.id)
        )
        ResponsiveUi.applyPageTransition(this)
    }

    private fun openCatalogSearch(query: String) {
        RecentSearchSubmission.submit(
            query = query,
            record = { RecentSearchRepository.record(this, it) },
            navigate = { committedQuery ->
                hideSearchKeyboard()
                MenuNavigation.open(this, DestinasiActivity::class.java) {
                    putExtra(DestinasiActivity.EXTRA_INITIAL_QUERY, committedQuery)
                }
            }
        )
    }

    private fun hideSearchKeyboard() {
        searchField.clearFocus()
        (getSystemService(INPUT_METHOD_SERVICE) as? InputMethodManager)
            ?.hideSoftInputFromWindow(searchField.windowToken, 0)
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

}
