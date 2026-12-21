package com.example.bandoora

import androidx.appcompat.app.AppCompatActivity
import android.graphics.Rect
import android.net.Uri
import android.content.Intent
import android.content.ActivityNotFoundException
import android.os.Handler
import android.os.Looper
import android.os.Bundle
import android.view.ViewGroup
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.core.text.HtmlCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.geometry.LatLng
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

class DetailWisataActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_DESTINATION_ID = "extra_destination_id"

        private const val GOOGLE_MAPS_PACKAGE = "com.google.android.apps.maps"
        private const val STATE_PREVIEW_MAP = "state_detail_preview_map"
        private const val PREVIEW_SOURCE_ID = "bandoora-detail-destination"
        private const val PREVIEW_LAYER_ID = "bandoora-detail-destination-layer"
        private const val PREVIEW_TIMEOUT_MS = 25_000L
    }

    private var currentDestination: Destination? = null
    private var destinationDataBanner: TextView? = null
    private var previewMapView: MapView? = null
    private var previewContainer: FrameLayout? = null
    private var previewGeneration = 0
    private var previewTimeout: Runnable? = null
    private val previewHandler = Handler(Looper.getMainLooper())
    private var activityStarted = false
    private var activityResumed = false
    private var activityDestroyed = false
    private var restoredPreviewMapState: Bundle? = null
    private var detailPhotos: List<PublicDestinationImageMetadata> = emptyList()
    private var photoMetadataLoadingFor: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        restoredPreviewMapState = savedInstanceState?.getBundle(STATE_PREVIEW_MAP)
        ResponsiveUi.configurePageTransitions(this)

        val destinationId = intent.getStringExtra(EXTRA_DESTINATION_ID)?.trim()

        if (destinationId.isNullOrEmpty()) {
            finish()
            return
        }

        val destination = DestinationRepository.findPublicById(destinationId)

        if (destination == null) {
            finish()
            return
        }

        setContentView(R.layout.activity_detail_wisata)
        destinationDataBanner = findViewById<android.widget.ScrollView>(R.id.detailScroll)
            .installDestinationDataBanner(this)
        ResponsiveUi.applyEdgeToEdge(
            this,
            findViewById(R.id.detailScroll),
            maxWidthDp = 720
        )

        currentDestination = destination

        PublicDestinationPhotoUi.setAspectRatio(findViewById(R.id.detailMainPhotoFrame), 16f / 9f)
        findViewById<View>(R.id.detailMainPhotoFrame).setOnClickListener { openPhotoViewer(0) }

        configureLocationSection(destination)

        findViewById<TextView>(R.id.tvDetailName).text =
            destination.nama

        findViewById<TextView>(R.id.tvDetailRegion).text =
            destination.wilayah

        findViewById<TextView>(R.id.tvDetailCategory).text =
            destination.kategori

        findViewById<TextView>(R.id.tvDetailStatus).text =
            destination.statusOperasional

        findViewById<TextView>(R.id.tvDetailDescription).text =
            destination.deskripsi

        findViewById<TextView>(R.id.tvDetailAddress).text =
            destination.alamat

        val priceInformation =
            if (destination.harga == "Gratis") {
                "Gratis. Ketentuan kunjungan tetap perlu dikonfirmasi."
            } else {
                "Berbayar. ${destination.informasiHarga}"
            }

        findViewById<TextView>(R.id.tvDetailPrice).text =
            priceInformation

        findViewById<TextView>(R.id.tvDetailHours).text =
            destination.jamOperasional

        val facilities =
            if (destination.fasilitas.isEmpty()) {
                "Informasi fasilitas belum ditambahkan."
            } else {
                destination.fasilitas.joinToString(
                    separator = "\n"
                ) { "• $it" }
            }

        findViewById<TextView>(R.id.tvDetailFacilities).text =
            facilities

        findViewById<TextView>(R.id.btnBeforeVisit).setOnClickListener {
            startActivity(Intent(this, BeforeVisitActivity::class.java)
                .putExtra(BeforeVisitActivity.EXTRA_DESTINATION_ID, destination.id))
        }

        // TOMBOL FAVORIT

        val favoriteButton = findViewById<TextView>(
            R.id.btnFavorite
        )

        val openFavorites = findViewById<TextView>(
            R.id.btnOpenFavorites
        )

        val favoriteOwnerId = getFavoriteOwnerId()
        if (favoriteOwnerId != null) {

            favoriteButton.visibility = View.VISIBLE
            openFavorites.visibility = View.VISIBLE

            favoriteButton.setOnClickListener {

                val ownerId = getFavoriteOwnerId()
                    ?: return@setOnClickListener

                FavoriteRepository.toggleFavorite(
                    this,
                    ownerId,
                    destination.id
                )

                if (UserSession.isUser(this)) FavoriteCloudSyncCoordinator.enqueue(this)

                updateFavoriteButton()
            }

            openFavorites.setOnClickListener {

                startActivity(
                    Intent(this, FavoritActivity::class.java)
                )
                ResponsiveUi.applyPageTransition(this)
            }

            updateFavoriteButton()

        } else {

            favoriteButton.visibility = View.GONE
            openFavorites.visibility = View.GONE
        }

        // KEMBALI

        findViewById<TextView>(R.id.btnBackDetail)
            .setOnClickListener {
                finish()
                ResponsiveUi.applyPageTransition(this, isClosing = true)
            }
        observeDestinationData { state ->
            destinationDataBanner?.renderDestinationDataState(state)
            if (state is DestinationDataState.Ready &&
                DestinationRepository.findPublicById(currentDestination?.id) == null
            ) finish()
            else if (state is DestinationDataState.Ready) loadPublicDestinationPhotos()
        }
    }

    private fun loadPublicDestinationPhotos() {
        val destination = currentDestination ?: return
        if (photoMetadataLoadingFor == destination.id + destination.updatedAt) return
        photoMetadataLoadingFor = destination.id + destination.updatedAt
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { PublicDestinationPhotoUi.photosFor(destination) }
            if (isFinishing || isDestroyed || DestinationRepository.findPublicById(destination.id) == null) return@launch
            if (result !is PublicDestinationPhotoList.Available) {
                photoMetadataLoadingFor = null
                findViewById<TextView>(R.id.tvPhotoPlaceholder).apply {
                    text = "FOTO BELUM DAPAT DIMUAT"
                    visibility = View.VISIBLE
                    setOnClickListener { loadPublicDestinationPhotos() }
                }
                return@launch
            }
            detailPhotos = result.photos
            val main = detailPhotos.firstOrNull { it.imageKind == "MAIN" && it.slot == 0 }
            val mainImage = findViewById<ImageView>(R.id.ivDetailMainPhoto)
            val mainFallback = findViewById<TextView>(R.id.tvPhotoPlaceholder)
            mainFallback.setOnClickListener(null)
            if (main == null) {
                mainFallback.text = "FOTO DESTINASI"
                mainFallback.visibility = View.VISIBLE
                findViewById<View>(R.id.detailMainPhotoFrame).setOnClickListener(null)
            } else {
                mainFallback.text = "FOTO DESTINASI"
                PublicDestinationPhotoUi.bindPhoto(
                    findViewById(R.id.detailMainPhotoFrame), mainImage, mainFallback, destination, main, maxEdge = 1400
                )
                findViewById<View>(R.id.detailMainPhotoFrame).setOnClickListener { openPhotoViewer(detailPhotos.indexOf(main)) }
            }

            val galleryContainer = findViewById<LinearLayout>(R.id.detailGalleryPhotos)
            galleryContainer.removeAllViews()
            val gallery = detailPhotos.filter { it.imageKind == "GALLERY" && it.slot in 1..3 }.sortedBy { it.slot }
            galleryContainer.visibility = if (gallery.isEmpty()) View.GONE else View.VISIBLE
            gallery.forEachIndexed { index, metadata ->
                val frame = FrameLayout(this@DetailWisataActivity).apply {
                    background = getDrawable(R.drawable.bg_photo_soft)
                    clipToOutline = true
                    contentDescription = "Foto galeri ${metadata.slot}"
                }
                val image = ImageView(this@DetailWisataActivity).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    contentDescription = "Foto galeri ${metadata.slot}"
                }
                val fallback = TextView(this@DetailWisataActivity).apply {
                    text = "FOTO"
                    gravity = android.view.Gravity.CENTER
                    setTextColor(getColor(R.color.text_secondary))
                    textSize = 9f
                }
                frame.addView(image, FrameLayout.LayoutParams(-1, -1))
                frame.addView(fallback, FrameLayout.LayoutParams(-1, -1))
                PublicDestinationPhotoUi.setAspectRatio(frame, 1f)
                PublicDestinationPhotoUi.bindPhoto(frame, image, fallback, destination, metadata, maxEdge = 500)
                frame.setOnClickListener { openPhotoViewer(detailPhotos.indexOf(metadata)) }
                galleryContainer.addView(frame, LinearLayout.LayoutParams(dp(104), dp(104)).apply {
                    if (index > 0) marginStart = dp(5)
                    if (index < gallery.lastIndex) marginEnd = dp(5)
                })
            }
        }
    }

    private fun openPhotoViewer(index: Int) {
        val destination = currentDestination ?: return
        if (detailPhotos.isEmpty() || index !in detailPhotos.indices) return
        startActivity(Intent(this, DestinationPhotoViewerActivity::class.java)
            .putExtra(DestinationPhotoViewerActivity.EXTRA_DESTINATION_ID, destination.id)
            .putExtra(DestinationPhotoViewerActivity.EXTRA_SELECTED_INDEX, index))
        ResponsiveUi.applyPageTransition(this)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun configureLocationSection(destination: Destination) {
        val point = destination.geoPoint
        val previewFrame = findViewById<FrameLayout>(R.id.detailMapPreviewFrame)
        val unavailable = findViewById<TextView>(R.id.tvDetailMapUnavailable)
        val viewMap = findViewById<TextView>(R.id.btnDetailViewMap)
        val directions = findViewById<TextView>(R.id.btnDetailDirections)
        val directionsNote = findViewById<TextView>(R.id.tvDetailExternalDirectionsNote)

        if (point == null) {
            previewFrame.visibility = View.GONE
            unavailable.visibility = View.VISIBLE
            viewMap.visibility = View.GONE
            directions.visibility = View.GONE
            directionsNote.visibility = View.GONE
            return
        }

        previewFrame.visibility = View.VISIBLE
        unavailable.visibility = View.GONE
        viewMap.visibility = View.VISIBLE
        directions.visibility = View.VISIBLE
        directionsNote.visibility = View.VISIBLE
        previewContainer = previewFrame

        viewMap.setOnClickListener { openDestinationMap(destination) }
        directions.setOnClickListener { openExternalDirections(destination) }
        findViewById<View>(R.id.btnDetailMapPreviewRetry).setOnClickListener {
            initializeMapPreview(destination, forceReload = true)
        }

        val scroll = findViewById<android.widget.ScrollView>(R.id.detailScroll)
        scroll.setOnScrollChangeListener { _, _, _, _, _ -> maybeInitializeMapPreview(destination) }
        previewFrame.post { maybeInitializeMapPreview(destination) }
    }

    private fun maybeInitializeMapPreview(destination: Destination) {
        val container = previewContainer ?: return
        if (previewMapView != null || activityDestroyed) return
        val scroll = findViewById<android.widget.ScrollView>(R.id.detailScroll)
        val viewport = Rect()
        val previewBounds = Rect()
        if (scroll.getGlobalVisibleRect(viewport) && container.getGlobalVisibleRect(previewBounds) &&
            previewBounds.top <= viewport.bottom + (240 * resources.displayMetrics.density).toInt() &&
            previewBounds.bottom >= viewport.top
        ) {
            initializeMapPreview(destination)
        }
    }

    private fun initializeMapPreview(destination: Destination, forceReload: Boolean = false) {
        val point = destination.geoPoint ?: return
        val container = previewContainer ?: return
        if (!forceReload && previewMapView != null) return
        if (forceReload) {
            previewGeneration++
            previewTimeout?.let(previewHandler::removeCallbacks)
            previewMapView?.let { oldMap ->
                container.removeView(oldMap)
                oldMap.onPause()
                oldMap.onStop()
                oldMap.onDestroy()
            }
            previewMapView = null
        }

        MapLibre.getInstance(applicationContext)
        val mapView = MapView(this)
        previewMapView = mapView
        val status = findViewById<TextView>(R.id.tvDetailMapPreviewStatus)
        val retry = findViewById<TextView>(R.id.btnDetailMapPreviewRetry)
        val attribution = findViewById<TextView>(R.id.tvDetailMapAttribution)
        status.visibility = View.VISIBLE
        status.text = getString(R.string.detail_map_loading)
        retry.visibility = View.GONE
        attribution.text = HtmlCompat.fromHtml(
            getString(R.string.map_attribution), HtmlCompat.FROM_HTML_MODE_LEGACY
        )
        attribution.movementMethod = android.text.method.LinkMovementMethod.getInstance()
        attribution.visibility = View.VISIBLE

        val params = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )
        container.addView(mapView, 0, params)
        mapView.onCreate(restoredPreviewMapState)
        restoredPreviewMapState = null
        if (activityStarted) mapView.onStart()
        if (activityResumed) mapView.onResume()
        mapView.addOnDidFailLoadingMapListener {
            if (!activityDestroyed && previewMapView === mapView) showPreviewError()
        }

        val generation = ++previewGeneration
        previewTimeout?.let(previewHandler::removeCallbacks)
        previewTimeout = Runnable {
            if (!activityDestroyed && generation == previewGeneration && previewMapView === mapView) {
                showPreviewError()
            }
        }.also { previewHandler.postDelayed(it, PREVIEW_TIMEOUT_MS) }

        mapView.getMapAsync { map ->
            if (activityDestroyed || generation != previewGeneration || previewMapView !== mapView) return@getMapAsync
            map.uiSettings.isScrollGesturesEnabled = false
            map.uiSettings.isZoomGesturesEnabled = false
            map.uiSettings.isRotateGesturesEnabled = false
            map.uiSettings.isTiltGesturesEnabled = false
            map.cameraPosition = CameraPosition.Builder()
                .target(LatLng(point.latitude, point.longitude))
                .zoom(MapConfiguration.SINGLE_MARKER_ZOOM + 1.0)
                .build()
            mapView.addOnDidFinishRenderingMapListener { fully ->
                if (fully && !activityDestroyed && generation == previewGeneration && previewMapView === mapView) {
                    previewTimeout?.let(previewHandler::removeCallbacks)
                    previewTimeout = null
                    status.visibility = View.GONE
                    retry.visibility = View.GONE
                }
            }
            map.setStyle(Style.Builder().fromUri(MapConfiguration.STYLE_URL)) { style ->
                if (activityDestroyed || generation != previewGeneration || previewMapView !== mapView) return@setStyle
                status.text = getString(R.string.detail_map_rendering)
                val feature = Feature.fromGeometry(Point.fromLngLat(point.longitude, point.latitude))
                style.addSource(GeoJsonSource(PREVIEW_SOURCE_ID, FeatureCollection.fromFeatures(arrayOf(feature))))
                style.addLayer(
                    CircleLayer(PREVIEW_LAYER_ID, PREVIEW_SOURCE_ID).withProperties(
                        circleColor("#6B5148"),
                        circleRadius(9f),
                        circleStrokeColor("#FFFFFF"),
                        circleStrokeWidth(3f)
                    )
                )
            }
        }
    }

    private fun showPreviewError() {
        previewTimeout?.let(previewHandler::removeCallbacks)
        previewTimeout = null
        findViewById<TextView>(R.id.tvDetailMapPreviewStatus).apply {
            text = getString(R.string.detail_map_error)
            visibility = View.VISIBLE
        }
        findViewById<TextView>(R.id.btnDetailMapPreviewRetry).visibility = View.VISIBLE
    }

    private fun openDestinationMap(destination: Destination) {
        if (DestinationDirections.findMappablePublicDestination(destination.id, DestinationRepository.destinations) == null) {
            Snackbar.make(findViewById(R.id.detailScroll), R.string.detail_map_unavailable, Snackbar.LENGTH_SHORT).show()
            return
        }
        val intent = Intent(this, MapActivity::class.java)
            .putExtra(MapActivity.EXTRA_FOCUS_DESTINATION, destination.id)
            .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
        startActivity(intent)
        ResponsiveUi.applyPageTransition(this)
    }

    private fun openExternalDirections(destination: Destination) {
        val point = destination.geoPoint
        val navigationUri = DestinationDirections.navigationUri(point)
        val fallbackUrl = DestinationDirections.fallbackDirectionsUrl(point)
        if (navigationUri == null || fallbackUrl == null) {
            Snackbar.make(findViewById(R.id.detailScroll), R.string.detail_map_unavailable, Snackbar.LENGTH_SHORT).show()
            return
        }

        try {
            startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse(navigationUri)).setPackage(GOOGLE_MAPS_PACKAGE)
            )
        } catch (_: ActivityNotFoundException) {
            openDirectionsFallback(fallbackUrl)
        } catch (_: SecurityException) {
            openDirectionsFallback(fallbackUrl)
        }
    }

    private fun openDirectionsFallback(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (_: ActivityNotFoundException) {
            Snackbar.make(findViewById(R.id.detailScroll), R.string.detail_directions_no_handler, Snackbar.LENGTH_LONG).show()
        } catch (_: SecurityException) {
            Snackbar.make(findViewById(R.id.detailScroll), R.string.detail_directions_no_handler, Snackbar.LENGTH_LONG).show()
        }
    }

    private fun updateFavoriteButton() {

        val destination = currentDestination ?: return

        val ownerId = getFavoriteOwnerId() ?: return

        val isFavorite = FavoriteRepository.isFavorite(
            this,
            ownerId,
            destination.id
        )

        val button = findViewById<TextView>(
            R.id.btnFavorite
        )

        if (isFavorite) {

            button.text = "♥  Hapus dari Favorit"

        } else {

            button.text = "♡  Tambahkan ke Favorit"
        }
    }

    override fun onResume() {
        super.onResume()
        refreshPublicDestinations()
        activityResumed = true
        previewMapView?.onResume()

        if (currentDestination != null && getFavoriteOwnerId() != null) {
            updateFavoriteButton()
        }
    }

    override fun onStart() {
        super.onStart()
        activityStarted = true
        previewMapView?.onStart()
    }

    override fun onPause() {
        activityResumed = false
        previewMapView?.onPause()
        super.onPause()
    }

    override fun onStop() {
        activityStarted = false
        previewMapView?.onStop()
        super.onStop()
    }

    override fun onLowMemory() {
        super.onLowMemory()
        previewMapView?.onLowMemory()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        previewMapView?.let { mapView ->
            Bundle().also { mapState ->
                mapView.onSaveInstanceState(mapState)
                outState.putBundle(STATE_PREVIEW_MAP, mapState)
            }
        }
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        activityDestroyed = true
        previewGeneration++
        previewTimeout?.let(previewHandler::removeCallbacks)
        previewTimeout = null
        previewMapView?.onPause()
        previewMapView?.onStop()
        previewMapView?.onDestroy()
        previewMapView = null
        super.onDestroy()
    }

    private fun getFavoriteOwnerId(): String? {
        return FavoriteOwnerPolicy.actionOwnerId(UserSession.getUserId(this), UserSession.getRole(this))
    }
}
