package com.example.bandoora

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.AppCompatImageButton
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.tabs.TabLayout
import kotlinx.coroutines.runBlocking
import java.util.concurrent.Executors

/** Admin-only read interface. All media mutation controls remain disabled in this phase. */
class AdminReferenceMediaActivity : AppCompatActivity() {
    private val executor = Executors.newSingleThreadExecutor()
    private val photoExecutor = Executors.newSingleThreadExecutor()
    private val repository by lazy { AdminReferenceMediaRepository() }
    private val lifecycleRepository by lazy { AdminReferenceMediaLifecycleRepository(applicationContext) }
    private val photoPicker = registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri -> onPhotoPicked(uri) }
    private var requestInFlight = false
    private var identity: VerifiedIdentity? = null
    private var regions: List<RemoteReferenceDto> = emptyList()
    private var categories: List<RemoteReferenceDto> = emptyList()
    private var selectedTab = 0
    private lateinit var scroll: ScrollView
    private lateinit var cards: GridLayout
    private lateinit var tabs: TabLayout
    private lateinit var summary: TextView
    private lateinit var progress: View
    private lateinit var error: View
    private lateinit var content: View
    private lateinit var empty: View
    private var renderGeneration = 0
    private var operationInFlight = false
    private var cleanupInFlight = false
    private var pendingPicker: PickerTarget? = null
    private var pendingPrepared: PendingPhotoPreview? = null
    private var photoConfirmationDialog: AlertDialog? = null
    private var photoConfirmationFilePath: String? = null
    private var photoConfirmationSaveStarted = false
    private var cleanupStatusUnavailable = false
    private var cleanupJobs: List<ReferenceMediaCleanupJob> = emptyList()
    private val mutationBackendReady = true // Hosted migration and adapted worker rollout verified in Phase 2.9.3B.

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ResponsiveUi.configureMenuTransitions(this)
        setContentView(R.layout.activity_admin_reference_media)
        scroll = findViewById(R.id.adminReferenceMediaScroll)
        cards = findViewById(R.id.adminReferenceMediaCards)
        tabs = findViewById(R.id.adminReferenceMediaTabs)
        summary = findViewById(R.id.tvReferenceMediaSummary)
        progress = findViewById(R.id.referenceMediaLoading)
        error = findViewById(R.id.referenceMediaError)
        content = findViewById(R.id.referenceMediaContent)
        empty = findViewById(R.id.referenceMediaEmpty)
        ResponsiveUi.applyEdgeToEdgeWithBottomNav(this, scroll, findViewById(R.id.adminBottomNavigation))
        AdminNavigation.bind(this, "MEDIA")
        tabs.addTab(tabs.newTab().setText("Wilayah"))
        tabs.addTab(tabs.newTab().setText("Kategori"))
        tabs.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) { selectedTab = tab.position; renderRows() }
            override fun onTabUnselected(tab: TabLayout.Tab) = Unit
            override fun onTabReselected(tab: TabLayout.Tab) = Unit
        })
        savedInstanceState?.getInt(KEY_TAB, 0)?.coerceIn(0, 1)?.let { tabs.getTabAt(it)?.select() }
        findViewById<View>(R.id.btnReferenceMediaRetry).setOnClickListener { load() }
        findViewById<View>(R.id.btnReferenceMediaCleanupRetry).setOnClickListener { retryCleanup() }
        savedInstanceState?.let(::restorePendingPhoto)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        pendingPicker?.let { outState.putString(KEY_PICK_TYPE, it.ownerType); outState.putString(KEY_PICK_CODE, it.ownerCode); outState.putString(KEY_PICK_ACTION, it.action.name) }
        outState.putInt(KEY_TAB, selectedTab)
        pendingPrepared?.let { p ->
            outState.putString(KEY_PENDING_TYPE, p.ownerType); outState.putString(KEY_PENDING_CODE, p.ownerCode)
            outState.putString(KEY_PENDING_ACTION, p.action.name); outState.putString(KEY_PENDING_FILE, p.photo.filePath)
            outState.putInt(KEY_PENDING_WIDTH, p.photo.width); outState.putInt(KEY_PENDING_HEIGHT, p.photo.height); outState.putLong(KEY_PENDING_BYTES, p.photo.byteCount)
        }
    }

    override fun onResume() { super.onResume(); load() }

    override fun onDestroy() {
        renderGeneration++
        repository.clearPrivateCache()
        executor.shutdownNow()
        photoExecutor.shutdownNow()
        if (isFinishing) {
            val pendingPath = pendingPrepared?.photo?.filePath
            val stillRecoverable = !lifecycleRepository.journalAvailable() ||
                pendingPath != null && lifecycleRepository.pending(identity?.id).any { it.stagedFilePath == pendingPath }
            if (!stillRecoverable) pendingPrepared?.photo?.file?.delete()
        }
        super.onDestroy()
    }

    private fun load() {
        if (requestInFlight || isFinishing || isDestroyed) return
        requestInFlight = true
        progress.visibility = View.VISIBLE
        error.visibility = View.GONE
        content.visibility = View.GONE
        executor.execute {
            val result = runCatching {
                runBlocking {
                    when (val access = AdminAccess.verifyCurrentAdmin()) {
                        is AdminAccessVerification.Verified -> ReferenceLoad.Loaded(access.identity, repository.fetch())
                        AdminAccessVerification.Denied -> ReferenceLoad.Denied
                        AdminAccessVerification.TemporarilyUnavailable -> ReferenceLoad.Unavailable
                    }
                }
            }.getOrElse { ReferenceLoad.Unavailable }
            runOnUiThread {
                requestInFlight = false
                if (isFinishing || isDestroyed) return@runOnUiThread
                progress.visibility = View.GONE
                when (result) {
                    ReferenceLoad.Denied -> {
                        identity = null; regions = emptyList(); categories = emptyList()
                        repository.clearPrivateCache(); AdminAccess.returnToPublicHome(this)
                    }
                    ReferenceLoad.Unavailable -> showError()
                    is ReferenceLoad.Loaded -> when (val read = result.read) {
                        AdminReferenceMediaRead.NotConfigured, AdminReferenceMediaRead.Unavailable -> showError()
                        is AdminReferenceMediaRead.Success -> {
                            if (identity?.id != null && identity?.id != result.identity.id) {
                                repository.clearPrivateCache()
                                regions = emptyList(); categories = emptyList()
                            }
                            identity = result.identity
                            regions = read.regions
                            categories = read.categories
                            renderData()
                        }
                    }
                }
            }
        }
    }

    private fun showError() {
        identity = null
        regions = emptyList(); categories = emptyList()
        repository.clearPrivateCache()
        content.visibility = View.GONE
        error.visibility = View.VISIBLE
        findViewById<TextView>(R.id.tvReferenceMediaError).text = AdminAccess.connectionMessage(this)
    }

    private fun renderData() {
        val counts = AdminReferenceMediaPolicy.summary(regions, categories)
        summary.text = "${counts.total} dari 10 foto · Wilayah ${counts.regions}/4 · Kategori ${counts.categories}/6"
        findViewById<TextView>(R.id.referenceMediaUnavailableHint).apply {
            text = if (mediaMutationsReady()) "Perubahan foto disimpan melalui layanan media terverifikasi."
                else "Foto dapat dipilih dan dipratinjau. Simpan dan hapus tersedia setelah layanan media terverifikasi."
        }
        content.visibility = View.VISIBLE
        error.visibility = View.GONE
        renderRecovery()
        if (mediaMutationsReady()) loadCleanupStatus() else findViewById<View>(R.id.referenceMediaCleanupPanel).visibility = View.GONE
        pendingPrepared?.let { pending ->
            val recorded = lifecycleRepository.pending(identity?.id).any {
                it.ownerType == pending.ownerType && it.ownerCode == pending.ownerCode
            }
            if (!recorded) showPreparedConfirmationIfReady(pending)
        }
        renderRows()
    }

    private fun renderRows() {
        if (identity == null || regions.isEmpty() || categories.isEmpty()) return
        renderGeneration++
        val generation = renderGeneration
        cards.removeAllViews()
        val values = if (selectedTab == 0) regions else categories
        empty.visibility = if (values.isEmpty()) View.VISIBLE else View.GONE
        cards.columnCount = if (resources.configuration.smallestScreenWidthDp >= 600) 2 else 1
        val columns = cards.columnCount
        val widthPx = resources.displayMetrics.widthPixels
        val density = resources.displayMetrics.density
        val horizontalDp = if (columns == 2) 64 else 48
        val cardWidth = ((widthPx / density).toInt() - horizontalDp) / columns
        values.forEachIndexed { index, owner ->
            val type = if (selectedTab == 0) AdminReferenceMediaPolicy.REGION else AdminReferenceMediaPolicy.CATEGORY
            val card = buildCard(type, owner, generation)
            val params = GridLayout.LayoutParams().apply {
                width = (cardWidth * density).toInt()
                height = GridLayout.LayoutParams.WRAP_CONTENT
                columnSpec = GridLayout.spec(index % columns)
                rowSpec = GridLayout.spec(index / columns)
                setMargins(dp(4), dp(4), dp(4), dp(4))
            }
            cards.addView(card, params)
        }
    }

    private fun buildCard(type: String, owner: RemoteReferenceDto, generation: Int): View {
        val outer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(6), dp(10), dp(6))
            background = getDrawable(R.drawable.bg_card)
        }
        val head = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; orientation = LinearLayout.HORIZONTAL }
        val previewBox = FrameLayout(this).apply {
            background = rounded(getColor(R.color.surface_soft), dp(12))
            clipToOutline = true
            contentDescription = "Pratinjau foto ${owner.name}"
        }
        val photo = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            setImageResource(R.drawable.ic_photo_placeholder)
            imageTintList = android.content.res.ColorStateList.valueOf(getColor(R.color.text_secondary))
            contentDescription = "Foto ${owner.name}"
        }
        previewBox.addView(photo, FrameLayout.LayoutParams(-1, -1))
        val spinner = ProgressBar(this).apply { indeterminateTintList = android.content.res.ColorStateList.valueOf(getColor(R.color.cocoa)) }
        previewBox.addView(spinner, FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER))
        head.addView(previewBox, LinearLayout.LayoutParams(dp(56), dp(56)))
        val text = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_VERTICAL }
        text.addView(TextView(this).apply {
            this.text = owner.name
            setTextColor(getColor(R.color.cocoa_dark)); textSize = 14f; setTypeface(typeface, Typeface.BOLD)
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
        val path = owner.imageStoragePath?.takeIf(String::isNotBlank)
        val initialAvailability = AdminReferenceMediaPolicy.availability(path, false)
        val availability = TextView(this).apply {
            this.text = if (path != null && AdminReferenceMediaPolicy.validObjectPath(type, owner.code, path)) "Memuat foto tersimpan…"
                else availabilityLabel(initialAvailability)
            setTextColor(getColor(if (path == null) R.color.text_secondary else R.color.cocoa))
            textSize = 11f
            setPadding(0, dp(3), 0, 0)
        }
        text.addView(availability)
        head.addView(text, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(10) })
        outer.addView(head, LinearLayout.LayoutParams(0, -2, 1f))

        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, 0)
        }
        val visibleActions = AdminReferenceMediaPolicy.visibleActions(path)
        val buttons = visibleActions.map { action ->
            val icon = when (action) {
                AdminReferenceMediaPolicy.Action.ADD -> R.drawable.ic_photo_add
                AdminReferenceMediaPolicy.Action.PREVIEW -> R.drawable.ic_photo_preview
                AdminReferenceMediaPolicy.Action.REPLACE -> R.drawable.ic_photo_replace
                AdminReferenceMediaPolicy.Action.REMOVE -> R.drawable.ic_photo_delete
            }
            val label = when (action) {
                AdminReferenceMediaPolicy.Action.ADD -> "Tambah foto ${owner.name}"
                AdminReferenceMediaPolicy.Action.PREVIEW -> "Pratinjau foto ${owner.name}"
                AdminReferenceMediaPolicy.Action.REPLACE -> "Ganti foto ${owner.name}"
                AdminReferenceMediaPolicy.Action.REMOVE -> "Hapus foto ${owner.name}"
            }
            Triple(action, icon, label)
        }
        var loadedBitmap: Bitmap? = null
        buttons.forEach { (action, icon, description) ->
            val button = AppCompatImageButton(this).apply {
                setImageDrawable(android.graphics.drawable.InsetDrawable(getDrawable(icon)!!, dp(2)))
                imageTintList = android.content.res.ColorStateList.valueOf(
                    getColor(if (action == AdminReferenceMediaPolicy.Action.REMOVE) R.color.terracotta else R.color.cocoa)
                )
                background = getDrawable(android.R.drawable.list_selector_background)
                scaleType = ImageView.ScaleType.CENTER
                setPadding(0, 0, 0, 0)
                contentDescription = description
                tooltipText = when (action) {
                    AdminReferenceMediaPolicy.Action.ADD -> "Tambah foto untuk ${owner.name}"
                    AdminReferenceMediaPolicy.Action.PREVIEW -> "Pratinjau foto ${owner.name}"
                    AdminReferenceMediaPolicy.Action.REPLACE -> "Ganti foto ${owner.name}"
                    AdminReferenceMediaPolicy.Action.REMOVE -> "Hapus foto saja; ${if (type == AdminReferenceMediaPolicy.REGION) "wilayah" else "kategori"} tetap ada."
                }
                isEnabled = AdminReferenceMediaPolicy.actionEnabled(action, path, false, mediaMutationsReady()) && !operationInFlight
                alpha = if (isEnabled) 1f else 0.38f
                minimumWidth = dp(48)
                minimumHeight = dp(48)
            }
            if (action == AdminReferenceMediaPolicy.Action.PREVIEW) button.isEnabled = false
            button.setOnClickListener {
                when (action) {
                    AdminReferenceMediaPolicy.Action.PREVIEW -> loadedBitmap?.let(::showPreview)
                    AdminReferenceMediaPolicy.Action.ADD -> launchPhotoPicker(type, owner, ReferenceMediaAction.ADD)
                    AdminReferenceMediaPolicy.Action.REPLACE -> launchPhotoPicker(type, owner, ReferenceMediaAction.REPLACE)
                    AdminReferenceMediaPolicy.Action.REMOVE -> confirmRemove(type, owner)
                }
            }
            actions.addView(button, LinearLayout.LayoutParams(dp(48), dp(48)))
            if (action == AdminReferenceMediaPolicy.Action.PREVIEW) button.tag = "preview:${owner.code}"
        }
        // Occupied owners use a compact, right-aligned vertical action rail (Preview,
        // Replace, Remove). Empty owners use the same rail with only the Add action.
        // Each icon is inset to 20dp inside a centered, accessible 48dp touch target.
        outer.addView(actions, LinearLayout.LayoutParams(dp(48), -2))

        if (path != null && AdminReferenceMediaPolicy.validObjectPath(type, owner.code, path)) {
            spinner.visibility = View.VISIBLE
            photo.tag = path
            executor.execute {
                val bitmap = runCatching { kotlinx.coroutines.runBlocking { repository.load(type, owner.code, path) } }.getOrNull()
                runOnUiThread {
                    if (isFinishing || isDestroyed || generation != renderGeneration || photo.tag != path) return@runOnUiThread
                    spinner.visibility = View.GONE
                    if (bitmap != null) {
                        loadedBitmap = bitmap
                        // The cocoa fallback tint is only for the placeholder drawable. A
                        // ColorStateList remains active after setImageBitmap and tints the
                        // real reference photo into a solid brown-looking block.
                        photo.imageTintList = null
                        photo.clearColorFilter()
                        photo.setImageBitmap(bitmap)
                        availability.text = availabilityLabel(AdminReferenceMediaPolicy.Availability.STORED)
                        val previewIndex = buttons.indexOfFirst { it.first == AdminReferenceMediaPolicy.Action.PREVIEW }
                        if (previewIndex >= 0) {
                            actions.getChildAt(previewIndex).isEnabled = !operationInFlight
                            actions.getChildAt(previewIndex).alpha = 1f
                            actions.getChildAt(previewIndex).setOnClickListener { showPreview(bitmap) }
                        }
                    } else {
                        availability.text = availabilityLabel(AdminReferenceMediaPolicy.Availability.UNAVAILABLE)
                        availability.setTextColor(getColor(R.color.text_secondary))
                    }
                }
            }
        } else {
            spinner.visibility = View.GONE
            if (path != null) {
                availability.text = "Referensi foto tidak valid"
                availability.setTextColor(getColor(R.color.status_closed))
            }
        }
        return outer
    }

    private fun availabilityLabel(state: AdminReferenceMediaPolicy.Availability): String = when (state) {
        AdminReferenceMediaPolicy.Availability.EMPTY -> "Belum ada foto"
        AdminReferenceMediaPolicy.Availability.STORED -> "Foto tersedia"
        AdminReferenceMediaPolicy.Availability.UNAVAILABLE -> "Foto tersimpan · pratinjau gagal dimuat"
    }

    private fun showPreview(bitmap: Bitmap) {
        val image = ImageView(this).apply {
            setImageBitmap(bitmap); scaleType = ImageView.ScaleType.FIT_CENTER
            layoutParams = FrameLayout.LayoutParams(-1, dp(280))
        }
        AlertDialog.Builder(this)
            .setTitle("Pratinjau foto")
            .setView(image)
            .setPositiveButton("Tutup", null)
            .show()
    }

    private fun launchPhotoPicker(type: String, owner: RemoteReferenceDto, action: ReferenceMediaAction) {
        if (operationInFlight) return
        pendingPicker = PickerTarget(type, owner.code, action)
        photoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
    }

    private fun onPhotoPicked(uri: Uri?) {
        val target = pendingPicker
        pendingPicker = null
        if (uri == null || target == null) return
        val expectedActor = identity?.id ?: return
        showOperationProgress("Menyiapkan foto…")
        photoExecutor.execute {
            val prepared = runCatching {
                val check = kotlinx.coroutines.runBlocking { AdminAccess.verifyCurrentAdmin() }
                if (check !is AdminAccessVerification.Verified || check.identity.id != expectedActor) error("ADMIN_SESSION_CHANGED")
                WizardPhotoPreparer(contentResolver, cacheDir).prepare(uri)
            }
            runOnUiThread {
                hideOperationProgress()
                if (isFinishing || isDestroyed) { prepared.getOrNull()?.file?.delete(); return@runOnUiThread }
                prepared.fold(
                    onSuccess = { photo ->
                        pendingPrepared = PendingPhotoPreview(target.ownerType, target.ownerCode, target.action, photo)
                        showPreparedConfirmationIfReady(pendingPrepared!!)
                    },
                    onFailure = { error -> showMessage(preparationMessage(error)) }
                )
            }
        }
    }

    private fun showPreparedConfirmationIfReady(pending: PendingPhotoPreview) {
        if (identity == null || operationInFlight || isFinishing || isDestroyed ||
            !AdminReferenceMediaPolicy.shouldShowPhotoConfirmation(
                pending.photo.filePath,
                photoConfirmationFilePath,
                photoConfirmationDialog?.isShowing == true,
                operationInFlight || photoConfirmationSaveStarted
            )) return
        val target = owner(pending.ownerType, pending.ownerCode) ?: return
        val bitmap = decodeStaged(pending.photo.filePath) ?: run {
            pending.photo.file.delete(); pendingPrepared = null
            showMessage("Foto lokal tidak dapat dibaca. Silakan pilih kembali.")
            return
        }
        val image = ImageView(this).apply {
            setImageBitmap(bitmap); scaleType = ImageView.ScaleType.FIT_CENTER
            layoutParams = FrameLayout.LayoutParams(-1, dp(250))
            contentDescription = "Pratinjau foto pilihan untuk ${target.name}"
        }
        val action = if (pending.action == ReferenceMediaAction.ADD) "menambahkan" else "mengganti"
        val dialog = AlertDialog.Builder(this)
            .setTitle("Konfirmasi foto")
            .setMessage(if (mediaMutationsReady()) "Pratinjau foto untuk ${target.name}. Simpan untuk $action foto representatif?"
                else "Pratinjau lokal untuk ${target.name}. Penyimpanan foto belum tersedia sampai layanan media terverifikasi.")
            .setView(image)
            .setNegativeButton("Batal") { _, _ -> discardPendingPhoto() }
            .setPositiveButton(if (mediaMutationsReady()) "Simpan foto" else "Belum tersedia", null)
            .create()
        photoConfirmationDialog = dialog
        photoConfirmationFilePath = pending.photo.filePath
        dialog.setOnDismissListener {
            if (photoConfirmationDialog === dialog) {
                photoConfirmationDialog = null
                photoConfirmationFilePath = null
                if (!operationInFlight) photoConfirmationSaveStarted = false
            }
        }
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).apply {
                isEnabled = mediaMutationsReady()
                if (mediaMutationsReady()) setOnClickListener {
                    if (photoConfirmationSaveStarted || operationInFlight) return@setOnClickListener
                    photoConfirmationSaveStarted = true
                    isEnabled = false
                    dialog.getButton(AlertDialog.BUTTON_NEGATIVE).isEnabled = false
                    savePendingPhoto(pending, target)
                }
            }
        }
        dialog.show()
    }

    private fun discardPendingPhoto() {
        pendingPrepared?.photo?.file?.delete()
        pendingPrepared = null
    }

    private fun savePendingPhoto(pending: PendingPhotoPreview, target: RemoteReferenceDto) {
        runMutation("Menyimpan foto…") {
            lifecycleRepository.savePhoto(identity!!.id, pending.ownerType, target, pending.action, pending.photo) { verifySameAdmin() }
        }
    }

    private fun confirmRemove(type: String, target: RemoteReferenceDto) {
        if (!mediaMutationsReady() || operationInFlight) return
        val kind = if (type == AdminReferenceMediaPolicy.REGION) "wilayah" else "kategori"
        AlertDialog.Builder(this)
            .setTitle("Hapus foto?")
            .setMessage("Foto representatif $kind ${target.name} akan dihapus. Data $kind tetap ada dan tidak dihapus.")
            .setNegativeButton("Batal", null)
            .setPositiveButton("Hapus foto") { _, _ ->
                runMutation("Menghapus referensi foto…") {
                    lifecycleRepository.removePhoto(identity!!.id, type, target) { verifySameAdmin() }
                }
            }
            .show()
    }

    private fun runMutation(message: String, operation: suspend () -> ReferenceMediaMutationResult) {
        if (!mediaMutationsReady() || operationInFlight || identity == null) return
        operationInFlight = true
        renderRows()
        showOperationProgress(message)
        val actor = identity!!.id
        executor.execute {
            val result = runCatching { kotlinx.coroutines.runBlocking {
                if (!verifySameAdmin()) ReferenceMediaMutationResult.Denied else operation().also { result ->
                    if (result is ReferenceMediaMutationResult.Confirmed) {
                        DestinationRepository.enqueueRefresh(applicationContext, force = true)
                        if (result.cleanupJobId != null && verifySameAdmin()) {
                            // A committed mutation owns the cleanup job. A failed worker response
                            // does not invalidate the reference commit; status is reloaded below.
                            runCatching { lifecycleRepository.invokeCleanupWorker(5) }
                        }
                    }
                }
            } }.getOrElse { ReferenceMediaMutationResult.Ambiguous("", "HASIL_TIDAK_PASTI") }
            runOnUiThread {
                operationInFlight = false
                hideOperationProgress()
                if (isFinishing || isDestroyed || identity?.id != actor) return@runOnUiThread
                // Keep the preview visible and Save disabled while the RPC/upload is in flight.
                // Close it only when the operation has a resolved result; ambiguous outcomes
                // retain their durable journal entry and are surfaced in the recovery panel.
                photoConfirmationDialog?.dismiss()
                photoConfirmationDialog = null
                photoConfirmationFilePath = null
                photoConfirmationSaveStarted = false
                pendingPrepared?.let { pending ->
                    val recorded = lifecycleRepository.pending(actor).singleOrNull {
                        it.ownerType == pending.ownerType && it.ownerCode == pending.ownerCode
                    }
                    if (recorded != null) {
                        if (recorded.stagedFilePath != pending.photo.filePath) pending.photo.file.delete()
                        pendingPrepared = null
                    }
                }
                when (result) {
                    is ReferenceMediaMutationResult.Confirmed -> {
                        pendingPrepared?.photo?.file?.delete(); pendingPrepared = null
                        val text = if (result.cleanupJobId == null) "Perubahan foto tersimpan." else "Referensi foto tersimpan; foto lama masih menunggu pembersihan."
                        Snackbar.make(scroll, text, Snackbar.LENGTH_LONG).show()
                        load()
                    }
                    is ReferenceMediaMutationResult.Conflict -> { showMessage("Perubahan tidak disimpan karena data berubah. Muat ulang sebelum mencoba lagi."); load() }
                    is ReferenceMediaMutationResult.Rejected -> {
                        showMessage("Foto tidak dapat disimpan. ${friendlyCode(result.messageCode)}")
                        if (result.messageCode == "OPERASI_KEDALUWARSA") load()
                    }
                    is ReferenceMediaMutationResult.Ambiguous -> { showMessage("Hasil perubahan belum pasti. Jangan pilih foto ulang; periksa status operasi."); load() }
                    ReferenceMediaMutationResult.Denied -> { showMessage("Sesi Admin tidak lagi terverifikasi."); load() }
                }
            }
        }
    }

    private suspend fun verifySameAdmin(): Boolean = when (val check = AdminAccess.verifyCurrentAdmin()) {
        is AdminAccessVerification.Verified -> check.identity.id == identity?.id
        else -> false
    }

    private fun loadCleanupStatus() {
        val actor = identity?.id ?: return
        executor.execute {
            val statuses = kotlinx.coroutines.runBlocking {
                (regions.map { AdminReferenceMediaPolicy.REGION to it.code } + categories.map { AdminReferenceMediaPolicy.CATEGORY to it.code })
                    .map { (type, code) -> lifecycleRepository.cleanupStatus(type, code) }
            }
            runOnUiThread {
                if (isFinishing || isDestroyed || identity?.id != actor) return@runOnUiThread
                cleanupStatusUnavailable = statuses.any { it == null }
                cleanupJobs = statuses.filterNotNull().flatMap { it.jobs }.distinctBy { it.jobId }
                val pendingCount = cleanupJobs.count { it.state != "COMPLETE" }
                val panel = findViewById<View>(R.id.referenceMediaCleanupPanel)
                panel.visibility = if (pendingCount > 0 || cleanupStatusUnavailable) View.VISIBLE else View.GONE
                findViewById<TextView>(R.id.tvReferenceMediaCleanup).text = when {
                    cleanupStatusUnavailable -> "Status pembersihan belum dapat dimuat. Foto lama tidak dinyatakan terhapus."
                    pendingCount > 0 -> "$pendingCount foto lama menunggu pembersihan. Foto aktif tetap tersimpan."
                    else -> ""
                }
                findViewById<View>(R.id.btnReferenceMediaCleanupRetry).apply {
                    visibility = if (pendingCount > 0 && !cleanupStatusUnavailable) View.VISIBLE else View.GONE
                    isEnabled = !cleanupInFlight && !operationInFlight
                }
            }
        }
    }

    private fun retryCleanup() {
        if (!mediaMutationsReady() || cleanupInFlight || operationInFlight || cleanupStatusUnavailable) return
        val due = cleanupJobs.filter { it.state in setOf("PENDING", "RETRY", "FAILED_REVIEW") }.take(5)
        if (due.isEmpty()) { showMessage("Belum ada pekerjaan pembersihan yang dapat dicoba."); return }
        val actor = identity?.id ?: return
        cleanupInFlight = true
        findViewById<View>(R.id.btnReferenceMediaCleanupRetry).isEnabled = false
        showOperationProgress("Memproses pembersihan foto lama…")
        executor.execute {
            val outcome = runCatching { kotlinx.coroutines.runBlocking {
                if (!verifySameAdmin()) return@runBlocking null
                val states = due.map { lifecycleRepository.retryCleanup(it.jobId) }
                // An unknown or blocked retry response must never be followed by a worker call.
                if (!AdminReferenceMediaPolicy.cleanupWorkerMayRunAfterRetries(states) || !verifySameAdmin()) null
                else lifecycleRepository.invokeCleanupWorker(5)
            } }.getOrNull()
            runOnUiThread {
                cleanupInFlight = false; hideOperationProgress()
                if (isFinishing || isDestroyed || identity?.id != actor) return@runOnUiThread
                if (outcome is CleanupWorkerOutcome.Accepted && outcome.completed > 0)
                    showMessage("Worker memproses ${outcome.completed} pekerjaan. Status foto diperiksa ulang.")
                else showMessage("Hasil pembersihan belum dapat dipastikan. Status akan diperiksa ulang.")
                loadCleanupStatus()
            }
        }
    }

    private fun renderRecovery() {
        val panel = findViewById<LinearLayout>(R.id.referenceMediaRecoveryPanel)
        panel.removeAllViews()
        val journalReadable = lifecycleRepository.journalAvailable()
        val pending = lifecycleRepository.pending(identity?.id)
        panel.visibility = if (pending.isEmpty() && journalReadable) View.GONE else View.VISIBLE
        if (!journalReadable) {
            panel.addView(TextView(this).apply {
                text = "Catatan operasi lokal tidak dapat dibaca. Foto tahap tidak dihapus dan perubahan foto dinonaktifkan."
                setTextColor(getColor(R.color.status_closed)); textSize = 12f
            })
            return
        }
        if (pending.isEmpty()) return
        panel.addView(TextView(this).apply {
            text = "${pending.size} operasi foto memerlukan rekonsiliasi. Slot terkait ditahan sampai status dipastikan."
            setTextColor(getColor(R.color.text_secondary)); textSize = 12f
        })
        pending.forEach { op ->
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            row.addView(TextView(this).apply {
                text = "${op.ownerCode} · ${op.action.name.lowercase()}"
                setTextColor(getColor(R.color.cocoa_dark)); textSize = 12f
            }, LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(android.widget.Button(this).apply {
                text = "Periksa status"; isAllCaps = false; minHeight = dp(48)
                isEnabled = mediaMutationsReady() && !operationInFlight
                setOnClickListener { reconcile(op.operationId) }
            })
            panel.addView(row)
        }
    }

    private fun reconcile(operationId: String) {
        val op = lifecycleRepository.pending(identity?.id).singleOrNull { it.operationId == operationId } ?: return
        val target = owner(op.ownerType, op.ownerCode) ?: return
        runMutation("Memeriksa status foto…") {
            lifecycleRepository.reconcile(operationId, target, identity!!.id) { verifySameAdmin() }
        }
    }

    private var operationSnackbar: Snackbar? = null
    private fun showOperationProgress(message: String) {
        findViewById<View>(R.id.referenceMediaOperationProgress)?.visibility = View.VISIBLE
        operationSnackbar?.dismiss()
        operationSnackbar = Snackbar.make(scroll, message, Snackbar.LENGTH_INDEFINITE).also { it.show() }
    }
    private fun hideOperationProgress() {
        findViewById<View>(R.id.referenceMediaOperationProgress)?.visibility = View.GONE
        operationSnackbar?.dismiss(); operationSnackbar = null
    }
    private fun showMessage(message: String) { if (!isFinishing && !isDestroyed) Snackbar.make(scroll, message, Snackbar.LENGTH_LONG).show() }

    private fun owner(type: String, code: String): RemoteReferenceDto? =
        (if (type == AdminReferenceMediaPolicy.REGION) regions else categories).singleOrNull { it.code == code }

    private fun mediaMutationsReady(): Boolean = mutationBackendReady && lifecycleRepository.journalAvailable()

    private fun decodeStaged(path: String): Bitmap? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / sample > 1200 || bounds.outHeight / sample > 1200) sample *= 2
        BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })
    }.getOrNull()

    private fun restorePendingPhoto(state: Bundle) {
        val ownerType = state.getString(KEY_PENDING_TYPE)
        val code = state.getString(KEY_PENDING_CODE)
        val action = state.getString(KEY_PENDING_ACTION)?.let { runCatching { ReferenceMediaAction.valueOf(it) }.getOrNull() }
        val filePath = state.getString(KEY_PENDING_FILE)
        if (ownerType != null && code != null && action != null && filePath != null) {
            pendingPrepared = PendingPhotoPreview(ownerType, code, action, PreparedWizardPhoto(filePath,
                state.getInt(KEY_PENDING_WIDTH), state.getInt(KEY_PENDING_HEIGHT), state.getLong(KEY_PENDING_BYTES)))
        } else {
            val pickType = state.getString(KEY_PICK_TYPE); val pickCode = state.getString(KEY_PICK_CODE)
            val pickAction = state.getString(KEY_PICK_ACTION)?.let { runCatching { ReferenceMediaAction.valueOf(it) }.getOrNull() }
            if (pickType != null && pickCode != null && pickAction != null) pendingPicker = PickerTarget(pickType, pickCode, pickAction)
        }
    }

    private fun preparationMessage(error: Throwable): String = when (error.message) {
        "unsupported_image" -> "Format foto tidak didukung. Pilih JPEG, PNG, atau WebP."
        "unreadable_image" -> "Foto tidak dapat dibaca. Pilih foto lain."
        "corrupt_image", "invalid_output", "compression_failed", "output_too_large" -> "Foto tidak dapat disiapkan. Pilih foto lain."
        "ADMIN_SESSION_CHANGED" -> "Sesi Admin berubah. Verifikasi kembali sebelum memilih foto."
        else -> "Foto tidak dapat disiapkan. Coba pilih foto lain."
    }
    private fun friendlyCode(code: String): String = when (code) {
        "OPERASI_KEDALUWARSA" -> "Operasi sebelumnya kedaluwarsa. Pilih foto kembali setelah status dimuat ulang."
        "FOTO_LOKAL_TIDAK_VALID", "FOTO_TAHAPAN_TIDAK_VALID" -> "Periksa file foto dan pilih kembali."
        "LOCAL_JOURNAL_UNAVAILABLE" -> "Catatan operasi lokal tidak dapat dibaca. Hubungi Admin sebelum mencoba lagi."
        else -> "Muat ulang data sebelum melanjutkan."
    }

    private data class PickerTarget(val ownerType: String, val ownerCode: String, val action: ReferenceMediaAction)
    private data class PendingPhotoPreview(val ownerType: String, val ownerCode: String, val action: ReferenceMediaAction, val photo: PreparedWizardPhoto)

    private fun rounded(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color); cornerRadius = radius.toFloat()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private sealed interface ReferenceLoad {
        data class Loaded(val identity: VerifiedIdentity, val read: AdminReferenceMediaRead) : ReferenceLoad
        data object Unavailable : ReferenceLoad
        data object Denied : ReferenceLoad
    }

    companion object {
        private const val KEY_TAB = "reference_media_tab"
        private const val KEY_PICK_TYPE = "reference_picker_type"
        private const val KEY_PICK_CODE = "reference_picker_code"
        private const val KEY_PICK_ACTION = "reference_picker_action"
        private const val KEY_PENDING_TYPE = "reference_pending_type"
        private const val KEY_PENDING_CODE = "reference_pending_code"
        private const val KEY_PENDING_ACTION = "reference_pending_action"
        private const val KEY_PENDING_FILE = "reference_pending_file"
        private const val KEY_PENDING_WIDTH = "reference_pending_width"
        private const val KEY_PENDING_HEIGHT = "reference_pending_height"
        private const val KEY_PENDING_BYTES = "reference_pending_bytes"
    }
}
