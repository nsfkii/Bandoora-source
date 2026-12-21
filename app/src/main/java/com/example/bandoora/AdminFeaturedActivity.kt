package com.example.bandoora

import android.app.AlertDialog
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.AppCompatImageButton
import com.google.android.material.button.MaterialButton
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.runBlocking
import java.util.concurrent.Executors

class AdminFeaturedActivity : AppCompatActivity() {
    private val executor = Executors.newSingleThreadExecutor()
    private val repository by lazy { AdminFeaturedRepository() }
    private var inFlight = false
    private var verifiedIdentity: VerifiedIdentity? = null
    private var rows: List<RemoteDestinationDto> = emptyList()
    private var actionInFlight = false
    private var searchQuery = ""
    private lateinit var scroll: ScrollView
    private lateinit var search: EditText

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ResponsiveUi.configureMenuTransitions(this)
        setContentView(R.layout.activity_admin_featured)
        scroll = findViewById(R.id.adminFeaturedScroll)
        search = findViewById(R.id.etFeaturedSearch)
        ResponsiveUi.applyEdgeToEdgeWithBottomNav(this, scroll, findViewById(R.id.adminBottomNavigation))
        AdminNavigation.bind(this, "FEATURED")
        findViewById<View>(R.id.btnAdminFeaturedRetry).setOnClickListener { load() }
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                searchQuery = s?.toString().orEmpty()
                if (rows.isNotEmpty() || verifiedIdentity != null) render()
            }
            override fun afterTextChanged(s: Editable?) = Unit
        })
    }

    override fun onResume() { super.onResume(); load() }
    fun reverifyFromNavigation() = load()

    override fun onDestroy() {
        executor.shutdownNow()
        super.onDestroy()
    }

    private fun load() {
        if (inFlight || isFinishing || isDestroyed) return
        inFlight = true
        rows = emptyList()
        findViewById<View>(R.id.adminFeaturedContent).visibility = View.GONE
        findViewById<View>(R.id.adminFeaturedError).visibility = View.GONE
        findViewById<View>(R.id.adminFeaturedLoading).visibility = View.VISIBLE
        findViewById<View>(R.id.btnAdminFeaturedRetry).isEnabled = false
        executor.execute {
            val result = runCatching {
                runBlocking {
                    when (val access = AdminAccess.verifyCurrentAdmin()) {
                        is AdminAccessVerification.Verified -> FeaturedLoad.Loaded(access.identity, repository.fetchAll())
                        AdminAccessVerification.Denied -> FeaturedLoad.Denied
                        AdminAccessVerification.TemporarilyUnavailable -> FeaturedLoad.Unavailable
                    }
                }
            }.getOrElse { FeaturedLoad.Unavailable }
            runOnUiThread {
                inFlight = false
                if (isFinishing || isDestroyed) return@runOnUiThread
                findViewById<View>(R.id.adminFeaturedLoading).visibility = View.GONE
                findViewById<View>(R.id.btnAdminFeaturedRetry).isEnabled = true
                when (result) {
                    FeaturedLoad.Denied -> { verifiedIdentity = null; AdminAccess.returnToPublicHome(this) }
                    FeaturedLoad.Unavailable -> showError()
                    is FeaturedLoad.Loaded -> {
                        if (verifiedIdentity?.id != null && verifiedIdentity?.id != result.identity.id) rows = emptyList()
                        verifiedIdentity = result.identity
                        when (val read = result.read) {
                            is AdminDestinationRead.Success -> { rows = read.rows; render() }
                            AdminDestinationRead.Unavailable -> showError()
                        }
                    }
                }
            }
        }
    }

    private fun showError() {
        verifiedIdentity = null
        rows = emptyList()
        findViewById<View>(R.id.adminFeaturedContent).visibility = View.GONE
        findViewById<View>(R.id.adminFeaturedError).visibility = View.VISIBLE
        findViewById<TextView>(R.id.tvAdminFeaturedError).text = AdminAccess.connectionMessage(this)
    }

    private fun render() {
        val lists = AdminFeaturedPolicy.lists(rows)
        val filteredFeatured = AdminFeaturedPolicy.search(lists.featured, searchQuery)
        val filteredEligible = AdminFeaturedPolicy.search(lists.eligible, searchQuery)
        findViewById<View>(R.id.adminFeaturedError).visibility = View.GONE
        findViewById<View>(R.id.adminFeaturedContent).visibility = View.VISIBLE
        findViewById<TextView>(R.id.tvFeaturedCapacity).text = "${lists.featured.size} dari ${AdminFeaturedPolicy.MAX_FEATURED} unggulan"
        findViewById<TextView>(R.id.tvFeaturedCapacityHelper).text =
            "${(AdminFeaturedPolicy.MAX_FEATURED - lists.featured.size).coerceAtLeast(0)} slot tersedia · penambahan masuk ke urutan terakhir"
        val indicators = findViewById<LinearLayout>(R.id.featuredCapacityIndicators)
        indicators.removeAllViews()
        repeat(AdminFeaturedPolicy.MAX_FEATURED) { index ->
            val marker = View(this).apply {
                contentDescription = if (index < lists.featured.size) "Slot unggulan ${index + 1} terisi" else "Slot unggulan ${index + 1} kosong"
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(if (index < lists.featured.size) getColor(R.color.cream) else getColor(R.color.cocoa))
                    if (index >= lists.featured.size) setStroke(dp(1), getColor(R.color.oat))
                }
            }
            indicators.addView(marker, LinearLayout.LayoutParams(dp(18), dp(18)).apply {
                marginEnd = dp(8)
            })
        }
        val noMatches = searchQuery.isNotBlank() && filteredFeatured.isEmpty() && filteredEligible.isEmpty()
        findViewById<View>(R.id.tvFeaturedSearchEmpty).visibility = if (noMatches) View.VISIBLE else View.GONE
        findViewById<View>(R.id.tvFeaturedEmpty).visibility = if (lists.featured.isEmpty() && searchQuery.isBlank()) View.VISIBLE else View.GONE
        findViewById<View>(R.id.tvFeaturedEligibleEmpty).visibility = if (lists.eligible.isEmpty() && searchQuery.isBlank()) View.VISIBLE else View.GONE
        val featuredHost = findViewById<LinearLayout>(R.id.adminFeaturedRows)
        featuredHost.removeAllViews()
        filteredFeatured.forEach { row ->
            val moveUp = AdminFeaturedPolicy.moveRequest(lists.featured, row.id, AdminFeaturedPolicy.MoveDirection.UP)
            val moveDown = AdminFeaturedPolicy.moveRequest(lists.featured, row.id, AdminFeaturedPolicy.MoveDirection.DOWN)
            featuredHost.addView(card(row, "Unggulan ${row.featuredOrder}", false, moveUp, moveDown, searchQuery.isNotBlank()))
        }
        val emptySlots = findViewById<LinearLayout>(R.id.featuredEmptySlots)
        emptySlots.removeAllViews()
        if (searchQuery.isBlank()) {
            AdminFeaturedPolicy.emptySlotNumbers(lists.featured).forEach { number ->
                val slot = TextView(this).apply {
                    text = "$number\nKosong"
                    gravity = Gravity.CENTER
                    textSize = 11f
                    setTextColor(getColor(R.color.text_secondary))
                    setBackgroundResource(R.drawable.bg_featured_empty_slot)
                    contentDescription = "Slot unggulan $number tersedia"
                }
                emptySlots.addView(slot, LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginEnd = dp(6) })
            }
        }
        val eligibleHost = findViewById<LinearLayout>(R.id.adminFeaturedEligibleRows)
        eligibleHost.removeAllViews()
        filteredEligible.forEach { row -> eligibleHost.addView(card(row, "Dipublikasikan", !lists.canAdd)) }
    }

    private fun card(
        row: RemoteDestinationDto,
        label: String,
        disableAdd: Boolean,
        moveUp: AdminFeaturedPolicy.MoveRequest? = null,
        moveDown: AdminFeaturedPolicy.MoveRequest? = null,
        reorderingFiltered: Boolean = false
    ): View {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(6), dp(8), dp(6))
            background = getDrawable(R.drawable.bg_card)
        }
        val frame = FrameLayout(this).apply {
            setBackgroundResource(R.drawable.bg_photo_soft)
            clipToOutline = true
            val params = LinearLayout.LayoutParams(dp(64), dp(48))
            layoutParams = params
        }
        val fallback = TextView(this).apply {
            text = "FOTO"
            gravity = Gravity.CENTER
            textSize = 10f
            setTextColor(getColor(R.color.text_secondary))
        }
        frame.addView(fallback, FrameLayout.LayoutParams(-1, -1))
        val publicDestination = DestinationRepository.findPublicById(row.id)
        if (publicDestination != null) PublicDestinationPhotoUi.bindCard(this, frame, publicDestination, fallback, "FOTO")
        card.addView(frame)

        val details = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(8), 0, dp(4), 0) }
        details.addView(TextView(this).apply {
            text = row.name
            textSize = 14f
            setTextColor(getColor(R.color.cocoa_dark))
            setTypeface(typeface, Typeface.BOLD)
        })
        details.addView(TextView(this).apply {
            text = "${row.region.name} · ${row.category.name} · $label"
            textSize = 11f
            setTextColor(getColor(R.color.text_secondary))
            setPadding(0, dp(3), 0, 0)
        })
        card.addView(details, LinearLayout.LayoutParams(0, -2, 1f))

        if (row.featuredOrder != null) {
            val controls = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
            }
            val upDescription = when {
                reorderingFiltered -> "Kosongkan pencarian untuk mengubah urutan unggulan"
                moveUp == null -> "${row.name} sudah berada di urutan teratas"
                else -> "Pindahkan ${row.name} ke atas"
            }
            controls.addView(iconActionButton(R.drawable.ic_featured_move_up_outline, upDescription, !actionInFlight && !reorderingFiltered && moveUp != null) {
                moveUp?.let(::moveFeatured)
            })
            val downDescription = when {
                reorderingFiltered -> "Kosongkan pencarian untuk mengubah urutan unggulan"
                moveDown == null -> "${row.name} sudah berada di urutan terbawah"
                else -> "Pindahkan ${row.name} ke bawah"
            }
            controls.addView(iconActionButton(R.drawable.ic_featured_move_down_outline, downDescription, !actionInFlight && !reorderingFiltered && moveDown != null) {
                moveDown?.let(::moveFeatured)
            })
            controls.addView(iconActionButton(R.drawable.ic_featured_remove_outline, "Hapus ${row.name} dari wisata unggulan", !actionInFlight, destructive = true) {
                confirmChange(row, false)
            }, LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginStart = dp(2) })
            card.addView(controls)
        } else {
            val button = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                minWidth = dp(48)
                minimumWidth = dp(48)
                minHeight = dp(48)
                minimumHeight = dp(48)
                insetTop = 0
                insetBottom = 0
                isAllCaps = false
                textSize = 11f
                iconSize = dp(24)
                iconPadding = dp(4)
                icon = getDrawable(R.drawable.ic_plus_outline)
                text = "Tambah"
                contentDescription = "Tambahkan ${row.name} ke wisata unggulan"
                tooltipText = contentDescription
                isEnabled = !actionInFlight && !disableAdd
                setTextColor(getColor(R.color.cocoa))
                iconTint = getColorStateList(R.color.cocoa)
                strokeColor = getColorStateList(R.color.divider)
                setOnClickListener { confirmChange(row, true) }
            }
            card.addView(button)
        }
        return card.apply { layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) } }
    }

    private fun iconActionButton(
        iconId: Int,
        description: String,
        enabled: Boolean,
        destructive: Boolean = false,
        action: () -> Unit
    ): AppCompatImageButton {
        val iconColor = when {
            destructive -> getColor(R.color.terracotta)
            enabled -> getColor(R.color.cocoa_dark)
            else -> getColor(R.color.text_secondary)
        }
        val surfaceColor = when {
            destructive -> getColor(R.color.cream)
            enabled -> getColor(R.color.oat)
            else -> getColor(R.color.surface_soft)
        }
        val roundedSurface = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(12).toFloat()
            setColor(surfaceColor)
        }
        return AppCompatImageButton(this).apply {
            minimumWidth = dp(48)
            minimumHeight = dp(48)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
            setImageResource(iconId)
            imageTintList = ColorStateList.valueOf(iconColor)
            background = RippleDrawable(
                ColorStateList.valueOf(getColor(R.color.divider)),
                android.graphics.drawable.InsetDrawable(roundedSurface, dp(8)),
                roundedSurface.constantState?.newDrawable()?.mutate()
            )
            contentDescription = description
            tooltipText = description
            isEnabled = enabled
            isFocusable = true
            setOnClickListener { action() }
            layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
        }
    }

    private fun confirmChange(row: RemoteDestinationDto, featured: Boolean) {
        if (actionInFlight || verifiedIdentity == null) return
        AlertDialog.Builder(this)
            .setTitle(if (featured) "Tambahkan wisata?" else "Hapus dari unggulan?")
            .setMessage(if (featured) "${row.name} akan ditambahkan ke urutan terakhir. Maksimal lima wisata dapat ditampilkan." else "${row.name} hanya akan dilepas dari unggulan. Data, foto, dan publikasinya tetap tersimpan.")
            .setNegativeButton("Batal", null)
            .setPositiveButton(if (featured) "Tambahkan" else "Hapus") { _, _ -> update(row, featured) }
            .show()
    }

    private fun update(row: RemoteDestinationDto, featured: Boolean) {
        if (actionInFlight || verifiedIdentity == null) return
        val expectedIdentityId = verifiedIdentity?.id ?: return
        actionInFlight = true
        render()
        executor.execute {
            val result = runCatching {
                runBlocking {
                    when (val check = AdminAccess.verifyCurrentAdmin()) {
                        is AdminAccessVerification.Verified -> if (check.identity.id == expectedIdentityId)
                            repository.setFeatured(row, featured) else AdminFeaturedMutation.Rejected
                        AdminAccessVerification.Denied -> AdminFeaturedMutation.Rejected
                        AdminAccessVerification.TemporarilyUnavailable -> AdminFeaturedMutation.Unavailable
                    }
                }
            }.getOrElse { AdminFeaturedMutation.Unavailable }
            runOnUiThread {
                actionInFlight = false
                if (isFinishing || isDestroyed) return@runOnUiThread
                when (result) {
                    is AdminFeaturedMutation.Confirmed -> {
                        DestinationRepository.enqueueRefresh(applicationContext, force = true)
                        Snackbar.make(scroll, if (featured) "Wisata ditambahkan ke unggulan." else "Wisata dihapus dari unggulan.", Snackbar.LENGTH_SHORT).show()
                        load()
                    }
                    is AdminFeaturedMutation.Conflict -> {
                        Snackbar.make(scroll, "Data wisata berubah. Daftar dimuat ulang untuk ditinjau.", Snackbar.LENGTH_LONG).show(); load()
                    }
                    AdminFeaturedMutation.LimitReached -> Snackbar.make(scroll, "Maksimal lima wisata unggulan.", Snackbar.LENGTH_LONG).show().also { load() }
                    AdminFeaturedMutation.NotPublished -> Snackbar.make(scroll, "Hanya wisata yang dipublikasikan dapat dijadikan unggulan.", Snackbar.LENGTH_LONG).show().also { load() }
                    AdminFeaturedMutation.Rejected -> { verifiedIdentity = null; AdminAccess.returnToPublicHome(this) }
                    AdminFeaturedMutation.Unavailable -> {
                        Snackbar.make(scroll, "Perubahan belum dapat dipastikan. Muat ulang untuk memeriksa statusnya.", Snackbar.LENGTH_LONG).show(); load()
                    }
                    AdminFeaturedMutation.Missing -> {
                        Snackbar.make(scroll, "Wisata tidak ditemukan. Daftar dimuat ulang.", Snackbar.LENGTH_LONG).show(); load()
                    }
                }
            }
        }
    }

    private fun moveFeatured(request: AdminFeaturedPolicy.MoveRequest) {
        if (actionInFlight || verifiedIdentity == null) return
        val expectedIdentityId = verifiedIdentity?.id ?: return
        actionInFlight = true
        render()
        executor.execute {
            val result = runCatching {
                runBlocking {
                    when (val check = AdminAccess.verifyCurrentAdmin()) {
                        is AdminAccessVerification.Verified -> if (check.identity.id == expectedIdentityId)
                            repository.moveFeatured(request) else AdminFeaturedMoveMutation.Rejected
                        AdminAccessVerification.Denied -> AdminFeaturedMoveMutation.Rejected
                        AdminAccessVerification.TemporarilyUnavailable -> AdminFeaturedMoveMutation.Unavailable
                    }
                }
            }.getOrElse { AdminFeaturedMoveMutation.Unavailable }
            runOnUiThread {
                actionInFlight = false
                if (isFinishing || isDestroyed) return@runOnUiThread
                when (result) {
                    is AdminFeaturedMoveMutation.Confirmed -> {
                        rows = result.rows
                        DestinationRepository.enqueueRefresh(applicationContext, force = true)
                        val directionText = if (request.direction == AdminFeaturedPolicy.MoveDirection.UP) "ke atas" else "ke bawah"
                        Snackbar.make(scroll, "${request.destination.name} dipindahkan $directionText.", Snackbar.LENGTH_SHORT).show()
                        render()
                    }
                    is AdminFeaturedMoveMutation.Conflict -> {
                        result.rows?.let { rows = it }
                        Snackbar.make(scroll, "Urutan wisata berubah. Daftar dimuat ulang.", Snackbar.LENGTH_LONG).show()
                        if (result.rows == null) load() else render()
                    }
                    AdminFeaturedMoveMutation.Edge -> {
                        Snackbar.make(scroll, "Wisata sudah berada di posisi tersebut.", Snackbar.LENGTH_SHORT).show()
                        load()
                    }
                    AdminFeaturedMoveMutation.Rejected -> { verifiedIdentity = null; AdminAccess.returnToPublicHome(this) }
                    AdminFeaturedMoveMutation.Unavailable -> {
                        Snackbar.make(scroll, "Perubahan urutan belum dapat dipastikan. Daftar dimuat ulang.", Snackbar.LENGTH_LONG).show()
                        load()
                    }
                    AdminFeaturedMoveMutation.Missing, AdminFeaturedMoveMutation.NotFeatured, AdminFeaturedMoveMutation.NotPublished -> {
                        Snackbar.make(scroll, "Keanggotaan unggulan berubah. Daftar dimuat ulang.", Snackbar.LENGTH_LONG).show()
                        load()
                    }
                }
            }
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private sealed interface FeaturedLoad {
        data class Loaded(val identity: VerifiedIdentity, val read: AdminDestinationRead) : FeaturedLoad
        data object Unavailable : FeaturedLoad
        data object Denied : FeaturedLoad
    }
}
