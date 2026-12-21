package com.example.bandoora

import androidx.appcompat.app.AppCompatActivity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

class WilayahActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_INITIAL_REGION = "extra_initial_region"
        private const val STATE_REGION = "state_selected_region"
        private const val STATE_SCROLL = "state_region_scroll"
    }

    private lateinit var scrollView: ScrollView
    private var destinationDataBanner: TextView? = null
    private lateinit var title: TextView
    private lateinit var subtitle: TextView
    private lateinit var btnBack: TextView

    private lateinit var regionContainer: LinearLayout
    private lateinit var destinationContainer: LinearLayout
    private var selectedRegion: String? = null

    private val regions: List<Pair<String, String>>
        get() = DestinationRepository.regions.sortedBy { it.displayOrder }.map { region ->
            region.name to when (region.code) {
                "kota-bandung" -> "\uD83C\uDFD9\uFE0F"
                "kabupaten-bandung" -> "\uD83C\uDF3F"
                "kabupaten-bandung-barat" -> "\uD83C\uDFDE\uFE0F"
                "kota-cimahi" -> "\uD83C\uDF06"
                else -> "\uD83D\uDCCD"
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ResponsiveUi.configureMenuTransitions(this)

        setContentView(R.layout.activity_wilayah)
        scrollView = findViewById(R.id.wilayahScroll)
        destinationDataBanner = scrollView.installDestinationDataBanner(this)
        ResponsiveUi.applyEdgeToEdgeWithBottomNav(
            this,
            scrollView,
            findViewById(R.id.bottomNav)
        )

        title = findViewById(R.id.tvPageTitle)
        subtitle = findViewById(R.id.tvPageSubtitle)
        btnBack = findViewById(R.id.btnBackRegions)

        regionContainer = findViewById(R.id.regionContainer)
        destinationContainer =
            findViewById(R.id.destinationContainer)

        setupNavigation()

        btnBack.setOnClickListener {
            showRegions()
        }

        val initialRegion = if (savedInstanceState != null) {
            savedInstanceState.getString(STATE_REGION)?.let(::validatedRegion)
        } else if (intent.hasExtra(EXTRA_INITIAL_REGION)) {
            validatedRegion(intent.getStringExtra(EXTRA_INITIAL_REGION))
        } else {
            null
        }

        if (initialRegion != null) {
            showDestinations(initialRegion)
        } else {
            showRegions()
        }

        savedInstanceState?.let { state ->
            scrollView.post { scrollView.scrollTo(0, state.getInt(STATE_SCROLL, 0)) }
        }
        observeDestinationData { state ->
            destinationDataBanner?.renderDestinationDataState(state)
            selectedRegion?.let(::showDestinations) ?: showRegions()
        }
    }

    override fun onResume() {
        super.onResume()
        refreshPublicDestinations()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (!intent.hasExtra(EXTRA_INITIAL_REGION)) return

        val requested = validatedRegion(intent.getStringExtra(EXTRA_INITIAL_REGION))
        if (requested == null) showRegions() else showDestinations(requested)
        scrollView.post { scrollView.scrollTo(0, 0) }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString(STATE_REGION, selectedRegion)
        outState.putInt(STATE_SCROLL, scrollView.scrollY)
        super.onSaveInstanceState(outState)
    }

    private fun validatedRegion(value: String?): String? {
        val requested = value?.trim()
        return regions.firstOrNull { it.first.equals(requested, ignoreCase = true) }?.first
    }

    // MENAMPILKAN EMPAT WILAYAH

    private fun showRegions() {

        selectedRegion = null

        title.text = "Jelajahi Wilayah"
        subtitle.text =
            "Pilih wilayah untuk menemukan destinasi wisata"

        btnBack.visibility = View.GONE

        destinationContainer.visibility = View.GONE
        regionContainer.visibility = View.VISIBLE
        ResponsiveUi.fadeInView(regionContainer)

        regionContainer.removeAllViews()

        ResponsiveUi.renderResponsiveRows(
            this,
            regionContainer,
            regions,
            ResponsiveUi.getRegionColumns(this),
            rowSpacingDp = 12,
            columnSpacingDp = 12
        ) { index, item ->

            val regionName = item.first
            val regionIcon = item.second

            val card = LinearLayout(this).apply {

                orientation = LinearLayout.VERTICAL

                setPadding(
                    dp(14),
                    dp(15),
                    dp(14),
                    dp(15)
                )

                background = resources.getDrawable(
                    R.drawable.bg_card,
                    theme
                )

                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            }
            ResponsiveUi.applyCardTouchFeedback(card)

            val owner = DestinationRepository.regions.firstOrNull { it.name == regionName }
            val photoFallback = TextView(this).apply {
                text = regionIcon
                textSize = 26f
                gravity = Gravity.CENTER
                contentDescription = "Foto wilayah $regionName belum tersedia"
            }
            val photo = FrameLayout(this).apply {
                background = GradientDrawable().apply {
                    cornerRadius = dp(12).toFloat()
                    setColor(if (index % 2 == 0) Color.parseColor("#E8D8C5") else Color.parseColor("#B77B65"))
                }
                clipToOutline = true
                addView(photoFallback, FrameLayout.LayoutParams(-1, -1))
                setTag(R.id.public_reference_photo_fallback, photoFallback)
            }
            card.addView(photo, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(82)))
            owner?.let {
                PublicReferencePhotoUi.bind(
                    this, photo, PublicReferencePhotoPolicy.REGION, it.code, photoFallback, 16f / 9f
                )
            }

            val name = TextView(this).apply {
                text = regionName
                textSize = 13f
                setTextColor(
                    Color.parseColor("#4C3933")
                )
                setTypeface(null, Typeface.BOLD)
                setPadding(0, dp(10), 0, 0)
            }

            card.addView(name)

            val description = TextView(this).apply {
                text = "Lihat destinasi wisata"
                textSize = 10f
                setTextColor(
                    Color.parseColor("#897B72")
                )
                setPadding(0, dp(5), 0, 0)
            }

            card.addView(description)

            card.setOnClickListener {
                showDestinations(regionName)
            }

            card
        }
    }

    // MENAMPILKAN DESTINASI BERDASARKAN WILAYAH

    private fun showDestinations(region: String) {

        selectedRegion = region

        val results =
            DestinationRepository.destinations.filter {
                it.wilayah == region && it.statusPublikasi
            }

        title.text = region
        subtitle.text =
            "Destinasi wisata di $region"

        btnBack.visibility = View.VISIBLE

        regionContainer.visibility = View.GONE
        destinationContainer.visibility = View.VISIBLE
        ResponsiveUi.fadeInView(destinationContainer)

        destinationContainer.removeAllViews()

        if (results.isEmpty()) {

            val emptyText = TextView(this).apply {
                text = "Belum ada destinasi tersedia di wilayah ini."
                textSize = 12f
                setTextColor(
                    Color.parseColor("#897B72")
                )
                gravity = Gravity.CENTER
                setPadding(0, dp(40), 0, dp(40))
            }

            destinationContainer.addView(emptyText)
            return
        }

        val count = TextView(this).apply {
            text = "Menampilkan ${results.size} destinasi"
            textSize = 11f
            setTextColor(
                Color.parseColor("#897B72")
            )
        }

        destinationContainer.addView(count)

        ResponsiveUi.renderResponsiveRows(
            this,
            destinationContainer,
            results,
            ResponsiveUi.getListColumns(this),
            rowSpacingDp = 12,
            columnSpacingDp = 12,
            topMarginFirstRowDp = 12
        ) { index, item ->

            val card = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(dp(9), dp(9), dp(9), dp(9))

                background = resources.getDrawable(
                    R.drawable.bg_card,
                    theme
                )

                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    dp(112)
                )
            }
            ResponsiveUi.applyCardTouchFeedback(card)

            card.setOnClickListener {
                openDetail(item)
            }

            // FOTO SEMENTARA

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

            card.addView(
                photo,
                LinearLayout.LayoutParams(
                    dp(112),
                    LinearLayout.LayoutParams.MATCH_PARENT
                )
            )

            val photoText = TextView(this).apply {
                text = "FOTO WISATA"
                textSize = 9f
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
            }

            photo.addView(
                photoText,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
            )
            PublicDestinationPhotoUi.bindCard(this, photo, item, photoText)

            // INFORMASI WISATA

            val info = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), 0, 0, 0)
            }

            card.addView(
                info,
                LinearLayout.LayoutParams(
                    0,
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    1f
                )
            )

            addInfo(info, item.nama, 14f, "#4C3933", true)
            addInfo(info, item.kategori, 10f, "#B77B65")
            addInfo(info, item.harga, 10f, "#6B5148")

            card
        }
    }

    private fun addInfo(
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

        params.bottomMargin = dp(5)

        parent.addView(text, params)
    }

    // NAVIGASI BAWAH

    private fun setupNavigation() {

        findViewById<TextView>(R.id.navHome)
            .setOnClickListener {
                MenuNavigation.open(this, MainActivity::class.java)
            }

        findViewById<TextView>(R.id.navDestination)
            .setOnClickListener {
                MenuNavigation.open(this, DestinasiActivity::class.java)
            }

        findViewById<TextView>(R.id.navRegion)
            .setOnClickListener {
                if (selectedRegion != null) showRegions()
                scrollView.smoothScrollTo(0, 0)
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
        return (
                value * resources.displayMetrics.density
                ).toInt()
    }
}
