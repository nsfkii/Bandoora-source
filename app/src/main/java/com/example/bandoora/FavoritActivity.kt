package com.example.bandoora

import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.ImageButton
import android.widget.ImageView
import kotlinx.coroutines.launch

class FavoritActivity : AppCompatActivity() {

    private lateinit var favoriteContainer: LinearLayout
    private lateinit var tvCount: TextView
    private lateinit var syncPanel: LinearLayout
    private lateinit var syncStatus: TextView
    private lateinit var syncRetry: ImageButton
    private lateinit var syncIcon: ImageView
    private var destinationDataBanner: TextView? = null
    private var skipNextResumeRender = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ResponsiveUi.configureMenuTransitions(this)

        if (getFavoriteOwnerId() == null) {

            val target = if (UserSession.isAdmin(this)) {
                AccountActivity::class.java
            } else {
                LoginActivity::class.java
            }

            startActivity(Intent(this, target))
            finish()
            return
        }

        setContentView(R.layout.activity_favorit)
        destinationDataBanner = findViewById<android.widget.ScrollView>(R.id.favoritScroll)
            .installDestinationDataBanner(this)
        ResponsiveUi.applyEdgeToEdgeWithBottomNav(
            this,
            findViewById(R.id.favoritScroll),
            findViewById(R.id.bottomNav)
        )

        favoriteContainer =
            findViewById(R.id.favoriteContainer)

        tvCount =
            findViewById(R.id.tvFavoriteCount)

        syncPanel = findViewById(R.id.cloudFavoriteSyncPanel)
        syncStatus = findViewById(R.id.tvFavoriteSyncStatus)
        syncIcon = findViewById(R.id.ivFavoriteSyncState)
        syncRetry = findViewById(R.id.btnFavoriteSyncRetry)
        syncPanel.visibility = if (UserSession.isUser(this)) android.view.View.VISIBLE else android.view.View.GONE
        syncRetry.setOnClickListener { syncCloudFavorites() }

        setupNavigation()
        renderFavorites()
        skipNextResumeRender = true
        observeDestinationData { state ->
            destinationDataBanner?.renderDestinationDataState(state)
            renderFavorites()
        }
    }

    // MENAMPILKAN DAFTAR FAVORIT

    private fun renderFavorites() {

        favoriteContainer.removeAllViews()

        val ownerId = getFavoriteOwnerId() ?: return

        val favoriteIds =
            FavoriteRepository.getFavorites(this, ownerId)

        val items =
            DestinationRepository.destinations.filter {
                it.id in favoriteIds &&
                it.statusPublikasi
            }

        tvCount.text = "${items.size} destinasi tersimpan" +
            DestinationDataPresentation.compactDisclosure(DestinationRepository.state.value)

        // JIKA FAVORIT MASIH KOSONG

        if (items.isEmpty()) {

            val emptyText = TextView(this).apply {

                text = "♡\n\nBelum ada destinasi favorit.\n\nYuk, jelajahi wisata Bandung Raya\n dan simpan tempat yang kamu sukai!"

                textSize = 13f

                setTextColor(
                    Color.parseColor("#897B72")
                )

                gravity = Gravity.CENTER

                setPadding(
                    dp(15),
                    dp(60),
                    dp(15),
                    dp(60)
                )
            }

            favoriteContainer.addView(emptyText)
            return
        }

        // MENAMPILKAN SETIAP DESTINASI

        ResponsiveUi.renderResponsiveRows(
            this,
            favoriteContainer,
            items,
            ResponsiveUi.getListColumns(this),
            rowSpacingDp = 12,
            columnSpacingDp = 12
        ) { _, item ->

            val card = LinearLayout(this).apply {

                orientation = LinearLayout.HORIZONTAL

                gravity = Gravity.CENTER_VERTICAL

                setPadding(
                    dp(14),
                    dp(14),
                    dp(14),
                    dp(14)
                )

                background = resources.getDrawable(
                    R.drawable.bg_card,
                    theme
                )

                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    dp(105)
                )
            }
            ResponsiveUi.applyCardTouchFeedback(card)

            val photo = android.widget.FrameLayout(this).apply {
                background = resources.getDrawable(R.drawable.bg_photo_soft, theme)
                clipToOutline = true
            }
            val photoFallback = TextView(this).apply {
                text = "FOTO WISATA"
                textSize = 8f
                gravity = Gravity.CENTER
                setTextColor(Color.parseColor("#897B72"))
            }
            photo.addView(photoFallback, android.widget.FrameLayout.LayoutParams(-1, -1))
            card.addView(photo, LinearLayout.LayoutParams(dp(82), LinearLayout.LayoutParams.MATCH_PARENT).apply { marginEnd = dp(10) })
            PublicDestinationPhotoUi.bindCard(this, photo, item, photoFallback)

            // INFORMASI DESTINASI

            val info = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_VERTICAL
            }

            card.addView(
                info,
                LinearLayout.LayoutParams(
                    0,
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    1f
                )
            )

            addText(
                info,
                item.nama,
                14f,
                "#4C3933",
                true
            )

            addText(
                info,
                item.wilayah,
                11f,
                "#897B72"
            )

            addText(
                info,
                item.kategori,
                10f,
                "#B77B65"
            )

            // TOMBOL HAPUS

            val removeButton = TextView(this).apply {

                text = "♥\nHapus"
                textSize = 11f

                gravity = Gravity.CENTER

                setTextColor(
                    Color.parseColor("#B77B65")
                )

                setPadding(
                    dp(10),
                    dp(8),
                    dp(10),
                    dp(8)
                )
            }
            ResponsiveUi.applyCardTouchFeedback(removeButton)

            card.addView(removeButton)

            // KLIK KARTU MEMBUKA DETAIL

            card.setOnClickListener {
                openDetail(item)
            }

            // KLIK HAPUS MENGHAPUS FAVORIT

            removeButton.setOnClickListener {

                FavoriteRepository.removeFavorite(
                    this,
                    ownerId,
                    item.id
                )

                renderFavorites()
                if (UserSession.isUser(this)) syncCloudFavorites()
            }

            card
        }
    }

    private fun addText(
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

    // MEMBUKA DETAIL DESTINASI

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
                MenuNavigation.open(this, KategoriActivity::class.java)
            }

        findViewById<TextView>(R.id.navMore)
            .setOnClickListener {
                MenuNavigation.open(this, LainnyaActivity::class.java)
            }
    }

    override fun onResume() {
        super.onResume()
        refreshPublicDestinations()
        if (UserSession.isUser(this)) syncCloudFavorites()

        if (skipNextResumeRender) {
            skipNextResumeRender = false
            return
        }

        renderFavorites()
    }

    private fun getFavoriteOwnerId(): String? {
        return FavoriteOwnerPolicy.actionOwnerId(UserSession.getUserId(this), UserSession.getRole(this))
    }

    private fun syncCloudFavorites() {
        if (!UserSession.isUser(this) || !::syncStatus.isInitialized) return
        syncRetry.isEnabled = false
        syncIcon.visibility = android.view.View.GONE
        syncStatus.text = "Menyinkronkan favorit akun…"
        lifecycleScope.launch {
            val result = FavoriteCloudSyncCoordinator.syncCurrentUser(this@FavoritActivity)
            if (isFinishing || isDestroyed) return@launch
            syncRetry.isEnabled = true
            syncStatus.text = when (result) {
                FavoriteCloudSyncResult.SYNCED -> getString(R.string.favorite_sync_success)
                FavoriteCloudSyncResult.PARTIAL -> "Sebagian belum tersinkron. Data lokal tetap tersimpan."
                FavoriteCloudSyncResult.UNAVAILABLE -> "Offline atau layanan belum tersedia. Data lokal tetap tersimpan."
                FavoriteCloudSyncResult.UNAUTHORIZED -> "Akun USER belum dapat diverifikasi."
                FavoriteCloudSyncResult.NOT_CONFIGURED -> "Sinkronisasi akun belum dikonfigurasi."
            }
            syncIcon.visibility = if (result == FavoriteCloudSyncResult.SYNCED) android.view.View.VISIBLE else android.view.View.GONE
            if (result == FavoriteCloudSyncResult.SYNCED) renderFavorites()
        }
    }

    private fun dp(value: Int): Int {
        return (
            value * resources.displayMetrics.density
        ).toInt()
    }
}
