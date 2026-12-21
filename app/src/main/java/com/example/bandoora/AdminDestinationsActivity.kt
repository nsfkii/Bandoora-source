package com.example.bandoora

import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.SpannableString
import android.text.style.StyleSpan
import android.graphics.Typeface
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import android.text.InputType
import android.util.LruCache
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.runBlocking
import java.util.concurrent.Executors

class AdminDestinationsActivity : AppCompatActivity() {
    private val executor = Executors.newSingleThreadExecutor()
    private val thumbnailExecutor = Executors.newFixedThreadPool(3)
    private val repository = AdminDashboardRepository()
    private val mediaRepository by lazy { AdminDestinationMediaRepository() }
    private val thumbnailCache = object : LruCache<String, Bitmap>(6 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount
    }
    private var loading = false
    private var hasLoaded = false
    @Volatile
    private var identityId: String? = null
    private var allRows: List<RemoteDestinationDto> = emptyList()
    private var filters = AdminDestinationPolicy.Filters()
    private var restoring = true
    @Volatile
    private var thumbnailGeneration = 0
    private val destinationThumbnailViews = mutableMapOf<String, ImageView>()
    private lateinit var search: EditText
    private lateinit var region: Spinner
    private lateinit var category: Spinner
    private lateinit var status: Spinner
    private lateinit var sort: Spinner
    private lateinit var rowsView: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ResponsiveUi.configureMenuTransitions(this)
        setContentView(R.layout.activity_admin_destinations)
        val scroll = findViewById<android.widget.ScrollView>(R.id.adminDestinationsScroll)
        val horizontalContentPadding = when {
            resources.configuration.smallestScreenWidthDp >= 600 -> 28
            resources.configuration.screenWidthDp < 360 -> 12
            else -> 20
        }
        scroll.getChildAt(0)?.setPadding(
            dp(horizontalContentPadding), scroll.getChildAt(0).paddingTop,
            dp(horizontalContentPadding), scroll.getChildAt(0).paddingBottom
        )
        ResponsiveUi.applyEdgeToEdgeWithBottomNav(this, scroll, findViewById(R.id.adminBottomNavigation))
        AdminNavigation.bind(this, "DESTINATIONS")
        search = findViewById(R.id.etAdminDestinationSearch)
        region = findViewById(R.id.spAdminRegion)
        category = findViewById(R.id.spAdminCategory)
        status = findViewById(R.id.spAdminStatus)
        sort = findViewById(R.id.spAdminSort)
        rowsView = findViewById(R.id.adminDestinationRows)
        setupSpinner(status, AdminDestinationPolicy.Status.values().map { it.label })
        setupSpinner(sort, AdminDestinationPolicy.Sort.values().map { it.label })
        val restored = savedInstanceState
        val restoredFilters = restored?.let {
            AdminDestinationPolicy.Filters(
                restored.getString(STATE_QUERY, ""), restored.getString(STATE_REGION), restored.getString(STATE_CATEGORY),
                AdminDestinationPolicy.Status.values().getOrElse(restored.getInt(STATE_STATUS, 0)) { AdminDestinationPolicy.Status.ALL },
                AdminDestinationPolicy.Sort.values().getOrElse(restored.getInt(STATE_SORT, 0)) { AdminDestinationPolicy.Sort.NEWEST }
            )
        }
        filters = AdminDestinationPolicy.initialFilters(
            intent.getBooleanExtra(EXTRA_RESET_FILTERS, false), intent.getStringExtra(EXTRA_STATUS), restoredFilters
        )
        // Dashboard filter directives are one-shot. Saved list state must win after later
        // recreation or ordinary tab navigation.
        intent.removeExtra(EXTRA_RESET_FILTERS)
        intent.removeExtra(EXTRA_STATUS)
        search.setText(filters.query)
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { if (!restoring) { filters = filters.copy(query = s?.toString().orEmpty()); renderRows() } }
            override fun afterTextChanged(s: Editable?) = Unit
        })
        findViewById<View>(R.id.btnAdminResetFilters).setOnClickListener { resetFilters() }
        findViewById<View>(R.id.btnAdminRefreshDestinations).setOnClickListener { load(true) }
        findViewById<View>(R.id.btnAdminRetryDestinations).setOnClickListener { load(true) }
        findViewById<View>(R.id.btnAdminAddFromList).setOnClickListener { openAddWizard() }
        restoring = false
        showDraftCreatedMessage(intent)
    }

    override fun onResume() {
        super.onResume()
        if (!loading && !hasLoaded) load(false) else verifyIdentityOnly()
    }

    fun reverifyFromNavigation() { if (hasLoaded) verifyIdentityOnly() else load(true) }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra(EXTRA_RESET_FILTERS, false)) {
            filters = AdminDestinationPolicy.dashboardFilters(AdminDestinationPolicy.statusFromIntent(intent.getStringExtra(EXTRA_STATUS)))
            restoring = true
            search.setText("")
            selectStatus(filters.status)
            selectRegion(null)
            selectCategory(null)
            selectSort(filters.sort)
            restoring = false
            renderRows()
            // Consume the explicit dashboard directive after applying it; do not let this
            // reused Intent override later user edits when Android recreates the Activity.
            intent.removeExtra(EXTRA_RESET_FILTERS)
            intent.removeExtra(EXTRA_STATUS)
        }
        if (intent.getBooleanExtra(EXTRA_REFRESH_LIST, false)) {
            intent.removeExtra(EXTRA_REFRESH_LIST)
            hasLoaded = false
            load(true)
        }
        showDraftCreatedMessage(intent)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString(STATE_QUERY, search.text.toString())
        outState.putString(STATE_REGION, filters.region)
        outState.putString(STATE_CATEGORY, filters.category)
        outState.putInt(STATE_STATUS, filters.status.ordinal)
        outState.putInt(STATE_SORT, filters.sort.ordinal)
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        executor.shutdownNow()
        thumbnailExecutor.shutdownNow()
        thumbnailCache.evictAll()
        destinationThumbnailViews.clear()
        allRows = emptyList()
        super.onDestroy()
    }

    private fun load(force: Boolean) {
        if (loading || isFinishing || isDestroyed) return
        loading = true
        showState(loading = true)
        executor.execute {
            val response = runCatching { runBlocking {
                when (val access = AdminAccess.verifyCurrentAdmin()) {
                    is AdminAccessVerification.Verified -> DestinationLoad.Loaded(access.identity, repository.fetchDestinations())
                    AdminAccessVerification.TemporarilyUnavailable -> DestinationLoad.Retry
                    AdminAccessVerification.Denied -> DestinationLoad.Denied
                }
            } }.getOrElse { DestinationLoad.Retry }
            runOnUiThread {
                loading = false
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (response == DestinationLoad.Retry) {
                    allRows = emptyList(); identityId = null; hasLoaded = false
                    showState(error = true, message = AdminAccess.connectionMessage(this))
                    return@runOnUiThread
                }
                if (response == DestinationLoad.Denied) {
                    allRows = emptyList(); identityId = null; thumbnailGeneration++; thumbnailCache.evictAll()
                    destinationThumbnailViews.values.forEach(::showDestinationPlaceholder)
                    AdminAccess.returnToPublicHome(this)
                    return@runOnUiThread
                }
                response as DestinationLoad.Loaded
                val identity = response.identity
                    if (identityId != null && identityId != identity.id) {
                        allRows = emptyList()
                        thumbnailGeneration++
                        thumbnailCache.evictAll()
                    }
                identityId = identity.id
                when (val result = response.read) {
                    is AdminDestinationRead.Success -> {
                        hasLoaded = true
                        allRows = result.rows
                        setupReferenceSpinners()
                        showState(loading = false)
                        renderRows()
                    }
                    AdminDestinationRead.Unavailable -> {
                        hasLoaded = false
                        showState(error = true, message = "Data wisata belum dapat dimuat. Periksa koneksi lalu coba lagi.")
                        if (force) Snackbar.make(findViewById(R.id.adminDestinationsScroll), "Data wisata belum dapat dimuat.", Snackbar.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

    private fun verifyIdentityOnly() {
        if (loading || isFinishing || isDestroyed) return
        loading = true
        showState(loading = true)
        executor.execute {
            val check = runCatching { runBlocking { AdminAccess.verifyCurrentAdmin() } }
                .getOrElse { AdminAccessVerification.TemporarilyUnavailable }
            runOnUiThread {
                loading = false
                if (isFinishing || isDestroyed) return@runOnUiThread
                when (check) {
                    AdminAccessVerification.Denied -> {
                        allRows = emptyList(); identityId = null; hasLoaded = false
                        thumbnailGeneration++; thumbnailCache.evictAll()
                        AdminAccess.returnToPublicHome(this)
                    }
                    AdminAccessVerification.TemporarilyUnavailable -> {
                        allRows = emptyList(); identityId = null; hasLoaded = false
                        thumbnailGeneration++; thumbnailCache.evictAll()
                        showState(error = true, message = AdminAccess.connectionMessage(this))
                    }
                    is AdminAccessVerification.Verified -> if (identityId != null && identityId != check.identity.id) {
                        allRows = emptyList(); thumbnailGeneration++; thumbnailCache.evictAll()
                        identityId = check.identity.id; hasLoaded = false; load(false)
                    } else { showState(); renderRows() }
                }
            }
        }
    }

    private fun showState(loading: Boolean = false, error: Boolean = false, message: String = "Data wisata Admin belum dapat dimuat.") {
        findViewById<View>(R.id.btnAdminRefreshDestinations).isEnabled = !loading
        findViewById<View>(R.id.btnAdminRetryDestinations).isEnabled = !loading
        if (error) findViewById<TextView>(R.id.tvAdminDestinationsError).text = message
        findViewById<View>(R.id.adminDestinationsLoading).visibility = if (loading) View.VISIBLE else View.GONE
        findViewById<View>(R.id.adminDestinationsError).visibility = if (error) View.VISIBLE else View.GONE
        if (loading || error) {
            rowsView.visibility = View.GONE
            findViewById<View>(R.id.adminDestinationsEmpty).visibility = View.GONE
            findViewById<View>(R.id.tvAdminDestinationCount).visibility = View.GONE
        }
    }

    private fun setupReferenceSpinners() {
        restoring = true
        val regions = listOf("Semua wilayah") + allRows.map { it.regionCode to it.region.name }.distinctBy { it.first }.sortedBy { it.second.lowercase() }.map { "${it.second} · ${it.first}" }
        val categories = listOf("Semua kategori") + allRows.map { it.categoryCode to it.category.name }.distinctBy { it.first }.sortedBy { it.second.lowercase() }.map { "${it.second} · ${it.first}" }
        setupSpinner(region, regions); setupSpinner(category, categories)
        selectRegion(filters.region); selectCategory(filters.category); selectStatus(filters.status); selectSort(filters.sort)
        region.onItemSelectedListener = spinnerListener { pos -> if (!restoring) { filters = filters.copy(region = if (pos == 0) null else allRows.map { it.regionCode to it.region.name }.distinctBy { it.first }.sortedBy { it.second.lowercase() }.getOrNull(pos - 1)?.first); renderRows() } }
        category.onItemSelectedListener = spinnerListener { pos -> if (!restoring) { filters = filters.copy(category = if (pos == 0) null else allRows.map { it.categoryCode to it.category.name }.distinctBy { it.first }.sortedBy { it.second.lowercase() }.getOrNull(pos - 1)?.first); renderRows() } }
        status.onItemSelectedListener = spinnerListener { pos -> if (!restoring) { filters = filters.copy(status = AdminDestinationPolicy.Status.values().getOrElse(pos) { AdminDestinationPolicy.Status.ALL }); renderRows() } }
        sort.onItemSelectedListener = spinnerListener { pos -> if (!restoring) { filters = filters.copy(sort = AdminDestinationPolicy.Sort.values().getOrElse(pos) { AdminDestinationPolicy.Sort.NEWEST }); renderRows() } }
        restoring = false
    }

    private fun regionCodeAt(position: Int) = allRows.map { it.regionCode to it.region.name }.distinctBy { it.first }.sortedBy { it.second.lowercase() }.getOrNull(position - 1)?.first
    private fun categoryCodeAt(position: Int) = allRows.map { it.categoryCode to it.category.name }.distinctBy { it.first }.sortedBy { it.second.lowercase() }.getOrNull(position - 1)?.first
    private fun setupSpinner(spinner: Spinner, values: List<String>) {
        spinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, values)
    }
    private fun spinnerListener(onSelected: (Int) -> Unit) = object : android.widget.AdapterView.OnItemSelectedListener {
        override fun onNothingSelected(parent: android.widget.AdapterView<*>?) = Unit
        override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) {
            // Spinner can deliver a queued callback for a previous programmatic selection
            // after a Dashboard filter has already selected a newer item.
            if (parent != null && AdminDestinationPolicy.isCurrentSpinnerSelection(position, parent.selectedItemPosition)) {
                onSelected(position)
            }
        }
    }
    private fun selectRegion(code: String?) { region.setSelection(if (code == null) 0 else (1 + allRows.map { it.regionCode to it.region.name }.distinctBy { it.first }.sortedBy { it.second.lowercase() }.indexOfFirst { it.first == code }).coerceAtLeast(0)) }
    private fun selectCategory(code: String?) { category.setSelection(if (code == null) 0 else (1 + allRows.map { it.categoryCode to it.category.name }.distinctBy { it.first }.sortedBy { it.second.lowercase() }.indexOfFirst { it.first == code }).coerceAtLeast(0)) }
    private fun selectStatus(value: AdminDestinationPolicy.Status) { status.setSelection(value.ordinal) }
    private fun selectSort(value: AdminDestinationPolicy.Sort) { sort.setSelection(value.ordinal) }

    private fun resetFilters() {
        restoring = true
        filters = AdminDestinationPolicy.Filters()
        search.setText(""); selectRegion(null); selectCategory(null); selectStatus(filters.status); selectSort(filters.sort)
        restoring = false; renderRows()
    }

    private fun renderRows() {
        val generation = ++thumbnailGeneration
        destinationThumbnailViews.clear()
        val filtered = AdminDestinationPolicy.filter(allRows, filters)
        val state = AdminDestinationPolicy.content(false, false, filtered.size)
        rowsView.removeAllViews()
        findViewById<TextView>(R.id.tvAdminDestinationCount).apply {
            text = "${filtered.size} dari ${allRows.size} wisata"
            visibility = View.VISIBLE
        }
        findViewById<TextView>(R.id.adminDestinationsEmpty).apply {
            text = if (allRows.isEmpty()) "Belum ada destinasi di database." else "Tidak ada wisata yang sesuai dengan pencarian atau filter."
            visibility = if (state == AdminDestinationPolicy.Content.EMPTY) View.VISIBLE else View.GONE
        }
        rowsView.visibility = if (state == AdminDestinationPolicy.Content.READY) View.VISIBLE else View.GONE
        filtered.forEach { rowsView.addView(destinationRow(it, generation), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(6) }) }
        if (state == AdminDestinationPolicy.Content.READY) loadDestinationThumbnails(filtered, generation)
    }

    private fun destinationRow(row: RemoteDestinationDto, generation: Int): View = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL
        val narrow = resources.configuration.screenWidthDp < 360
        val horizontalCardPadding = if (resources.configuration.smallestScreenWidthDp >= 600) 12 else 10
        setPadding(dp(horizontalCardPadding), dp(8), dp(horizontalCardPadding), dp(8)); background = getDrawable(R.drawable.bg_card)
        isClickable = true; isFocusable = true; foreground = getDrawable(R.drawable.bg_admin_destination_ripple)
        contentDescription = "Detail ${row.name}, ${row.publicationStatus}"
        val (thumbnailWidth, thumbnailHeight) = destinationThumbnailSize()
        val actionWidth = destinationActionWidth()
        val icon = ImageView(this@AdminDestinationsActivity).apply {
            background = GradientDrawable().apply {
                setColor(getColor(R.color.oat))
                cornerRadius = dp(12).toFloat()
            }
            clipToOutline = true
            scaleType = ImageView.ScaleType.CENTER_CROP
            setImageResource(R.drawable.ic_admin_destination)
            setColorFilter(getColor(R.color.cocoa))
            contentDescription = "Foto utama ${row.name}; ${AdminDestinationPolicy.statusLabel(row.publicationStatus)}"
            tag = DestinationThumbnailBinding(generation, row.id, null)
        }
        destinationThumbnailViews[row.id] = icon
        addView(icon, LinearLayout.LayoutParams(dp(thumbnailWidth), dp(thumbnailHeight)))
        val info = LinearLayout(this@AdminDestinationsActivity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(if (narrow) 6 else 8), 0, dp(2), 0)
        }
        info.addView(text(row.name, 15f, R.color.cocoa_dark, true))
        info.addView(text("${row.region.name} · ${row.category.name}", 12f, R.color.text_secondary))
        info.addView(text(row.priceInformation?.takeIf(String::isNotBlank) ?: if (row.priceType == "FREE") "Gratis" else "Harga belum diisi", 12f, R.color.text_primary))
        info.addView(text("Publikasi: ${AdminDestinationPolicy.statusLabel(row.publicationStatus)}", 11f, R.color.cocoa, true))
        info.addView(text("Operasional: ${AdminDestinationPolicy.operationalLabel(row.operationalStatus)}", 11f, R.color.text_secondary))
        addView(info, LinearLayout.LayoutParams(0, -2, 1f))
        val actions = LinearLayout(this@AdminDestinationsActivity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = android.view.Gravity.CENTER_HORIZONTAL
        }
        actions.addView(actionButton(
            iconRes = R.drawable.ic_photo_preview,
            description = "Detail wisata",
            backgroundColor = R.color.white,
            textColor = R.color.cocoa,
            disabledBackgroundColor = R.color.cream,
            disabledTextColor = R.color.text_secondary,
            strokeColor = R.color.cocoa,
        ).apply {
            setOnClickListener { openAdminDetail(row) }
        }, actionButtonLayoutParams())
        actions.addView(actionButton(
            iconRes = R.drawable.ic_admin_edit,
            description = "Edit wisata",
            backgroundColor = R.color.cocoa,
            textColor = R.color.white,
            disabledBackgroundColor = R.color.text_secondary,
            disabledTextColor = R.color.cream,
        ).apply {
            setOnClickListener {
                startActivity(Intent(this@AdminDestinationsActivity, AdminDestinationCreateActivity::class.java)
                    .putExtra(AdminDestinationCreateActivity.EXTRA_DESTINATION_ID, row.id))
                ResponsiveUi.applyPageTransition(this@AdminDestinationsActivity)
            }
        }, actionButtonLayoutParams())
        actions.addView(actionButton(
            iconRes = R.drawable.ic_admin_status,
            description = "Kelola status",
            backgroundColor = R.color.oat,
            textColor = R.color.cocoa_dark,
            disabledBackgroundColor = R.color.cream,
            disabledTextColor = R.color.text_secondary,
        ).apply {
            setOnClickListener { showPublicationActions(row, ::runStatusAction) }
        }, actionButtonLayoutParams())
        addView(actions, LinearLayout.LayoutParams(dp(actionWidth), -2))
        setOnClickListener { startActivity(Intent(this@AdminDestinationsActivity, AdminDestinationDetailActivity::class.java).putExtra(AdminDestinationDetailActivity.EXTRA_ID, row.id)); ResponsiveUi.applyPageTransition(this@AdminDestinationsActivity) }
    }

    private fun destinationThumbnailSize(): Pair<Int, Int> = when {
        resources.configuration.smallestScreenWidthDp >= 600 -> 144 to 81
        resources.configuration.screenWidthDp < 360 -> 96 to 54
        else -> 112 to 63
    }

    private fun destinationActionWidth(): Int = 56

    private fun loadDestinationThumbnails(rows: List<RemoteDestinationDto>, generation: Int) {
        val expectedIdentity = identityId ?: return
        if (rows.isEmpty()) return
        val views = destinationThumbnailViews.toMap()
        thumbnailExecutor.execute {
            val mainMetadata = runCatching { runBlocking {
                val access = AdminAccess.verifyCurrentAdmin()
                if (access !is AdminAccessVerification.Verified || access.identity.id != expectedIdentity) null
                else mediaRepository.fetchMainMetadata(rows.map { it.id })
            } }.getOrNull() ?: return@execute

            runOnUiThread {
                if (isFinishing || isDestroyed || thumbnailGeneration != generation || identityId != expectedIdentity) return@runOnUiThread
                rows.forEach { row ->
                    val image = views[row.id] ?: return@forEach
                    val metadata = mainMetadata[row.id] ?: return@forEach
                    val binding = DestinationThumbnailBinding(generation, row.id, metadata.storageObjectPath)
                    image.tag = binding
                    val cached = thumbnailCache.get(metadata.storageObjectPath)
                    if (cached != null) {
                        showLoadedThumbnail(image, binding, cached)
                    } else {
                        thumbnailExecutor.execute {
                            val bitmap = runCatching {
                                runBlocking { mediaRepository.loadPrivateImage(metadata.storageObjectPath) }
                                    ?.let(::decodeDestinationThumbnail)
                            }.getOrNull()
                            if (bitmap != null) thumbnailCache.put(metadata.storageObjectPath, bitmap)
                            showThumbnailResult(image, binding, bitmap)
                        }
                    }
                }
            }
        }
    }

    private fun showThumbnailResult(image: ImageView, binding: DestinationThumbnailBinding, bitmap: Bitmap?) {
        image.post {
            if (isFinishing || isDestroyed || image.tag != binding || thumbnailGeneration != binding.generation) return@post
            if (bitmap == null) {
                showDestinationPlaceholder(image)
            } else {
                image.clearColorFilter()
                image.scaleType = ImageView.ScaleType.CENTER_CROP
                image.setImageBitmap(bitmap)
            }
        }
    }

    private fun showLoadedThumbnail(image: ImageView, binding: DestinationThumbnailBinding, bitmap: Bitmap) {
        if (image.tag != binding || thumbnailGeneration != binding.generation) return
        image.clearColorFilter()
        image.scaleType = ImageView.ScaleType.CENTER_CROP
        image.setImageBitmap(bitmap)
    }

    private fun showDestinationPlaceholder(image: ImageView) {
        image.background = GradientDrawable().apply {
            setColor(getColor(R.color.oat))
            cornerRadius = dp(12).toFloat()
        }
        image.scaleType = ImageView.ScaleType.CENTER_INSIDE
        image.setImageResource(R.drawable.ic_admin_destination)
        image.setColorFilter(getColor(R.color.cocoa))
    }

    private fun decodeDestinationThumbnail(bytes: ByteArray): Bitmap? {
        if (bytes.isEmpty() || bytes.size > AdminDestinationMediaRepository.MAX_BYTES) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (maxOf(bounds.outWidth / sample, bounds.outHeight / sample) > 480) sample *= 2
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
    }

    private fun openAdminDetail(row: RemoteDestinationDto) {
        startActivity(Intent(this, AdminDestinationDetailActivity::class.java)
            .putExtra(AdminDestinationDetailActivity.EXTRA_ID, row.id))
        ResponsiveUi.applyPageTransition(this)
    }

    private fun actionButton(
        iconRes: Int,
        description: String,
        backgroundColor: Int,
        textColor: Int,
        disabledBackgroundColor: Int,
        disabledTextColor: Int,
        strokeColor: Int? = null
    ): android.widget.FrameLayout {
        val visualButton = android.widget.FrameLayout(this)
        val visualBackground = GradientDrawable().apply {
            setColor(getColor(backgroundColor))
            cornerRadius = dp(9).toFloat()
            strokeColor?.let { setStroke(dp(1), getColor(it)) }
        }
        visualButton.background = visualBackground
        val actionIcon = ImageView(this).apply {
            setImageResource(iconRes)
            imageTintList = ColorStateList.valueOf(getColor(textColor))
            scaleType = ImageView.ScaleType.FIT_CENTER
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        visualButton.addView(actionIcon, android.widget.FrameLayout.LayoutParams(
            dp(20), dp(20), android.view.Gravity.CENTER
        ))
        return object : android.widget.FrameLayout(this) {
            override fun setEnabled(enabled: Boolean) {
                super.setEnabled(enabled)
                actionIcon.imageTintList = ColorStateList.valueOf(
                    getColor(if (enabled) textColor else disabledTextColor)
                )
                visualBackground.setColor(getColor(if (enabled) backgroundColor else disabledBackgroundColor))
                if (strokeColor != null) {
                    visualBackground.setStroke(dp(1), getColor(if (enabled) strokeColor else R.color.divider))
                }
            }
        }.apply {
            minimumWidth = dp(48)
            minimumHeight = dp(48)
            isClickable = true
            isFocusable = true
            contentDescription = description
            tooltipText = description
            foreground = getDrawable(R.drawable.bg_admin_action_touch_ripple)
            accessibilityDelegate = object : View.AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(host: View, info: android.view.accessibility.AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.className = android.widget.Button::class.java.name
                }
            }
            addView(visualButton, android.widget.FrameLayout.LayoutParams(
                dp(36), dp(36), android.view.Gravity.CENTER
            ))
        }
    }

    private fun actionButtonLayoutParams() = LinearLayout.LayoutParams(-1, dp(48))

    private fun showPublicationActions(row: RemoteDestinationDto, perform: (RemoteDestinationDto, AdminDestinationPolicy.PublicationAction) -> Unit) {
        val actions = AdminDestinationPolicy.actions(row.publicationStatus)
        if (actions.isEmpty()) return
        AlertDialog.Builder(this).setTitle("Status publikasi")
            .setItems(actions.map { it.label }.toTypedArray()) { _, index ->
                val action = actions[index]
                if (action == AdminDestinationPolicy.PublicationAction.DELETE) showTypedDeleteConfirmation(row, perform)
                else AlertDialog.Builder(this).setTitle(action.label)
                    .setMessage("${action.explanation}\n\nTujuan: ${row.name}")
                    .setNegativeButton("Batal", null)
                    .setPositiveButton(action.label) { _, _ -> perform(row, action) }.show()
            }.setNegativeButton("Batal", null).show()
    }

    private fun showTypedDeleteConfirmation(row: RemoteDestinationDto, perform: (RemoteDestinationDto, AdminDestinationPolicy.PublicationAction) -> Unit) {
        val input = EditText(this).apply {
            hint = "Ketik nama wisata untuk mengonfirmasi"
            inputType = InputType.TYPE_CLASS_TEXT
            setSingleLine(true)
        }
        val dialog = AlertDialog.Builder(this).setTitle("Hapus permanen")
            .setMessage("Destinasi terarsip ini tidak dapat dipulihkan. Favorit yang merujuk padanya juga akan terhapus. Pastikan foto dan metadata telah ditangani melalui pengelolaan media.\n\nKetik tepat: ${row.name}")
            .setView(input).setNegativeButton("Batal", null)
            .setPositiveButton("Hapus permanen", null).create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = false
            input.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = s?.toString() == row.name
                }
                override fun afterTextChanged(s: Editable?) = Unit
            })
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                if (input.text.toString() == row.name) { dialog.dismiss(); perform(row, AdminDestinationPolicy.PublicationAction.DELETE) }
            }
        }
        dialog.show()
    }

    private fun runStatusAction(row: RemoteDestinationDto, action: AdminDestinationPolicy.PublicationAction) {
        if (loading || isFinishing || isDestroyed) return
        loading = true
        showState(loading = true)
        executor.execute {
            val outcome = runCatching { runBlocking {
                when (AdminAccess.verifyCurrentAdmin()) {
                    is AdminAccessVerification.Verified -> if (action == AdminDestinationPolicy.PublicationAction.DELETE)
                        repository.permanentlyDeleteArchived(row, row.name) else repository.changePublicationStatus(row, action.target ?: return@runBlocking null)
                    else -> null
                }
            } }.getOrNull()
            runOnUiThread {
                loading = false
                if (isFinishing || isDestroyed) return@runOnUiThread
                when (outcome) {
                    is AdminDestinationStatusResult.Confirmed -> {
                        DestinationRepository.enqueueRefresh(applicationContext, force = true)
                        Snackbar.make(findViewById(R.id.adminDestinationsScroll), "Status wisata berhasil diperbarui.", Snackbar.LENGTH_LONG).show()
                    }
                    AdminDestinationDeleteResult.Confirmed -> Snackbar.make(findViewById(R.id.adminDestinationsScroll), "Wisata berhasil dihapus permanen.", Snackbar.LENGTH_LONG).show()
                    AdminDestinationDeleteResult.BlockedByMedia -> Snackbar.make(findViewById(R.id.adminDestinationsScroll), "Hapus media wisata melalui alur pengelolaan media terlebih dahulu.", Snackbar.LENGTH_LONG).show()
                    AdminDestinationDeleteResult.DependencyCheckUnavailable -> Snackbar.make(findViewById(R.id.adminDestinationsScroll), "Dependensi media belum dapat diverifikasi. Tidak ada penghapusan dilakukan.", Snackbar.LENGTH_LONG).show()
                    is AdminDestinationStatusResult.Conflict, is AdminDestinationDeleteResult.Conflict -> Snackbar.make(findViewById(R.id.adminDestinationsScroll), "Data berubah oleh Admin lain. Muat ulang sebelum melanjutkan.", Snackbar.LENGTH_LONG).show()
                    is AdminDestinationStatusResult.Ambiguous, is AdminDestinationDeleteResult.Ambiguous -> Snackbar.make(findViewById(R.id.adminDestinationsScroll), "Hasil perubahan belum dapat dipastikan. Muat ulang data sebelum tindakan berikutnya.", Snackbar.LENGTH_LONG).show()
                    is AdminDestinationStatusResult.Rejected, is AdminDestinationDeleteResult.Rejected -> Snackbar.make(findViewById(R.id.adminDestinationsScroll), "Server menolak tindakan. Periksa status dan akses Admin.", Snackbar.LENGTH_LONG).show()
                    AdminDestinationDeleteResult.Missing -> Snackbar.make(findViewById(R.id.adminDestinationsScroll), "Wisata tidak ditemukan.", Snackbar.LENGTH_LONG).show()
                    AdminDestinationStatusResult.Missing -> Snackbar.make(findViewById(R.id.adminDestinationsScroll), "Wisata tidak ditemukan.", Snackbar.LENGTH_LONG).show()
                    null -> Snackbar.make(findViewById(R.id.adminDestinationsScroll), "Akses Admin atau koneksi perlu diverifikasi kembali.", Snackbar.LENGTH_LONG).show()
                }
                hasLoaded = false
                load(true)
            }
        }
    }

    private fun text(value: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = value; textSize = size; setTextColor(getColor(color)); if (bold) setTypeface(null, android.graphics.Typeface.BOLD); setPadding(0, dp(2), 0, dp(2))
    }
    private fun openAddWizard() { startActivity(Intent(this, AdminDestinationCreateActivity::class.java)); ResponsiveUi.applyPageTransition(this) }
    private fun showDraftCreatedMessage(source: Intent) {
        val name = source.getStringExtra(EXTRA_CREATED_NAME) ?: return
        source.removeExtra(EXTRA_CREATED_NAME)
        Snackbar.make(findViewById(R.id.adminDestinationsScroll), "Draft \"$name\" berhasil disimpan.", Snackbar.LENGTH_LONG).show()
    }
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    companion object {
        const val EXTRA_STATUS = "admin_destination_status"
        const val EXTRA_RESET_FILTERS = "admin_destination_reset_filters"
        const val EXTRA_REFRESH_LIST = "admin_destination_refresh_after_create"
        const val EXTRA_CREATED_NAME = "admin_destination_created_name"
        private const val STATE_QUERY = "query"
        private const val STATE_REGION = "region"
        private const val STATE_CATEGORY = "category"
        private const val STATE_STATUS = "status"
        private const val STATE_SORT = "sort"
    }
}

private sealed interface DestinationLoad {
    data class Loaded(val identity: VerifiedIdentity, val read: AdminDestinationRead) : DestinationLoad
    data object Retry : DestinationLoad
    data object Denied : DestinationLoad
}

private data class DestinationThumbnailBinding(
    val generation: Int,
    val destinationId: String,
    val storagePath: String?
)

class AdminDestinationDetailActivity : AppCompatActivity() {
    private val executor = Executors.newSingleThreadExecutor()
    private val repository = AdminDashboardRepository()
    private val mediaRepository by lazy { AdminDestinationMediaRepository() }
    private var loading = false
    private var currentRow: RemoteDestinationDto? = null
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ResponsiveUi.configureMenuTransitions(this); setContentView(R.layout.activity_admin_destination_detail)
        val scroll = findViewById<android.widget.ScrollView>(R.id.adminDetailScroll)
        ResponsiveUi.applyEdgeToEdgeWithBottomNav(this, scroll, findViewById(R.id.adminBottomNavigation))
        AdminNavigation.bind(this, "DESTINATIONS")
        findViewById<View>(R.id.btnAdminDetailRetry).setOnClickListener { load() }
        findViewById<View>(R.id.btnAdminPublicationActions).setOnClickListener { currentRow?.let(::showPublicationActions) }
        findViewById<View>(R.id.btnAdminEditFuture).setOnClickListener {
            startActivity(Intent(this, AdminDestinationCreateActivity::class.java)
                .putExtra(AdminDestinationCreateActivity.EXTRA_DESTINATION_ID, intent.getStringExtra(EXTRA_ID)))
            ResponsiveUi.applyPageTransition(this)
        }
    }
    override fun onResume() { super.onResume(); load() }
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        loading = false
        load()
    }
    override fun onDestroy() { executor.shutdownNow(); super.onDestroy() }
    private fun load() {
        if (loading) return
        loading = true
        findViewById<View>(R.id.adminDestinationDetailLoading).visibility = View.VISIBLE
        findViewById<View>(R.id.adminDestinationDetailContent).visibility = View.GONE
        findViewById<View>(R.id.adminDestinationDetailError).visibility = View.GONE
        findViewById<View>(R.id.btnAdminDetailRetry).visibility = View.GONE
        executor.execute {
            val result = runCatching { runBlocking {
                when (val access = AdminAccess.verifyCurrentAdmin()) {
                    is AdminAccessVerification.Verified -> DetailLoad.Lookup(repository.fetchDestination(intent.getStringExtra(EXTRA_ID).orEmpty()))
                    AdminAccessVerification.TemporarilyUnavailable -> DetailLoad.Retry
                    AdminAccessVerification.Denied -> DetailLoad.Denied
                }
            } }.getOrElse { DetailLoad.Retry }
            runOnUiThread {
                loading = false
                if (isFinishing || isDestroyed) return@runOnUiThread
                findViewById<View>(R.id.adminDestinationDetailLoading).visibility = View.GONE
                when (result) {
                    DetailLoad.Denied -> AdminAccess.returnToPublicHome(this)
                    DetailLoad.Retry -> showDetailError(AdminAccess.connectionMessage(this), retry = true)
                    is DetailLoad.Lookup -> when (val lookup = result.result) {
                    AdminDestinationLookup.Unavailable -> showDetailError("Data wisata belum dapat dimuat.", retry = true)
                    AdminDestinationLookup.Missing -> showDetailError("Destinasi tidak ditemukan atau sudah tidak tersedia.", retry = false)
                    is AdminDestinationLookup.Found -> renderDetail(lookup.row)
                    }
                }
                intent.getStringExtra(EXTRA_EDITED_NAME)?.let { name ->
                    intent.removeExtra(EXTRA_EDITED_NAME)
                    Snackbar.make(findViewById(R.id.adminDetailScroll), "Perubahan \"$name\" berhasil disimpan.", Snackbar.LENGTH_LONG).show()
                }
                if (intent.getBooleanExtra(EXTRA_CLEANUP_PENDING, false)) {
                    intent.removeExtra(EXTRA_CLEANUP_PENDING)
                    Snackbar.make(findViewById(R.id.adminDetailScroll),
                        "Perubahan foto tersimpan; pembersihan objek lama masih menunggu konfirmasi worker.", Snackbar.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun showDetailError(message: String, retry: Boolean) {
        findViewById<TextView>(R.id.adminDestinationDetailError).apply { text = message; visibility = View.VISIBLE }
        findViewById<View>(R.id.btnAdminDetailRetry).visibility = if (retry) View.VISIBLE else View.GONE
    }

    private fun renderDetail(row: RemoteDestinationDto) {
                    currentRow = row
                    findViewById<View>(R.id.adminDestinationDetailContent).visibility = View.VISIBLE
                    findViewById<TextView>(R.id.tvAdminDetailName).text = row.name
                    findViewById<TextView>(R.id.tvAdminDetailStatus).text = boldColonLabels(
                        "Status publikasi: ${AdminDestinationPolicy.statusLabel(row.publicationStatus)}"
                    )
                    findViewById<TextView>(R.id.tvAdminDetailFields).text = boldColonLabels(buildString {
                        appendLine("Wilayah: ${row.region.name} (${row.regionCode})")
                        appendLine("Kategori: ${row.category.name} (${row.categoryCode})"); appendLine("Alamat: ${row.address ?: "Belum diisi"}")
                        appendLine("Tipe harga: ${if (row.priceType == "FREE") "Gratis" else "Berbayar"}")
                        appendLine("Informasi harga: ${row.priceInformation ?: "Belum diisi"}")
                        appendLine("Status operasional: ${AdminDestinationPolicy.operationalLabel(row.operationalStatus)}")
                        appendLine("Jam operasional: ${row.operatingHours ?: "Belum diisi"}"); appendLine("Fasilitas: ${row.facilities.joinToString().ifBlank { "Belum diisi" }}")
                        append("Koordinat: ${row.latitude?.toString() ?: "—"}, ${row.longitude?.toString() ?: "—"}")
                    })
                    findViewById<TextView>(R.id.tvAdminDetailAdminFields).text = boldColonLabels(buildString {
                        appendLine("ID: ${row.id}")
                        appendLine("Slug: ${row.slug}")
                        appendLine("Urutan unggulan: ${row.featuredOrder?.toString() ?: "Tidak ditetapkan"}")
                        appendLine("Dibuat: ${AdminDetailTimestampFormatter.format(row.createdAt)}")
                        append("Diperbarui: ${AdminDetailTimestampFormatter.format(row.updatedAt)}")
                    })
                    findViewById<TextView>(R.id.tvAdminDetailShortDescription).text = row.shortDescription ?: "Belum diisi"
                    findViewById<TextView>(R.id.tvAdminDetailFullDescription).text = row.fullDescription ?: "Belum diisi"
                    loadPrivateDestinationPhotos(row)
    }

    private fun loadPrivateDestinationPhotos(row: RemoteDestinationDto) {
        val container = findViewById<android.widget.LinearLayout>(R.id.adminDetailPhotos)
        container.removeAllViews()
        executor.execute {
            val rows = runCatching { runBlocking {
                val access = AdminAccess.verifyCurrentAdmin()
                if (access !is AdminAccessVerification.Verified) null else mediaRepository.fetchMetadata(row.id)
            } }.getOrNull()
            runOnUiThread {
                if (isFinishing || isDestroyed || currentRow?.id != row.id) return@runOnUiThread
                if (rows == null) {
                    container.addView(TextView(this).apply { text = "Foto tersimpan belum dapat dimuat."; setTextColor(getColor(R.color.text_secondary)) })
                } else AdminPrivatePhotoViews.render(this, container, rows, mediaRepository, executor)
            }
        }
    }

    private fun showPublicationActions(row: RemoteDestinationDto) {
        val actions = AdminDestinationPolicy.actions(row.publicationStatus)
        if (actions.isEmpty() || loading) return
        AlertDialog.Builder(this).setTitle("Status publikasi")
            .setItems(actions.map { it.label }.toTypedArray()) { _, index ->
                val action = actions[index]
                if (action == AdminDestinationPolicy.PublicationAction.DELETE) confirmPermanentDelete(row)
                else AlertDialog.Builder(this).setTitle(action.label)
                    .setMessage("${action.explanation}\n\nTujuan: ${row.name}")
                    .setNegativeButton("Batal", null)
                    .setPositiveButton(action.label) { _, _ -> runPublicationAction(row, action) }.show()
            }.setNegativeButton("Batal", null).show()
    }

    private fun confirmPermanentDelete(row: RemoteDestinationDto) {
        if (row.publicationStatus != "ARCHIVED") return
        val input = EditText(this).apply { hint = "Ketik nama wisata"; inputType = InputType.TYPE_CLASS_TEXT; setSingleLine(true) }
        val dialog = AlertDialog.Builder(this).setTitle("Hapus permanen")
            .setMessage("Tindakan ini tidak dapat dibatalkan. Favorit terkait juga terhapus. Penghapusan diblokir jika metadata foto atau objek Storage masih ada.\n\nKetik tepat: ${row.name}")
            .setView(input).setNegativeButton("Batal", null).setPositiveButton("Hapus permanen", null).create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = false
            input.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = s?.toString() == row.name }
                override fun afterTextChanged(s: Editable?) = Unit
            })
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                if (input.text.toString() == row.name) { dialog.dismiss(); runPublicationAction(row, AdminDestinationPolicy.PublicationAction.DELETE) }
            }
        }
        dialog.show()
    }

    private fun runPublicationAction(row: RemoteDestinationDto, action: AdminDestinationPolicy.PublicationAction) {
        if (loading || isFinishing || isDestroyed) return
        loading = true
        findViewById<View>(R.id.adminDestinationDetailLoading).visibility = View.VISIBLE
        findViewById<View>(R.id.adminDestinationDetailContent).visibility = View.GONE
        executor.execute {
            val result = runCatching { runBlocking {
                when (AdminAccess.verifyCurrentAdmin()) {
                    is AdminAccessVerification.Verified -> if (action == AdminDestinationPolicy.PublicationAction.DELETE)
                        repository.permanentlyDeleteArchived(row, row.name) else repository.changePublicationStatus(row, action.target ?: return@runBlocking null)
                    else -> null
                }
            } }.getOrNull()
            runOnUiThread {
                loading = false
                if (isFinishing || isDestroyed) return@runOnUiThread
                when (result) {
                    is AdminDestinationStatusResult.Confirmed -> {
                        DestinationRepository.enqueueRefresh(applicationContext, force = true)
                        Snackbar.make(findViewById(R.id.adminDetailScroll), "Status wisata berhasil diperbarui.", Snackbar.LENGTH_LONG).show()
                        load()
                    }
                    AdminDestinationDeleteResult.Confirmed -> {
                        DestinationRepository.enqueueRefresh(applicationContext, force = true)
                        Snackbar.make(findViewById(R.id.adminDetailScroll), "Wisata berhasil dihapus permanen.", Snackbar.LENGTH_LONG).show()
                        finish()
                    }
                    AdminDestinationDeleteResult.BlockedByMedia -> showDetailError("Hapus foto/metadata melalui alur media terlebih dahulu. Tidak ada data yang dihapus.", false)
                    AdminDestinationDeleteResult.DependencyCheckUnavailable -> showDetailError("Dependensi foto belum dapat diperiksa. Tidak ada penghapusan dilakukan.", true)
                    is AdminDestinationStatusResult.Conflict, is AdminDestinationDeleteResult.Conflict -> showDetailError("Data berubah oleh Admin lain. Muat ulang untuk meninjau perubahan terbaru.", true)
                    is AdminDestinationStatusResult.Ambiguous, is AdminDestinationDeleteResult.Ambiguous -> showDetailError("Hasil perubahan belum dapat dipastikan. Muat ulang status sebelum tindakan berikutnya.", true)
                    is AdminDestinationStatusResult.Rejected, is AdminDestinationDeleteResult.Rejected -> showDetailError("Server menolak tindakan. Periksa akses Admin dan kondisi destinasi.", true)
                    AdminDestinationDeleteResult.Missing, AdminDestinationStatusResult.Missing -> showDetailError("Destinasi tidak ditemukan atau sudah dihapus.", false)
                    null -> showDetailError("Akses Admin atau koneksi perlu diverifikasi kembali.", true)
                }
            }
        }
    }

    private sealed interface DetailLoad {
        data class Lookup(val result: AdminDestinationLookup) : DetailLoad
        data object Retry : DetailLoad
        data object Denied : DetailLoad
    }
    companion object {
        const val EXTRA_ID = "admin_destination_id"
        const val EXTRA_EDITED_NAME = "admin_destination_edited_name"
        const val EXTRA_CLEANUP_PENDING = "admin_media_cleanup_pending"
    }
}

private fun boldColonLabels(value: String): SpannableString = SpannableString(value).apply {
    AdminDetailTimestampFormatter.labelRangesBeforeFirstColonPerLine(value).forEach { labelRange ->
        setSpan(
            StyleSpan(Typeface.BOLD),
            labelRange.first,
            labelRange.last + 1,
            SpannableString.SPAN_EXCLUSIVE_EXCLUSIVE
        )
    }
}
