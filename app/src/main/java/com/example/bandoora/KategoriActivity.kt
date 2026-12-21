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

class KategoriActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_INITIAL_CATEGORY = "extra_initial_category"
        private const val STATE_CATEGORY = "state_selected_category"
        private const val STATE_SCROLL = "state_category_scroll"
    }

    private lateinit var scrollView: ScrollView
    private var destinationDataBanner: TextView? = null
    private lateinit var title: TextView
    private lateinit var subtitle: TextView
    private lateinit var btnBack: TextView

    private lateinit var categoryContainer: LinearLayout
    private lateinit var destinationContainer: LinearLayout
    private var selectedCategory: String? = null

    private val categories: List<Pair<String, String>>
        get() = DestinationRepository.categories.sortedBy { it.displayOrder }.map { category ->
            category.name to when (category.code) {
                "alam" -> "\uD83C\uDF3F"
                "keluarga" -> "\uD83D\uDC68\u200D\uD83D\uDC69\u200D\uD83D\uDC67"
                "edukasi" -> "\uD83D\uDCDA"
                "sejarah" -> "\uD83C\uDFDB\uFE0F"
                "rekreasi" -> "\uD83C\uDFA1"
                "kuliner" -> "\uD83C\uDF5C"
                else -> "\u25C9"
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ResponsiveUi.configureMenuTransitions(this)

        setContentView(R.layout.activity_kategori)
        scrollView = findViewById(R.id.kategoriScroll)
        destinationDataBanner = scrollView.installDestinationDataBanner(this)
        ResponsiveUi.applyEdgeToEdgeWithBottomNav(
            this,
            scrollView,
            findViewById(R.id.bottomNav)
        )

        title = findViewById(R.id.tvCategoryTitle)
        subtitle = findViewById(R.id.tvCategorySubtitle)
        btnBack = findViewById(R.id.btnBackCategories)

        categoryContainer =
            findViewById(R.id.categoryContainer)

        destinationContainer =
            findViewById(R.id.categoryDestinationContainer)

        setupNavigation()

        btnBack.setOnClickListener {
            showCategories()
        }

        val initialCategory = if (savedInstanceState != null) {
            savedInstanceState.getString(STATE_CATEGORY)?.let(::validatedCategory)
        } else if (intent.hasExtra(EXTRA_INITIAL_CATEGORY)) {
            validatedCategory(intent.getStringExtra(EXTRA_INITIAL_CATEGORY))
        } else {
            null
        }

        if (initialCategory != null) {
            showDestinations(initialCategory)
        } else {
            showCategories()
        }

        savedInstanceState?.let { state ->
            scrollView.post { scrollView.scrollTo(0, state.getInt(STATE_SCROLL, 0)) }
        }
        observeDestinationData { state ->
            destinationDataBanner?.renderDestinationDataState(state)
            selectedCategory?.let(::showDestinations) ?: showCategories()
        }
    }

    override fun onResume() {
        super.onResume()
        refreshPublicDestinations()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (!intent.hasExtra(EXTRA_INITIAL_CATEGORY)) return

        val requested = validatedCategory(intent.getStringExtra(EXTRA_INITIAL_CATEGORY))
        if (requested == null) showCategories() else showDestinations(requested)
        scrollView.post { scrollView.scrollTo(0, 0) }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString(STATE_CATEGORY, selectedCategory)
        outState.putInt(STATE_SCROLL, scrollView.scrollY)
        super.onSaveInstanceState(outState)
    }

    private fun validatedCategory(value: String?): String? {
        val requested = value?.trim()
        return categories.firstOrNull { it.first.equals(requested, ignoreCase = true) }?.first
    }

    // MENAMPILKAN ENAM KATEGORI

    private fun showCategories() {

        selectedCategory = null

        title.text = "Kategori Wisata"
        subtitle.text =
            "Temukan wisata berdasarkan minatmu"

        btnBack.visibility = View.GONE

        categoryContainer.visibility = View.VISIBLE
        destinationContainer.visibility = View.GONE
        ResponsiveUi.fadeInView(categoryContainer)

        categoryContainer.removeAllViews()

        ResponsiveUi.renderResponsiveRows(
            this,
            categoryContainer,
            categories,
            ResponsiveUi.getCategoryColumns(this),
            rowSpacingDp = 12,
            columnSpacingDp = 12
        ) { index, item ->

            val categoryName = item.first
            val categoryIcon = item.second

            val count = DestinationRepository.destinations.count {
                it.kategori == categoryName && it.statusPublikasi
            }

            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_VERTICAL

                setPadding(
                    dp(15),
                    dp(15),
                    dp(15),
                    dp(15)
                )

                background = resources.getDrawable(
                    R.drawable.bg_card,
                    theme
                )

                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    dp(145)
                )
            }
            ResponsiveUi.applyCardTouchFeedback(card)

            val owner = DestinationRepository.categories.firstOrNull { it.name == categoryName }
            val iconFallback = TextView(this).apply {
                text = categoryIcon
                textSize = 26f
                gravity = Gravity.CENTER
                contentDescription = "Foto kategori $categoryName belum tersedia"
            }
            val iconPhoto = FrameLayout(this).apply {
                background = GradientDrawable().apply {
                    cornerRadius = dp(14).toFloat()
                    setColor(if (index % 2 == 0) Color.parseColor("#E8D8C5") else Color.parseColor("#F0E7DC"))
                }
                clipToOutline = true
                addView(iconFallback, FrameLayout.LayoutParams(-1, -1))
                setTag(R.id.public_reference_photo_fallback, iconFallback)
            }
            card.addView(iconPhoto, LinearLayout.LayoutParams(dp(58), dp(58)))
            owner?.let {
                PublicReferencePhotoUi.bind(this, iconPhoto, PublicReferencePhotoPolicy.CATEGORY, it.code, iconFallback, 1f)
            }

            val name = TextView(this).apply {
                text = categoryName
                textSize = 15f

                setTextColor(
                    Color.parseColor("#4C3933")
                )

                setTypeface(null, Typeface.BOLD)

                setPadding(0, dp(10), 0, 0)
            }

            card.addView(name)

            val description = TextView(this).apply {
                text = "$count destinasi"
                textSize = 10f

                setTextColor(
                    Color.parseColor("#897B72")
                )

                setPadding(0, dp(5), 0, 0)
            }

            card.addView(description)

            card.setOnClickListener {
                showDestinations(categoryName)
            }

            card
        }
    }

    // MENAMPILKAN WISATA SESUAI KATEGORI

    private fun showDestinations(category: String) {

        selectedCategory = category

        val results =
            DestinationRepository.destinations.filter {
                it.kategori == category && it.statusPublikasi
            }

        title.text = category
        subtitle.text =
            "Destinasi wisata kategori $category"

        btnBack.visibility = View.VISIBLE

        categoryContainer.visibility = View.GONE
        destinationContainer.visibility = View.VISIBLE
        ResponsiveUi.fadeInView(destinationContainer)

        destinationContainer.removeAllViews()

        if (results.isEmpty()) {

            val emptyText = TextView(this).apply {
                text = "Belum ada destinasi pada kategori ini."
                textSize = 12f

                setTextColor(
                    Color.parseColor("#897B72")
                )

                gravity = Gravity.CENTER

                setPadding(
                    dp(15),
                    dp(40),
                    dp(15),
                    dp(40)
                )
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

                setPadding(
                    dp(9),
                    dp(9),
                    dp(9),
                    dp(9)
                )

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

            // FOTO PLACEHOLDER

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

            // INFORMASI DESTINASI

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

            addInfo(
                info,
                item.nama,
                14f,
                "#4C3933",
                true
            )

            addInfo(
                info,
                item.wilayah,
                10f,
                "#897B72"
            )

            addInfo(
                info,
                item.harga,
                10f,
                "#6B5148"
            )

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

            setTextColor(
                Color.parseColor(color)
            )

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
                MenuNavigation.open(this, WilayahActivity::class.java)
            }

        findViewById<TextView>(R.id.navCategory)
            .setOnClickListener {
                if (selectedCategory != null) showCategories()
                scrollView.smoothScrollTo(0, 0)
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
