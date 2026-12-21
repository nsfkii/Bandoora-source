package com.example.bandoora

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.Gravity
import android.view.inputmethod.InputMethodManager
import android.content.Context
import android.net.Uri
import android.graphics.BitmapFactory
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.ProgressBar
import android.widget.ImageView
import android.widget.ImageButton
import android.widget.FrameLayout
import android.util.Log
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.result.PickVisualMediaRequest
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.snackbar.Snackbar
import android.content.res.ColorStateList
import kotlinx.coroutines.runBlocking
import java.util.UUID
import java.util.concurrent.Executors

class AdminDestinationCreateActivity : AppCompatActivity() {
    private val executor = Executors.newSingleThreadExecutor()
    private val photoExecutor = Executors.newSingleThreadExecutor()
    private val photoPicker = registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        val target = pendingPhotoTarget
        pendingPhotoTarget = null
        if (uri == null) {
            photoPickerNeedsVerification = false
            photoPickerOwnerId = null
            deferredPhotoPreparation = null
        } else if (target == null) {
            photoPickerNeedsVerification = false
            photoPickerOwnerId = null
            Snackbar.make(findViewById(R.id.adminDraftScroll), "Slot foto tidak diketahui. Pilih foto kembali.", Snackbar.LENGTH_LONG).show()
        } else {
            deferredPhotoPreparation = PendingPhotoPreparation(uri, target, photoPickerOwnerId)
            dispatchDeferredPhotoIfReady()
        }
    }
    private val repository = AdminDashboardRepository()
    private val mediaRepository by lazy { AdminDestinationMediaRepository(journal = AdminMediaRecoveryJournal(applicationContext)) }
    private lateinit var formContent: View
    private lateinit var gate: View
    private lateinit var loading: View
    private lateinit var errorText: TextView
    private lateinit var stepViews: List<View>
    private lateinit var previewView: View
    private lateinit var regions: Spinner
    private lateinit var categories: Spinner
    private lateinit var priceType: Spinner
    private lateinit var operationalStatus: Spinner
    private var references: AdminDestinationReferences? = null
    private var identityId: String? = null
    private var currentStep = 0
    private var authorized = false
    private var requestInFlight = false
    private var pendingPayload: AdminDestinationInsertPayload? = null
    private var submissionState = DraftSubmissionState.IDLE
    private var previewMode = false
    private val editDestinationId: String? by lazy { intent.getStringExtra(EXTRA_DESTINATION_ID)?.trim()?.takeIf(String::isNotEmpty) }
    private var editOriginal: RemoteDestinationDto? = null
    private var editOriginalUpdatedAt: String? = null
    private var editOriginalPayload: AdminDestinationUpdatePayload? = null
    private var pendingUpdatePayload: AdminDestinationUpdatePayload? = null
    private var editState = AdminDestinationEditState.IDLE
    private var restoredRegionCode: String? = null
    private var restoredCategoryCode: String? = null
    private var retainedCreate: AdminDraftActivitySnapshot? = null
    private var retainedEdit: AdminDestinationEditSnapshot? = null
    private var photoSelection = WizardPhotoSelection()
    private var persistedImages: List<DestinationImageMetadata> = emptyList()
    private var persistedImagesLoaded = false
    private var cleanupStatusRequestedFor: String? = null
    private var cleanupJobs: List<AdminMediaCleanupJob>? = null
    private var cleanupFeedback: String? = null
    private var cleanupRetryInFlight = false
    private var confirmedDraftRow: RemoteDestinationDto? = null
    private var pendingPhotoTarget: PhotoTarget? = null
    private var deferredPhotoPreparation: PendingPhotoPreparation? = null
    private var photoPickerOwnerId: String? = null
    private var photoPickerNeedsVerification = false
    private var photoPreparing = false
    private var preparingPhotoTarget: PhotoTarget? = null
    private val facilityChecks = linkedMapOf<String, CheckBox>()

    private data class GallerySlotViews(
        val frame: AdminPrivatePhotoViews.PhotoFrame,
        val info: TextView,
        val pick: ImageButton,
        val remove: ImageButton
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ResponsiveUi.configureMenuTransitions(this)
        setContentView(R.layout.activity_admin_destination_create)
        WizardPhotoPreparer.cleanStale(cacheDir)
        val scroll = findViewById<ScrollView>(R.id.adminDraftScroll)
        ResponsiveUi.applyEdgeToEdgeWithBottomNav(this, scroll, findViewById(R.id.adminBottomNavigation))
        formContent = findViewById(R.id.adminDraftContent)
        gate = findViewById(R.id.adminDraftGate)
        loading = findViewById(R.id.adminDraftLoading)
        errorText = findViewById(R.id.tvAdminDraftGateMessage)
        stepViews = listOf(R.id.adminDraftStep1, R.id.adminDraftStep2, R.id.adminDraftStep3, R.id.adminDraftStep4).map(::findViewById)
        previewView = findViewById(R.id.adminDraftPreview)
        regions = findViewById(R.id.spDraftRegion)
        categories = findViewById(R.id.spDraftCategory)
        priceType = findViewById(R.id.spDraftPriceType)
        operationalStatus = findViewById(R.id.spDraftOperationalStatus)
        if (editDestinationId != null) {
            findViewById<TextView>(R.id.tvDraftTitle).text = "Edit Wisata"
            findViewById<TextView>(R.id.btnDraftSave).text = "Simpan Perubahan"
            findViewById<TextView>(R.id.tvDraftPhotoNote).text = "Foto yang sudah ada akan dipertahankan. Pengelolaan foto tersedia pada fitur media."
        }
        AdminNavigation.bind(this, "DESTINATIONS")
        setupSpinners()
        setupFacilityChecks()
        findViewById<View>(R.id.btnDraftPickMainPhoto).setOnClickListener {
            if (photoSelection.isRemoved("MAIN", 0)) photoSelection = photoSelection.toggleRemoval("MAIN", 0)
            else launchPhotoPicker(PhotoTarget.Main)
            renderLocalPhotoControls()
        }
        findViewById<View>(R.id.btnDraftRemoveMainPhoto).setOnClickListener { removeMainPhoto() }
        if (editDestinationId != null) retainedEdit = lastCustomNonConfigurationInstance as? AdminDestinationEditSnapshot
        else retainedCreate = lastCustomNonConfigurationInstance as? AdminDraftActivitySnapshot
        retainedCreate?.let { applyRetained(it) }
        bindActions()
        renderStep()
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = confirmAbandon { finish() }
        })
    }

    override fun onResume() {
        super.onResume()
        verifyAccessAndLoadReferences()
    }

    override fun onDestroy() {
        executor.shutdownNow()
        photoExecutor.shutdownNow()
        if (isFinishing) cleanupPhotoSelectionPreservingRecovery()
        super.onDestroy()
    }

    override fun onRetainCustomNonConfigurationInstance(): Any {
        editOriginal?.takeIf { editDestinationId != null }?.let { original ->
            return AdminDestinationEditSnapshot(
                identityId = identityId.orEmpty(), original = original,
                originalUpdatedAt = editOriginalUpdatedAt.orEmpty(), form = readForm(),
                step = currentStep, previewMode = previewMode, pendingPayload = pendingUpdatePayload, photos = photoSelection,
                state = when (editState) {
                    AdminDestinationEditState.SAVING, AdminDestinationEditState.RECONCILING -> AdminDestinationEditState.AMBIGUOUS
                    else -> editState
                }
            )
        }
        // A request may have reached PostgREST during recreation. Reconcile its stable UUID
        // instead of restoring a permanent SUBMITTING/RECONCILING state.
        return AdminDraftFormLifecycle.snapshot(identityId, readForm(), currentStep, pendingPayload, submissionState, previewMode, photoSelection)
    }

    fun confirmAbandon(action: () -> Unit) {
        if (requestInFlight) {
            AlertDialog.Builder(this)
                .setTitle("Penyimpanan sedang berlangsung")
                .setMessage("Tunggu sampai status penyimpanan draft diketahui sebelum berpindah.")
                .setPositiveButton("Mengerti", null)
                .show()
            return
        }
        if (!isModified()) {
            val keepRecovery = identityId?.let { AdminDraftRecoveryStore.get(it) } != null
            clearPrivilegedDraft(clearRecovery = !keepRecovery)
            finish()
            action()
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Tinggalkan formulir?")
            .setMessage(if (submissionState == DraftSubmissionState.AMBIGUOUS) {
                "Formulir akan dibuang. Identitas pengiriman yang belum pasti disimpan sementara di memori untuk rekonsiliasi; insert ulang otomatis tidak dilakukan."
            } else "Perubahan yang belum disimpan akan dihapus.")
            .setNegativeButton("Lanjut mengisi", null)
            .setPositiveButton("Tinggalkan") { _, _ ->
                val preserve = submissionState == DraftSubmissionState.AMBIGUOUS && pendingPayload != null
                if (preserve) AdminDraftRecoveryStore.retain(identityId, pendingPayload)
                clearPrivilegedDraft(clearRecovery = !preserve)
                finish()
                action()
            }
            .show()
    }

    private fun setupSpinners() {
        setSpinner(priceType, listOf("Pilih harga", "Gratis", "Berbayar"))
        setSpinner(operationalStatus, listOf("Pilih status", "Buka", "Tutup sementara", "Belum diketahui"))
        setSpinner(regions, listOf("Memuat wilayah…"))
        setSpinner(categories, listOf("Memuat kategori…"))
    }

    private fun setupFacilityChecks() {
        val container = findViewById<LinearLayout>(R.id.draftFacilities)
        AdminDestinationDraftPolicy.facilityOptions.chunked(2).forEach { pair ->
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            pair.forEachIndexed { index, option ->
            val check = CheckBox(this).apply {
                text = option
                textSize = 14f
                setTextColor(getColor(R.color.text_primary))
                minHeight = dp(48)
                isAllCaps = false
                isSaveEnabled = false
            }
            facilityChecks[option] = check
                row.addView(check, LinearLayout.LayoutParams(0, -2, 1f).apply {
                    if (index == 0) marginEnd = dp(4) else marginStart = dp(4)
                })
            }
            if (pair.size == 1) row.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
            container.addView(row, LinearLayout.LayoutParams(-1, -2))
        }
    }

    private fun bindActions() {
        findViewById<View>(R.id.btnAdminDraftRetryAccess).setOnClickListener { verifyAccessAndLoadReferences() }
        findViewById<View>(R.id.btnDraftPrevious).setOnClickListener { if (currentStep > 0) { currentStep--; renderStep() } }
        findViewById<View>(R.id.btnDraftNext).setOnClickListener { nextStep() }
        findViewById<View>(R.id.btnDraftPreview).setOnClickListener { showPreview() }
        findViewById<View>(R.id.btnDraftPreviewBack).setOnClickListener {
            if (editDestinationId != null) {
                if (editState == AdminDestinationEditState.SAVING || editState == AdminDestinationEditState.RECONCILING) return@setOnClickListener
                if (editState == AdminDestinationEditState.AMBIGUOUS) { reconcileEdit(); return@setOnClickListener }
                previewMode = false
                renderStep()
                return@setOnClickListener
            }
            if (submissionState == DraftSubmissionState.SUBMITTING || submissionState == DraftSubmissionState.RECONCILING) return@setOnClickListener
            if (submissionState == DraftSubmissionState.AMBIGUOUS) {
                saveDraft(reconcile = true)
                return@setOnClickListener
            }
            if (submissionState == DraftSubmissionState.FAILED) {
                // A UUID conflict refers to another row; editing starts a new explicit submission.
                pendingPayload = null
                submissionState = DraftSubmissionState.IDLE
                findViewById<View>(R.id.tvDraftSaveMessage).visibility = View.GONE
            } else if (submissionState == DraftSubmissionState.REJECTED || submissionState == DraftSubmissionState.SAFE_TO_RETRY) {
                // The exact UUID was confirmed absent. Keep it and rebuild the intended payload
                // from any edits before retrying.
                submissionState = DraftSubmissionState.IDLE
                findViewById<View>(R.id.tvDraftSaveMessage).visibility = View.GONE
            }
            previewMode = false
            renderStep()
        }
        findViewById<View>(R.id.btnDraftSave).setOnClickListener {
            if (editDestinationId != null) saveEdit() else saveDraft(reconcile = false)
        }
        findViewById<View>(R.id.btnDraftReconcile).setOnClickListener {
            if (editDestinationId != null) {
                if (editState == AdminDestinationEditState.CONFLICT) confirmReloadLatest()
                else reconcileEdit()
            } else saveDraft(reconcile = true)
        }
    }

    private fun launchPhotoPicker(target: PhotoTarget) {
        if (!authorized || photoPreparing || requestInFlight) return
        pendingPhotoTarget = target
        photoPickerOwnerId = identityId
        photoPickerNeedsVerification = true
        photoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
    }

    private fun dispatchDeferredPhotoIfReady() {
        val pending = deferredPhotoPreparation ?: return
        val canPrepare = WizardPhotoDispatchPolicy.canPrepareNow(
            resultPresent = true,
            targetPresent = true,
            adminVerified = authorized && pending.ownerId != null && pending.ownerId == identityId && photoPickerOwnerId == identityId,
            authorizationRequestInFlight = requestInFlight,
            pickerReturnNeedsVerification = photoPickerNeedsVerification
        )
        if (!canPrepare) {
            return
        }
        deferredPhotoPreparation = null
        photoPickerOwnerId = null
        preparePickedPhoto(pending.uri, pending.target, pending.ownerId)
    }

    private fun preparePickedPhoto(uri: Uri, target: PhotoTarget, ownerId: String?) {
        if (!authorized || photoPreparing || ownerId == null || ownerId != identityId) return
        photoPreparing = true
        preparingPhotoTarget = target
        renderLocalPhotoControls()
        findViewById<View>(R.id.progressDraftPhoto).visibility = View.VISIBLE
        findViewById<View>(R.id.tvDraftPhotoPreparing).visibility = View.VISIBLE
        photoExecutor.execute {
            val prepared = runCatching {
                WizardPhotoPreparer(contentResolver, cacheDir).prepare(uri)
            }
            runOnUiThread {
                photoPreparing = false
                preparingPhotoTarget = null
                findViewById<View>(R.id.progressDraftPhoto).visibility = View.GONE
                findViewById<View>(R.id.tvDraftPhotoPreparing).visibility = View.GONE
                if (isFinishing || isDestroyed) { prepared.getOrNull()?.file?.delete(); return@runOnUiThread }
                if (!authorized || ownerId != identityId) { prepared.getOrNull()?.file?.delete(); renderLocalPhotoControls(); return@runOnUiThread }
                prepared.fold(onSuccess = { photo ->
                    val old = when (target) {
                        PhotoTarget.Main -> photoSelection.main
                        is PhotoTarget.Gallery -> photoSelection.gallery[target.index]
                    }
                    photoSelection = when (target) {
                        PhotoTarget.Main -> photoSelection.replaceMain(photo)
                        is PhotoTarget.Gallery -> photoSelection.replaceGallery(target.index, photo)
                    }
                    logPhotoFingerprint("prepared", target.key, photo)
                    old?.file?.takeIf { it.absolutePath != photo.filePath }?.delete()
                    renderLocalPhotoControls()
                    if (previewMode) references?.let { renderPreview(readForm(), it) }
                    Snackbar.make(findViewById(R.id.adminDraftScroll), "Foto siap untuk pratinjau lokal (${photo.width}×${photo.height}, ${photo.byteCount / 1024} KB).", Snackbar.LENGTH_LONG).show()
                }, onFailure = {
                    val message = when (it.message) {
                        "unsupported_image" -> "Format foto tidak didukung. Pilih JPEG, PNG, atau WebP."
                        "corrupt_image", "invalid_output" -> "File foto tidak dapat dibaca. Pilih gambar lain."
                        "output_too_large" -> "Foto belum dapat diperkecil ke ukuran yang aman. Pilih gambar lain."
                        else -> "Foto tidak dapat dibuka atau disiapkan. Pilih gambar lain."
                    }
                    renderLocalPhotoControls()
                    Snackbar.make(findViewById(R.id.adminDraftScroll), message, Snackbar.LENGTH_LONG).show()
                })
            }
        }
    }

    private fun removeMainPhoto() {
        if (photoPreparing) return
        val metadata = AdminPhotoSlotPolicy.metadataAt(persistedImages, "MAIN", 0)
        if (metadata != null && photoSelection.main != null) {
            photoSelection.main?.file?.delete(); photoSelection = photoSelection.replaceMain(null)
        } else if (metadata != null && editOriginal?.publicationStatus != "PUBLISHED") {
            photoSelection = photoSelection.toggleRemoval("MAIN", 0)
        } else if (metadata == null) {
            photoSelection.main?.file?.delete(); photoSelection = photoSelection.replaceMain(null)
        }
        renderLocalPhotoControls()
        if (previewMode) references?.let { renderPreview(readForm(), it) }
    }

    private fun removeGalleryPhoto(index: Int) {
        if (photoPreparing) return
        val metadata = AdminPhotoSlotPolicy.metadataAt(persistedImages, "GALLERY", index + 1)
        if (metadata != null && photoSelection.gallery[index] != null) {
            photoSelection.gallery[index]?.file?.delete(); photoSelection = photoSelection.replaceGallery(index, null)
        } else if (metadata != null) photoSelection = photoSelection.toggleRemoval("GALLERY", index + 1)
        else { photoSelection.gallery[index]?.file?.delete(); photoSelection = photoSelection.replaceGallery(index, null) }
        renderLocalPhotoControls()
        if (previewMode) references?.let { renderPreview(readForm(), it) }
    }

    private fun renderLocalPhotoControls() {
        val main = photoSelection.main
        val mainMetadata = AdminPhotoSlotPolicy.metadataAt(persistedImages, "MAIN", 0)
        val mainImage: ImageView = findViewById(R.id.ivDraftMainPhoto)
        val mainState: TextView = findViewById(R.id.tvDraftMainPhotoState)
        AdminPrivatePhotoViews.setSixteenByNine(findViewById(R.id.draftMainPhotoFrame))
        when {
            photoSelection.isRemoved("MAIN", 0) -> AdminPrivatePhotoViews.showEmpty(mainImage, mainState, "Akan dihapus")
            main != null -> AdminPrivatePhotoViews.showLocalImage(mainImage, mainState, { renderPreparedImage(mainImage, main, 600, "MAIN:0") }, if (mainMetadata != null) "Pengganti belum disimpan" else "Foto pilihan")
            else -> when (AdminPhotoSlotPolicy.state(mainMetadata != null, false, photoPreparing && preparingPhotoTarget == PhotoTarget.Main)) {
            AdminPhotoSlotState.LOADING_PERSISTED, AdminPhotoSlotState.PERSISTED, AdminPhotoSlotState.LOAD_FAILED ->
                AdminPrivatePhotoViews.bindPrivateImage(mainImage, mainState, mainMetadata!!, mediaRepository, photoExecutor, "Foto utama tersimpan")
            AdminPhotoSlotState.PENDING_LOCAL -> AdminPrivatePhotoViews.showEmpty(mainImage, mainState)
            AdminPhotoSlotState.PREPARING -> AdminPrivatePhotoViews.showEmpty(mainImage, mainState, "Menyiapkan foto")
            AdminPhotoSlotState.EMPTY -> AdminPrivatePhotoViews.showEmpty(mainImage, mainState)
            }
        }
        val mainPersisted = mainMetadata != null
        findViewById<com.google.android.material.button.MaterialButton>(R.id.btnDraftPickMainPhoto).apply {
            val undoRemoval = photoSelection.isRemoved("MAIN", 0)
            text = when { undoRemoval -> "Batalkan hapus"; mainPersisted -> "Ganti Foto"; main == null -> "Pilih foto utama"; else -> "Ganti Foto" }
            icon = getDrawable(if (undoRemoval) R.drawable.ic_photo_undo else if (mainPersisted || main != null) R.drawable.ic_photo_replace else R.drawable.ic_photo_add)
            iconTint = ColorStateList.valueOf(getColor(R.color.cocoa))
            iconSize = dp(22)
            contentDescription = text.toString()
            tooltipText = text.toString()
            isEnabled = authorized && !photoPreparing
        }
        findViewById<com.google.android.material.button.MaterialButton>(R.id.btnDraftRemoveMainPhoto).apply {
            val protected = mainPersisted && editOriginal?.publicationStatus == "PUBLISHED" && main == null
            val undo = mainPersisted && main != null || photoSelection.isRemoved("MAIN", 0)
            text = when { mainPersisted && main != null -> "Batalkan ganti"; photoSelection.isRemoved("MAIN", 0) -> "Batalkan hapus"; else -> "Hapus Foto" }
            icon = getDrawable(if (undo) R.drawable.ic_photo_undo else R.drawable.ic_photo_delete)
            iconTint = ColorStateList.valueOf(getColor(if (undo) R.color.cocoa else R.color.clay))
            iconSize = dp(22)
            contentDescription = text.toString()
            tooltipText = text.toString()
            isEnabled = authorized && !photoPreparing && (main != null || mainPersisted && !protected && !photoSelection.isRemoved("MAIN", 0))
            visibility = View.VISIBLE
        }
        findViewById<View>(R.id.tvDraftPhotoPreparing).visibility = if (photoPreparing) View.VISIBLE else View.GONE
        findViewById<View>(R.id.progressDraftPhoto).visibility = if (photoPreparing) View.VISIBLE else View.GONE
        findViewById<TextView>(R.id.tvDraftPhotoNote).text = if (editDestinationId != null)
            "Perubahan foto baru diterapkan saat disimpan. Foto utama yang sedang terbit tidak dapat dihapus."
        else "Pilih satu foto utama dan maksimal tiga foto galeri. Foto bersifat opsional."

        val slots = findViewById<LinearLayout>(R.id.draftGalleryPhotoSlots)
        slots.orientation = LinearLayout.HORIZONTAL
        if (slots.childCount != WizardPhotoPolicy.MAX_GALLERY) {
            slots.removeAllViews()
            repeat(WizardPhotoPolicy.MAX_GALLERY) { index ->
                val (card, _) = createGallerySlotViews(index)
                slots.addView(card, LinearLayout.LayoutParams(0, -2, 1f).apply {
                    if (index > 0) marginStart = dp(4)
                    if (index < WizardPhotoPolicy.MAX_GALLERY - 1) marginEnd = dp(4)
                })
            }
        }
        repeat(WizardPhotoPolicy.MAX_GALLERY) { index ->
            val photo = photoSelection.gallery[index]
            val persisted = AdminPhotoSlotPolicy.metadataAt(persistedImages, "GALLERY", index + 1)
            val slot = slots.getChildAt(index).tag as GallerySlotViews
            val preparing = photoPreparing && preparingPhotoTarget == PhotoTarget.Gallery(index)
            AdminPrivatePhotoViews.setSquare(slot.frame.frame)
            when {
                photoSelection.isRemoved("GALLERY", index + 1) -> AdminPrivatePhotoViews.showEmpty(slot.frame.image, slot.frame.state, "Akan dihapus")
                photo != null -> AdminPrivatePhotoViews.showLocalImage(slot.frame.image, slot.frame.state, { renderPreparedImage(slot.frame.image, photo, 400, "GALLERY:${index + 1}") }, if (persisted != null) "Pengganti belum disimpan" else "Foto pilihan")
                else -> when (AdminPhotoSlotPolicy.state(persisted != null, false, preparing)) {
                AdminPhotoSlotState.LOADING_PERSISTED, AdminPhotoSlotState.PERSISTED, AdminPhotoSlotState.LOAD_FAILED ->
                    AdminPrivatePhotoViews.bindPrivateImage(slot.frame.image, slot.frame.state, persisted!!, mediaRepository, photoExecutor, "Tersimpan")
                AdminPhotoSlotState.PENDING_LOCAL -> AdminPrivatePhotoViews.showEmpty(slot.frame.image, slot.frame.state)
                AdminPhotoSlotState.PREPARING -> AdminPrivatePhotoViews.showEmpty(slot.frame.image, slot.frame.state, "Menyiapkan foto")
                AdminPhotoSlotState.EMPTY -> AdminPrivatePhotoViews.showEmpty(slot.frame.image, slot.frame.state)
                }
            }
            slot.info.text = photo?.let { if (persisted != null) "Pengganti belum disimpan · ${it.byteCount / 1024} KB" else "${it.width}×${it.height} · ${it.byteCount / 1024} KB" }
                ?: if (photoSelection.isRemoved("GALLERY", index + 1)) "Penghapusan tertunda" else if (persisted != null) "Tersimpan" else ""
            slot.info.visibility = View.VISIBLE
            val pendingRemoval = photoSelection.isRemoved("GALLERY", index + 1)
            val pendingReplacement = persisted != null && photo != null
            val pickLabel = when { pendingRemoval -> "Batalkan hapus foto galeri ${index + 1}"; persisted != null || photo != null -> "Ganti foto galeri ${index + 1}"; else -> "Pilih foto galeri ${index + 1}" }
            slot.pick.setImageResource(if (pendingRemoval) R.drawable.ic_photo_undo else if (persisted != null || photo != null) R.drawable.ic_photo_replace else R.drawable.ic_photo_add)
            slot.pick.imageTintList = ColorStateList.valueOf(getColor(R.color.cocoa))
            slot.pick.contentDescription = pickLabel
            slot.pick.tooltipText = pickLabel
            slot.pick.isEnabled = authorized && !photoPreparing
            slot.pick.setOnClickListener { if (pendingRemoval) { photoSelection = photoSelection.toggleRemoval("GALLERY", index + 1); renderLocalPhotoControls() } else launchPhotoPicker(PhotoTarget.Gallery(index)) }
            slot.pick.visibility = View.VISIBLE
            val removeLabel = if (pendingReplacement) "Batalkan penggantian foto galeri ${index + 1}" else "Hapus foto galeri ${index + 1}"
            slot.remove.setImageResource(if (pendingReplacement) R.drawable.ic_photo_undo else R.drawable.ic_photo_delete)
            slot.remove.imageTintList = ColorStateList.valueOf(getColor(if (pendingReplacement) R.color.cocoa else R.color.clay))
            slot.remove.contentDescription = removeLabel
            slot.remove.tooltipText = removeLabel
            slot.remove.isEnabled = authorized && !photoPreparing && !pendingRemoval && (photo != null || persisted != null)
            // Keep the second action cell reserved so Add/Replace/Undo stays aligned across all cards.
            slot.remove.visibility = if (persisted == null && photo == null || pendingRemoval) View.INVISIBLE else View.VISIBLE
            slot.frame.state.contentDescription = if (persisted != null) "Foto galeri ${index + 1} tersimpan" else "Foto galeri ${index + 1}"
        }
    }

    private fun createGallerySlotViews(index: Int): Pair<LinearLayout, GallerySlotViews> {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(5), dp(5), dp(5), dp(5))
            background = getDrawable(R.drawable.bg_card)
        }
        val photoFrame = AdminPrivatePhotoViews.createFrame(this, "Slot foto galeri ${index + 1}")
        card.addView(photoFrame.frame, LinearLayout.LayoutParams(-1, dp(100)))
        AdminPrivatePhotoViews.setSquare(photoFrame.frame)
        card.addView(TextView(this).apply {
            text = "Galeri ${index + 1}"
            setTextColor(getColor(R.color.cocoa_dark)); textSize = 12f
            setTypeface(null, android.graphics.Typeface.BOLD); gravity = Gravity.CENTER; minHeight = dp(32)
        })
        val info = TextView(this).apply { setTextColor(getColor(R.color.text_secondary)); textSize = 10f; gravity = Gravity.CENTER; minHeight = dp(20) }
        card.addView(info)
        val pick = createGalleryActionButton(
            description = "Pilih foto galeri ${index + 1}",
            tint = R.color.cocoa,
            icon = R.drawable.ic_photo_add
        ).apply {
            setOnClickListener { launchPhotoPicker(PhotoTarget.Gallery(index)) }
        }
        val remove = createGalleryActionButton(
            description = "Hapus foto galeri ${index + 1}",
            tint = R.color.clay,
            icon = R.drawable.ic_photo_delete
        ).apply {
            visibility = View.GONE
            setOnClickListener { removeGalleryPhoto(index) }
        }
        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        actions.addView(pick, LinearLayout.LayoutParams(0, dp(48), 1f))
        actions.addView(remove, LinearLayout.LayoutParams(0, dp(48), 1f))
        card.addView(actions, LinearLayout.LayoutParams(-1, dp(48)))
        val views = GallerySlotViews(photoFrame, info, pick, remove)
        card.tag = views
        return card to views
    }

    private fun createGalleryActionButton(description: String, tint: Int, icon: Int) = ImageButton(this).apply {
        setImageResource(icon)
        imageTintList = ColorStateList.valueOf(getColor(tint))
        scaleType = ImageView.ScaleType.CENTER
        val selectable = android.util.TypedValue()
        theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, selectable, true)
        if (selectable.resourceId != 0) setBackgroundResource(selectable.resourceId)
        minimumWidth = dp(48)
        minimumHeight = dp(48)
        contentDescription = description
        tooltipText = description
        isFocusable = true
        isClickable = true
    }
    private fun renderMediaRecoveryNotice() {
        if (!persistedImagesLoaded || editDestinationId == null) return
        val container = findViewById<LinearLayout>(if (previewMode) R.id.draftPreviewMediaRecovery else R.id.draftMediaRecovery)
        container.removeAllViews()
        container.visibility = View.GONE
        val pending = identityId?.let { owner -> editDestinationId?.let { destination -> AdminMediaRecoveryJournal(applicationContext).pending(owner, destination) } }.orEmpty()
        if (pending.isNotEmpty()) {
            container.visibility = View.VISIBLE
            container.addView(TextView(this).apply {
                text = "Ada ${pending.size} operasi foto yang belum selesai. Pemeriksaan memakai object yang sama; upload tidak diulang untuk operasi ambigu."
                setTextColor(getColor(R.color.text_secondary)); setPadding(0, dp(10), 0, dp(6))
            })
            container.addView(TextView(this).apply {
                text = "Rekonsiliasi foto tertunda"; setTextColor(getColor(R.color.cocoa)); minHeight = dp(48); gravity = Gravity.CENTER_VERTICAL
                setOnClickListener { reconcilePendingMedia(pending) }
            })
        }
        val pendingCleanup = cleanupJobs?.let(AdminMediaCleanupPolicy::pending).orEmpty()
        if (pendingCleanup.isNotEmpty()) {
            container.visibility = View.VISIBLE
            val retryBatch = AdminMediaCleanupPolicy.retryBatch(pendingCleanup)
            val panel = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = getDrawable(R.drawable.bg_card)
                setPadding(dp(12), dp(9), dp(12), dp(8))
            }
            panel.addView(TextView(this).apply {
                text = "Pembersihan foto tertunda (${pendingCleanup.size})"
                setTextColor(getColor(R.color.cocoa_dark)); textSize = 14f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
            })
            panel.addView(TextView(this).apply {
                text = cleanupFeedback ?: "${pendingCleanup.size} objek foto lama belum selesai dibersihkan. Foto aktif tetap aman."
                setTextColor(getColor(R.color.text_secondary)); textSize = 12f
                setPadding(0, dp(3), 0, dp(3))
            })
            if (cleanupRetryInFlight) {
                panel.addView(ProgressBar(this).apply {
                    isIndeterminate = true
                    indeterminateTintList = ColorStateList.valueOf(getColor(R.color.cocoa))
                    contentDescription = "Memeriksa status pembersihan foto"
                }, LinearLayout.LayoutParams(dp(24), dp(24)).apply { topMargin = dp(4) })
            } else if (retryBatch.isNotEmpty() && authorized) {
                val retry = TextView(this).apply {
                    text = "Coba pembersihan lagi"
                    setTextColor(getColor(R.color.cocoa))
                    gravity = Gravity.CENTER_VERTICAL
                    minHeight = dp(48)
                    isFocusable = true
                    contentDescription = "Coba lagi untuk ${retryBatch.size} pekerjaan pembersihan foto"
                    tooltipText = contentDescription
                    isEnabled = !requestInFlight
                    setOnClickListener { retryDestinationCleanup(pendingCleanup) }
                }
                panel.addView(retry)
            }
            container.addView(panel, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        }
        val destination = editDestinationId
        val owner = identityId
        if (destination != null && owner != null && cleanupStatusRequestedFor != destination && authorized) {
            cleanupStatusRequestedFor = destination
            executor.execute {
                val result = runCatching { runBlocking {
                    if (!verifyMediaAuthorization(owner, editOriginal ?: return@runBlocking null)) null
                    else mediaRepository.cleanupJobs(destination)
                } }.getOrNull()
                runOnUiThread {
                    if (isFinishing || isDestroyed || identityId != owner) return@runOnUiThread
                    cleanupJobs = result
                    renderMediaRecoveryNotice()
                }
            }
        }
    }

    private fun retryDestinationCleanup(jobs: List<AdminMediaCleanupJob>) {
        val owner = identityId ?: return
        val row = editOriginal ?: return
        if (!authorized || requestInFlight) return
        val batch = AdminMediaCleanupPolicy.retryBatch(jobs)
        if (batch.isEmpty()) return
        requestInFlight = true
        cleanupRetryInFlight = true
        cleanupFeedback = null
        renderMediaRecoveryNotice()
        executor.execute {
            val allowed = runCatching { runBlocking { verifyMediaAuthorization(owner, row) } }.getOrDefault(false)
            var workerOutcome: CleanupWorkerOutcome? = null
            val retryResults = if (allowed) runCatching { runBlocking {
                batch.map { mediaRepository.retryCleanup(it.jobId) }
            } }.getOrNull() else null
            if (retryResults?.any { it == "PENDING" || it == "RETRY" } == true) {
                workerOutcome = runCatching { runBlocking {
                    if (verifyMediaAuthorization(owner, row)) mediaRepository.invokeCleanupWorker(AdminMediaCleanupPolicy.MAX_BATCH_SIZE)
                    else CleanupWorkerOutcome.Failed
                } }.getOrDefault(CleanupWorkerOutcome.Failed)
            }
            val latest = if (allowed) runCatching { runBlocking { mediaRepository.cleanupJobs(row.id) } }.getOrNull() else null
            runOnUiThread {
                requestInFlight = false
                cleanupRetryInFlight = false
                if (isFinishing || isDestroyed || identityId != owner) return@runOnUiThread
                cleanupStatusRequestedFor = row.id
                val statusJobs = if (allowed) latest ?: cleanupJobs else null
                cleanupJobs = statusJobs
                val stillPending = statusJobs?.let(AdminMediaCleanupPolicy::pending)
                val pendingCount = stillPending?.size
                cleanupFeedback = when {
                    !allowed -> "Akses Admin perlu diverifikasi kembali. Tidak ada status pembersihan yang diubah oleh aplikasi."
                    latest == null -> "Status pembersihan belum dapat diperbarui. Coba lagi saat koneksi tersedia."
                    pendingCount == 0 -> null
                    workerOutcome is CleanupWorkerOutcome.Failed -> "$pendingCount objek foto lama masih menunggu. Penghapusan fisik belum terkonfirmasi."
                    else -> "$pendingCount objek foto lama masih menunggu. Penghapusan fisik belum terkonfirmasi."
                }
                renderMediaRecoveryNotice()
                if (stillPending?.isEmpty() == true) {
                    Snackbar.make(findViewById(R.id.adminDraftScroll), "Semua pembersihan foto telah dikonfirmasi.", Snackbar.LENGTH_LONG).show()
                } else if (stillPending == null) {
                    Snackbar.make(findViewById(R.id.adminDraftScroll), "Status pembersihan belum dapat diperbarui.", Snackbar.LENGTH_LONG).show()
                }
            }
        }
    }
    private fun reconcilePendingMedia(operations: List<AdminMediaOperation>) {
        val row = editOriginal ?: return
        val owner = identityId ?: return
        if (!authorized || requestInFlight) return
        requestInFlight = true
        findViewById<View>(R.id.draftSaveProgress).visibility = View.VISIBLE
        executor.execute {
            val outcome = runCatching { runBlocking {
                mediaRepository.reconcilePending(owner, row.id, operations, verifyAdmin = {
                    verifyMediaAuthorization(owner, row)
                }, totalCount = operations.size, onProgress = ::reportPhotoProgress)
            } }.getOrElse { AdminMediaWriteResult.Partial(emptyList(), "readback", true) }
            val latest = if (outcome is AdminMediaWriteResult.Confirmed) runBlocking { mediaRepository.fetchMetadata(row.id) } else null
            runOnUiThread {
                requestInFlight = false
                findViewById<View>(R.id.draftSaveProgress).visibility = View.GONE
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (outcome is AdminMediaWriteResult.Confirmed && latest != null) {
                    persistedImages = latest
                    showEditMessage("Foto tertunda berhasil direkonsiliasi dan ditautkan ke destinasi.", false)
                } else showEditMessage("Status foto tertunda belum dapat dipastikan. Tidak ada upload ulang; coba pemeriksaan lagi setelah koneksi tersedia.", true)
                renderMediaRecoveryNotice()
            }
        }
    }

    private fun renderPreparedImage(view: ImageView, photo: PreparedWizardPhoto?, maxEdge: Int, slot: String? = null) {
        view.tag = null
        val file = photo?.file?.takeIf { it.isFile }
        if (file == null) {
            view.setImageResource(R.drawable.ic_photo_placeholder)
            view.scaleType = ImageView.ScaleType.CENTER_INSIDE
            view.contentDescription = "Foto belum dipilih"
            return
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        val diagnosticBytes = if (BuildConfig.DEBUG && slot == "GALLERY:1") runCatching { file.readBytes() }.getOrNull() else null
        diagnosticBytes?.let { Log.i("BandooraPhoto", "event=preview_decode_start slot=$slot bytes=${it.size} sha256=${WizardPhotoFingerprint.sha256(it)}") }
        var sample = 1
        while (kotlin.math.max(bounds.outWidth / sample, bounds.outHeight / sample) > maxEdge) sample *= 2
        val bitmap = BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample })
        if (bitmap != null) {
            view.setImageBitmap(bitmap)
            view.scaleType = ImageView.ScaleType.CENTER_CROP
            view.contentDescription = "Pratinjau foto"
            diagnosticBytes?.let { Log.i("BandooraPhoto", "event=preview_decoded slot=$slot sha256=${WizardPhotoFingerprint.sha256(it)}") }
        } else view.setImageResource(R.drawable.ic_photo_placeholder)
    }

    private fun logPhotoFingerprint(stage: String, slot: String, photo: PreparedWizardPhoto) {
        if (!BuildConfig.DEBUG || slot != "GALLERY:1") return
        val bytes = runCatching { photo.file.readBytes() }.getOrNull() ?: return
        Log.i("BandooraPhoto", "event=$stage slot=$slot width=${photo.width} height=${photo.height} bytes=${bytes.size} sha256=${WizardPhotoFingerprint.sha256(bytes)}")
    }

    private data class PendingPhotoPreparation(val uri: Uri, val target: PhotoTarget, val ownerId: String?)
    private sealed interface PhotoTarget {
        val key: String
        data object Main : PhotoTarget { override val key = "MAIN:0" }
        data class Gallery(val index: Int) : PhotoTarget { override val key get() = "GALLERY:${index + 1}" }
    }

    private fun verifyAccessAndLoadReferences() {
        if (requestInFlight || isFinishing || isDestroyed) return
        requestInFlight = true
        authorized = false
        formContent.visibility = View.GONE
        gate.visibility = View.GONE
        loading.visibility = View.VISIBLE
        executor.execute {
            var result = runCatching {
                runBlocking {
                    when (val access = AdminAccess.verifyCurrentAdmin()) {
                        is AdminAccessVerification.Verified -> {
                            val refs = if (references == null) repository.loadDraftReferences() else references
                            val pending = if (editDestinationId == null) AdminDraftRecoveryStore.get(access.identity.id) else null
                            val pendingResult = pending?.let { repository.reconcileDraft(it.payload) }
                            val editLookup = editDestinationId?.let { repository.fetchDestination(it) }
                            val media = (editLookup as? AdminDestinationLookup.Found)?.let { mediaRepository.fetchMetadata(it.row.id) }
                            DraftAccessResult.Verified(access.identity, refs, pending, pendingResult, editLookup, media)
                        }
                        AdminAccessVerification.TemporarilyUnavailable -> DraftAccessResult.Retry
                        AdminAccessVerification.Denied -> DraftAccessResult.Denied
                    }
                }
            }.getOrElse { DraftAccessResult.Retry }
            runOnUiThread {
                requestInFlight = false
                loading.visibility = View.GONE
                if (isFinishing || isDestroyed) return@runOnUiThread
                when (result) {
                    DraftAccessResult.Denied -> {
                        clearPrivilegedDraft()
                        AdminAccess.returnToPublicHome(this)
                    }
                    DraftAccessResult.Retry -> showAccessError(AdminAccess.connectionMessage(this))
                    is DraftAccessResult.Verified -> {
                        if (identityId != null && identityId != result.identity.id) clearPrivilegedDraft()
                        AdminDraftRecoveryStore.clearUnless(result.identity.id)
                        if (retainedCreate != null) {
                            val state = retainedCreate!!
                            if (state.identityId == result.identity.id) applyRetained(state) else clearPrivilegedDraft()
                            retainedCreate = null
                        }
                        identityId = result.identity.id
                        authorized = true
                        if (editDestinationId == null) {
                            val pendingMedia = AdminMediaRecoveryJournal(applicationContext).pendingForOwner(result.identity.id)
                            if (pendingMedia.isNotEmpty()) {
                                val destination = pendingMedia.first().destinationId
                                showAccessError("Ada ${pendingMedia.size} operasi foto pada destinasi tersimpan yang perlu diperiksa. Wizard baru ditahan agar tidak membuat operasi tambahan.")
                                findViewById<View>(R.id.btnAdminDraftRetryAccess).apply {
                                    (this as? TextView)?.text = "Buka destinasi terkait"
                                    setOnClickListener {
                                        if (runCatching { UUID.fromString(destination) }.isSuccess) {
                                            startActivity(Intent(this@AdminDestinationCreateActivity, AdminDestinationCreateActivity::class.java)
                                                .putExtra(EXTRA_DESTINATION_ID, destination))
                                            finish()
                                        }
                                    }
                                }
                                return@runOnUiThread
                            }
                        }
                        if (editDestinationId == null) when (val pendingResult = result.pendingResult) {
                            is AdminDestinationCreateResult.Confirmed -> {
                                AdminDraftRecoveryStore.clear(result.identity.id)
                                openConfirmedDraft(pendingResult.row.name)
                                return@runOnUiThread
                            }
                            AdminDestinationCreateResult.Conflict -> {
                                showAccessError("UUID pengiriman sebelumnya ditemukan dengan isi berbeda. Tidak ada data yang ditimpa. Periksa daftar draft sebelum melanjutkan.")
                                return@runOnUiThread
                            }
                            is AdminDestinationCreateResult.Ambiguous -> {
                                showAccessError("Status pengiriman sebelumnya belum dapat diverifikasi. Wizard baru ditahan untuk mencegah duplikasi; coba lagi untuk memeriksa UUID yang sama.")
                                return@runOnUiThread
                            }
                            AdminDestinationCreateResult.NotFound -> AdminDraftRecoveryStore.clear(result.identity.id)
                            is AdminDestinationCreateResult.Rejected, null -> Unit
                        }
                        if (result.references == null) showAccessError("Wilayah dan kategori belum dapat dimuat. Coba lagi.")
                        else {
                            references = result.references
                            bindReferences(result.references)
                            if (editDestinationId != null && result.editLookup is AdminDestinationLookup.Found) {
                                if (result.editMedia == null) {
                                    showAccessError("Foto tersimpan belum dapat diverifikasi. Coba lagi sebelum mengedit agar slot yang ada tetap terlindungi.")
                                    return@runOnUiThread
                                }
                                persistedImages = result.editMedia
                                persistedImagesLoaded = true
                                renderMediaRecoveryNotice()
                            }
                            if (retainedEdit != null) {
                                val state = retainedEdit!!
                                retainedEdit = null
                                if (state.identityId == result.identity.id) applyEditRetained(state) else clearPrivilegedDraft()
                            } else if (editDestinationId != null && editOriginal == null) {
                                when (val lookup = result.editLookup) {
                                    AdminDestinationLookup.Missing, null -> {
                                        showAccessError("Destinasi tidak ditemukan. Kembali ke daftar lalu muat ulang.")
                                        return@runOnUiThread
                                    }
                                    AdminDestinationLookup.Unavailable -> {
                                        showAccessError("Data wisata belum dapat dimuat. Coba lagi.")
                                        return@runOnUiThread
                                    }
                                    is AdminDestinationLookup.Found -> populateEditForm(lookup.row, result.references)
                                }
                            }
                            gate.visibility = View.GONE
                            formContent.visibility = View.VISIBLE
                            renderStep()
                            if (photoPickerNeedsVerification) {
                                photoPickerNeedsVerification = false
                            }
                            dispatchDeferredPhotoIfReady()
                        }
                    }
                }
            }
        }
    }

    private fun showAccessError(message: String) {
        authorized = false
        formContent.visibility = View.GONE
        loading.visibility = View.GONE
        gate.visibility = View.VISIBLE
        errorText.text = message
        findViewById<View>(R.id.btnAdminDraftRetryAccess).isEnabled = true
    }

    private fun bindReferences(value: AdminDestinationReferences) {
        val previous = readForm()
        setSpinner(regions, listOf("Pilih wilayah") + value.regions.map { "${it.name} · ${it.code}" })
        setSpinner(categories, listOf("Pilih kategori") + value.categories.map { "${it.name} · ${it.code}" })
        selectReference(regions, value.regions.map { it.code }, previous.regionCode ?: restoredRegionCode)
        selectReference(categories, value.categories.map { it.code }, previous.categoryCode ?: restoredCategoryCode)
        restoredRegionCode = null
        restoredCategoryCode = null
    }

    private fun selectReference(spinner: Spinner, codes: List<String>, selected: String?) {
        spinner.setSelection(if (selected == null) 0 else (codes.indexOf(selected) + 1).coerceAtLeast(0))
    }

    private fun nextStep() {
        val refs = references ?: return
        captureSelections()
        validationFor(currentStep, refs)?.let { return }
        hideKeyboard()
        currentStep = (currentStep + 1).coerceAtMost(3)
        renderStep()
    }

    private fun showPreview() {
        val refs = references ?: return
        captureSelections()
        (0..3).firstNotNullOfOrNull { validationFor(it, refs) }?.let { return }
        hideKeyboard()
        renderPreview(readForm(), refs)
        previewMode = true
        renderStep()
    }

    private fun validationFor(step: Int, refs: AdminDestinationReferences): AdminDestinationDraftPolicy.Validation? {
        val form = readForm()
        val error = AdminDestinationDraftPolicy.validateStep(step, form, refs)
        clearFieldErrors()
        if (error != null) {
            val id = when (error.field) {
                "name" -> R.id.etDraftName
                "shortDescription" -> R.id.etDraftShortDescription
                "fullDescription" -> R.id.etDraftFullDescription
                "address" -> R.id.etDraftAddress
                "priceInformation" -> R.id.etDraftPriceInformation
                "coordinates" -> R.id.etDraftLatitude
                else -> null
            }
            id?.let { findViewById<EditText>(it).error = error.message }
            when (error.field) {
                "region" -> findViewById<TextView>(R.id.tvDraftRegionError).text = error.message
                "category" -> findViewById<TextView>(R.id.tvDraftCategoryError).text = error.message
                "coordinates" -> findViewById<TextView>(R.id.tvDraftCoordinateError).text = error.message
                "priceType" -> findViewById<TextView>(R.id.tvDraftPriceTypeError).text = error.message
                "operationalStatus" -> findViewById<TextView>(R.id.tvDraftOperationalError).text = error.message
            }
            currentStep = step
            renderStep()
        }
        return error
    }

    private fun clearFieldErrors() {
        listOf(R.id.etDraftName, R.id.etDraftShortDescription, R.id.etDraftFullDescription,
            R.id.etDraftAddress, R.id.etDraftLatitude, R.id.etDraftLongitude, R.id.etDraftPriceInformation).forEach {
            findViewById<EditText>(it).error = null
        }
        listOf(R.id.tvDraftRegionError, R.id.tvDraftCategoryError, R.id.tvDraftCoordinateError,
            R.id.tvDraftPriceTypeError, R.id.tvDraftOperationalError).forEach { findViewById<TextView>(it).text = "" }
    }

    private fun renderStep() {
        val editing = editDestinationId != null
        val busy = requestInFlight || (editing && editState in setOf(AdminDestinationEditState.SAVING, AdminDestinationEditState.RECONCILING))
        val canSave = if (editing) editState in setOf(AdminDestinationEditState.IDLE, AdminDestinationEditState.REJECTED, AdminDestinationEditState.SAFE_TO_RETRY) ||
            (editState == AdminDestinationEditState.SAVED && photoSelection.hasPendingChanges)
            else DraftSubmissionPolicy.maySubmit(submissionState) || (submissionState == DraftSubmissionState.SAVED && photoSelection.hasPendingChanges)
        val canEdit = if (editing) editState !in setOf(AdminDestinationEditState.SAVING, AdminDestinationEditState.RECONCILING)
            else DraftSubmissionPolicy.mayEdit(submissionState)
        listOf(R.id.draftProgressSegment1, R.id.draftProgressSegment2, R.id.draftProgressSegment3, R.id.draftProgressSegment4)
            .forEachIndexed { index, id -> findViewById<View>(id).setBackgroundColor(getColor(if (previewMode || index <= currentStep) R.color.cocoa else R.color.divider)) }
        renderLocalPhotoControls()
        if (previewMode) {
            references?.let { renderPreview(readForm(), it) }
            stepViews.forEach { it.visibility = View.GONE }
            previewView.visibility = View.VISIBLE
            findViewById<TextView>(R.id.tvDraftProgress).text = if (editing) "Pratinjau perubahan" else "Pratinjau draft"
            findViewById<View>(R.id.btnDraftPrevious).visibility = View.GONE
            findViewById<View>(R.id.btnDraftNext).visibility = View.GONE
            findViewById<View>(R.id.btnDraftPreview).visibility = View.GONE
            findViewById<View>(R.id.draftNavigationRow).visibility = View.GONE
            findViewById<View>(R.id.btnDraftSave).isEnabled = authorized && !busy && canSave
            findViewById<TextView>(R.id.btnDraftPreviewBack).text = "Kembali mengedit"
            findViewById<View>(R.id.btnDraftPreviewBack).isEnabled = authorized && !busy && canEdit
            findViewById<View>(R.id.btnDraftReconcile).apply {
                visibility = if (editing && editState in setOf(AdminDestinationEditState.AMBIGUOUS, AdminDestinationEditState.CONFLICT) ||
                    !editing && submissionState == DraftSubmissionState.AMBIGUOUS) View.VISIBLE else View.GONE
                if (editing) (this as? TextView)?.text = if (editState == AdminDestinationEditState.CONFLICT) "Muat ulang data terbaru" else "Periksa status perubahan"
            }
            return
        }
        stepViews.forEachIndexed { index, view -> view.visibility = if (index == currentStep) View.VISIBLE else View.GONE }
        previewView.visibility = View.GONE
        findViewById<TextView>(R.id.tvDraftProgress).text = "Langkah ${currentStep + 1} dari 4 · ${listOf("Informasi Dasar", "Lokasi & Kategori", "Foto Wisata", "Informasi Kunjungan")[currentStep]}"
        findViewById<View>(R.id.btnDraftPrevious).visibility = if (currentStep > 0) View.VISIBLE else View.GONE
        findViewById<View>(R.id.btnDraftNext).visibility = if (currentStep < 3) View.VISIBLE else View.GONE
        findViewById<View>(R.id.btnDraftPreview).visibility = if (currentStep == 3) View.VISIBLE else View.GONE
        findViewById<View>(R.id.draftNavigationRow).visibility = View.VISIBLE
        findViewById<View>(R.id.draftSaveProgress).visibility = if (busy || submissionState == DraftSubmissionState.SUBMITTING || submissionState == DraftSubmissionState.RECONCILING) View.VISIBLE else View.GONE
        findViewById<View>(R.id.btnDraftSave).isEnabled = authorized && !busy && canSave
        findViewById<View>(R.id.btnDraftReconcile).visibility = View.GONE
    }

    private fun renderPreviewPhotos() {
        val mainMetadata = AdminPhotoSlotPolicy.metadataAt(persistedImages, "MAIN", 0)
        val mainImage = findViewById<ImageView>(R.id.ivDraftPreviewMainPhoto)
        val mainState = findViewById<TextView>(R.id.tvDraftPreviewMainState)
        val mainFrame = findViewById<FrameLayout>(R.id.draftPreviewMainPhotoFrame)
        AdminPrivatePhotoViews.setSixteenByNine(mainFrame)
        if (photoSelection.isRemoved("MAIN", 0)) AdminPrivatePhotoViews.showEmpty(mainImage, mainState, "Akan dihapus")
        else if (photoSelection.main != null) {
            AdminPrivatePhotoViews.showLocalImage(mainImage, mainState, { renderPreparedImage(mainImage, photoSelection.main, 600, "MAIN:0") }, if (mainMetadata != null) "Pengganti belum disimpan" else "Foto pilihan")
        } else if (mainMetadata != null) {
            AdminPrivatePhotoViews.bindPrivateImage(mainImage, mainState, mainMetadata, mediaRepository, photoExecutor, "Foto utama tersimpan")
        } else AdminPrivatePhotoViews.showEmpty(mainImage, mainState)

        val row = findViewById<LinearLayout>(R.id.draftPreviewGalleryPhotos)
        row.removeAllViews()
        val occupied = (1..WizardPhotoPolicy.MAX_GALLERY).mapNotNull { slot ->
            val metadata = AdminPhotoSlotPolicy.metadataAt(persistedImages, "GALLERY", slot)
            val local = photoSelection.gallery[slot - 1]
            if ((metadata == null && local == null) || photoSelection.isRemoved("GALLERY", slot)) null else Triple(slot, metadata, local)
        }
        row.visibility = if (occupied.isEmpty()) View.GONE else View.VISIBLE
        occupied.forEachIndexed { position, (slotNumber, metadata, local) ->
            val frame = AdminPrivatePhotoViews.createFrame(this, "Foto galeri $slotNumber")
            AdminPrivatePhotoViews.setSquare(frame.frame)
            if (local != null) AdminPrivatePhotoViews.showLocalImage(frame.image, frame.state, { renderPreparedImage(frame.image, local, 400, "GALLERY:$slotNumber") }, if (metadata != null) "Pengganti belum disimpan" else "Foto pilihan")
            else AdminPrivatePhotoViews.bindPrivateImage(frame.image, frame.state, metadata!!, mediaRepository, photoExecutor, "Tersimpan")
            row.addView(frame.frame, LinearLayout.LayoutParams(0, dp(96), 1f).apply {
                if (position > 0) marginStart = dp(4)
                if (position < occupied.lastIndex) marginEnd = dp(4)
            })
        }
    }
    private fun renderPreview(form: AdminDestinationDraft, refs: AdminDestinationReferences) {
        val regionName = refs.regions.firstOrNull { it.code == form.regionCode }?.name.orEmpty()
        val categoryName = refs.categories.firstOrNull { it.code == form.categoryCode }?.name.orEmpty()
        val coordinates = if (form.latitude.isBlank()) "Tidak diatur" else "${form.latitude.trim()}, ${form.longitude.trim()}"
        val price = if (form.priceType == "FREE") "Gratis" else "Berbayar"
        val facilities = form.facilities.joinToString().ifBlank { "Belum dipilih" }
        val status = when (form.operationalStatus) { "OPEN" -> "Buka"; "TEMPORARILY_CLOSED" -> "Tutup sementara"; else -> "Belum diketahui" }
        findViewById<TextView>(R.id.tvDraftPreviewName).text = form.name.trim()
        findViewById<TextView>(R.id.tvDraftPreviewStatus).text = editOriginal?.publicationStatus ?: "DRAFT"
        findViewById<TextView>(R.id.tvDraftPreviewRegionCategory).text = "$regionName · $categoryName"
        findViewById<TextView>(R.id.tvDraftPreviewShort).text = form.shortDescription.trim()
        findViewById<TextView>(R.id.tvDraftPreviewFull).text = form.fullDescription.trim()
        findViewById<TextView>(R.id.tvDraftPreviewAddress).text = form.address.trim()
        findViewById<TextView>(R.id.tvDraftPreviewCoordinates).text = "Koordinat: $coordinates"
        findViewById<TextView>(R.id.tvDraftPreviewPrice).text = "Harga: $price"
        findViewById<TextView>(R.id.tvDraftPreviewPriceInfo).apply {
            text = "Informasi harga: ${form.priceInformation.trim().ifBlank { "Tidak ada informasi tambahan" }}"
        }
        findViewById<TextView>(R.id.tvDraftPreviewFacilities).text = "Fasilitas: $facilities"
        findViewById<TextView>(R.id.tvDraftPreviewHours).text = "Jam operasional: ${form.operatingHours.trim().ifBlank { "Belum diisi" }}"
        findViewById<TextView>(R.id.tvDraftPreviewOperational).text = "Status operasional: $status"
        renderPreviewPhotos()
        renderMediaRecoveryNotice()
        findViewById<TextView>(R.id.tvDraftPhotoNote).text = if (photoSelection.hasPendingChanges)
            "Perubahan foto masih lokal sampai kamu memilih Simpan. Foto tersimpan tetap aman sebelum perubahan dikonfirmasi."
        else if (editDestinationId != null) "Foto tersimpan tetap dipertahankan. Kamu dapat mengganti atau menghapus foto lalu menyimpan perubahan."
        else "Draft dapat disimpan tanpa foto. Foto utama dan galeri dapat ditambahkan pada slot kosong."
        findViewById<TextView>(R.id.tvDraftPreviewPhotoNote).text = if (photoSelection.hasPendingChanges)
            "Perubahan foto diterapkan setelah Simpan Perubahan. Membatalkan editor tidak mengubah foto tersimpan."
        else "Foto tersimpan yang sudah ada tidak diubah."
        if (editDestinationId != null) {
            findViewById<View>(R.id.btnDraftSave).isEnabled = authorized && !requestInFlight && (
                editState in setOf(AdminDestinationEditState.IDLE, AdminDestinationEditState.REJECTED, AdminDestinationEditState.SAFE_TO_RETRY) ||
                    editState == AdminDestinationEditState.SAVED && photoSelection.hasPendingChanges)
            findViewById<View>(R.id.btnDraftReconcile).visibility = if (editState in setOf(AdminDestinationEditState.AMBIGUOUS, AdminDestinationEditState.CONFLICT)) View.VISIBLE else View.GONE
            (findViewById<View>(R.id.btnDraftReconcile) as? TextView)?.text = if (editState == AdminDestinationEditState.CONFLICT) "Muat ulang data terbaru" else "Periksa status perubahan"
            return
        }
        if (submissionState == DraftSubmissionState.AMBIGUOUS) {
            findViewById<TextView>(R.id.tvDraftSaveMessage).apply {
                text = "Pemeriksaan memakai data pada saat penyimpanan pertama. Perubahan formulir tidak mengubah pengiriman yang sedang direkonsiliasi."
                visibility = View.VISIBLE
            }
        }
    }

    private fun saveDraft(reconcile: Boolean) {
        if (!authorized || requestInFlight) return
        confirmedDraftRow?.let { startMediaPersistence(it, isEdit = false); return }
        if (submissionState == DraftSubmissionState.SAVED && pendingPayload != null) submissionState = DraftSubmissionState.IDLE
        if (reconcile && !DraftSubmissionPolicy.mayReconcile(submissionState)) return
        if (!reconcile && !DraftSubmissionPolicy.maySubmit(submissionState)) return
        val refs = references ?: return
        if (!reconcile) {
            (0..3).firstNotNullOfOrNull { validationFor(it, refs) }?.let { return }
            val stableId = pendingPayload?.submissionId?.let { runCatching { UUID.fromString(it) }.getOrNull() } ?: UUID.randomUUID()
            pendingPayload = AdminDestinationDraftPolicy.payload(readForm(), refs, stableId)
        }
        val payload = pendingPayload ?: return
        requestInFlight = true
        submissionState = if (reconcile) DraftSubmissionState.RECONCILING else DraftSubmissionState.SUBMITTING
        setSavingUi(true, reconcile)
        executor.execute {
            var result = runCatching {
                runBlocking {
                    when (val access = AdminAccess.verifyCurrentAdmin()) {
                        is AdminAccessVerification.Verified -> if (access.identity.id != identityId) DraftSaveResult.Denied
                            else {
                                val write = if (reconcile) repository.reconcileOrRetryDraft(payload) else repository.createDraft(payload)
                                when (write) {
                                    is AdminDestinationCreateResult.Confirmed -> DraftSaveResult.Confirmed(write.row)
                                    AdminDestinationCreateResult.NotFound -> DraftSaveResult.NotFound
                                    AdminDestinationCreateResult.Conflict -> DraftSaveResult.Conflict
                                    is AdminDestinationCreateResult.Ambiguous -> DraftSaveResult.Ambiguous(write)
                                    is AdminDestinationCreateResult.Rejected -> DraftSaveResult.Rejected(write)
                                }
                            }
                        AdminAccessVerification.TemporarilyUnavailable -> DraftSaveResult.Retry
                        AdminAccessVerification.Denied -> DraftSaveResult.Denied
                    }
                }
            }.getOrElse { DraftSaveResult.Ambiguous(AdminDestinationCreateResult.Ambiguous(stage = "ui_request")) }
            logSafeDraftResult(payload.submissionId, result)
            runOnUiThread {
                requestInFlight = false
                if (isFinishing || isDestroyed) return@runOnUiThread
                setSavingUi(false, reconcile)
                when (result) {
                    is DraftSaveResult.Confirmed -> {
                        submissionState = DraftSubmissionState.SAVED
                        confirmedDraftRow = result.row
                        if (selectedMediaSlots().isEmpty()) finishCreatedDraft(result.row)
                        else startMediaPersistence(result.row, isEdit = false)
                    }
                    DraftSaveResult.Denied -> { clearPrivilegedDraft(); AdminAccess.returnToPublicHome(this) }
                    DraftSaveResult.Retry -> { submissionState = DraftSubmissionState.IDLE; showAccessError(AdminAccess.connectionMessage(this)) }
                    is DraftSaveResult.Ambiguous -> { submissionState = DraftSubmissionState.AMBIGUOUS; showSaveMessage(ambiguousMessage(result.failure), true) }
                    is DraftSaveResult.Rejected -> { submissionState = DraftSubmissionState.REJECTED; showSaveMessage(AdminDraftFailurePolicy.message(result.failure.httpStatus, result.failure.serverCode, result.failure.reason), false) }
                    DraftSaveResult.NotFound -> {
                        submissionState = if (reconcile) DraftSubmissionState.SAFE_TO_RETRY else DraftSubmissionState.AMBIGUOUS
                        showSaveMessage(if (reconcile) "Draft dengan UUID ini tidak ditemukan. Kamu dapat mencoba lagi; aplikasi akan memeriksa UUID yang sama sebelum insert." else "Insert mendapat respons sukses, tetapi readback belum menemukan draft. Periksa kembali statusnya.", !reconcile)
                    }
                    DraftSaveResult.Conflict -> { submissionState = DraftSubmissionState.FAILED; showSaveMessage("ID draft ditemukan dengan data berbeda. Simpan dihentikan untuk mencegah duplikasi.", false) }
                }
                renderStep()
            }
        }
    }

    private fun saveEdit() {
        val original = editOriginal ?: return
        if (editState == AdminDestinationEditState.SAVED) { startMediaPersistence(original, isEdit = true); return }
        val baselineUpdatedAt = editOriginalUpdatedAt ?: return
        val refs = references ?: return
        if (!authorized || requestInFlight || editState in setOf(
                AdminDestinationEditState.AMBIGUOUS, AdminDestinationEditState.CONFLICT,
                AdminDestinationEditState.SAVING, AdminDestinationEditState.RECONCILING
            )) return
        (0..3).firstNotNullOfOrNull { validationFor(it, refs) }?.let { return }
        val payload = AdminDestinationDraftPolicy.updatePayload(readForm(), refs) ?: return
        if (!AdminDestinationEditPolicy.isChanged(original, payload)) {
            editState = AdminDestinationEditState.SAVED
            if (!photoSelection.hasPendingChanges) openEditedDetail(original.id, original.name, refreshPublic = false)
            else startMediaPersistence(original, isEdit = true)
            return
        }
        if (editState !in setOf(AdminDestinationEditState.IDLE, AdminDestinationEditState.REJECTED, AdminDestinationEditState.SAFE_TO_RETRY)) return
        pendingUpdatePayload = payload
        requestInFlight = true
        editState = AdminDestinationEditState.SAVING
        setEditSavingUi(true, reconciling = false)
        executor.execute {
            val result = runCatching {
                runBlocking {
                    when (val access = AdminAccess.verifyCurrentAdmin()) {
                        is AdminAccessVerification.Verified -> if (access.identity.id != identityId) EditSaveResult.Denied
                            else EditSaveResult.Outcome(repository.updateDestination(original, baselineUpdatedAt, payload))
                        AdminAccessVerification.TemporarilyUnavailable -> EditSaveResult.AuthorizationRetry
                        AdminAccessVerification.Denied -> EditSaveResult.Denied
                    }
                }
            }.getOrElse { EditSaveResult.Outcome(AdminDestinationUpdateResult.Ambiguous()) }
            runOnUiThread {
                requestInFlight = false
                if (isFinishing || isDestroyed) return@runOnUiThread
                when (result) {
                    EditSaveResult.Denied -> { clearPrivilegedDraft(); AdminAccess.returnToPublicHome(this) }
                    EditSaveResult.AuthorizationRetry -> {
                        editState = AdminDestinationEditPolicy.afterTransientAuthorizationFailure(AdminDestinationEditPolicy.Operation.SAVE)
                        setEditSavingUi(false, reconciling = false)
                        showAccessError(AdminAccess.connectionMessage(this))
                    }
                    is EditSaveResult.Outcome -> handleEditOutcome(result.value, original)
                }
            }
        }
    }

    private fun selectedMediaSlots(): List<AdminMediaSlot> = buildList {
        photoSelection.main?.let { add(AdminMediaSlot("MAIN", 0, it)) }
        photoSelection.gallery.forEachIndexed { index, photo -> photo?.let { add(AdminMediaSlot("GALLERY", index + 1, it)) } }
    }

    private fun finishCreatedDraft(row: RemoteDestinationDto) {
        cleanupPhotoSelectionPreservingRecovery()
        photoSelection = WizardPhotoSelection()
        startActivity(Intent(this, AdminDestinationsActivity::class.java)
            .putExtra(AdminDestinationsActivity.EXTRA_REFRESH_LIST, true)
            .putExtra(AdminDestinationsActivity.EXTRA_RESET_FILTERS, true)
            .putExtra(AdminDestinationsActivity.EXTRA_STATUS, AdminDestinationPolicy.Status.DRAFT.wire)
            .putExtra(AdminDestinationsActivity.EXTRA_CREATED_NAME, row.name)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        finish()
    }

    /** Destination INSERT/UPDATE has already been authoritatively confirmed before this method runs. */
    private fun startMediaPersistence(row: RemoteDestinationDto, isEdit: Boolean) {
        val slots = selectedMediaSlots()
        val removalRows = persistedImages.filter { photoSelection.isRemoved(it.imageKind, it.slot) }
        if (slots.isEmpty() && removalRows.isEmpty()) {
            if (isEdit) openEditedDetail(row.id, row.name, refreshPublic = row.publicationStatus == "PUBLISHED") else finishCreatedDraft(row)
            return
        }
        if (!authorized || requestInFlight) return
        val owner = identityId ?: return
        val recovery = AdminMediaRecoveryJournal(applicationContext)
        val unresolved = recovery.pending(owner, row.id)
        requestInFlight = true
        findViewById<View>(R.id.draftSaveProgress).visibility = View.VISIBLE
        findViewById<TextView>(R.id.tvDraftSaveProgress).apply { text = "Mengunggah dan memverifikasi foto…"; visibility = View.VISIBLE }
        findViewById<View>(R.id.btnDraftSave).isEnabled = false
        findViewById<View>(R.id.btnDraftPreviewBack).isEnabled = false
        executor.execute {
            var result = runCatching {
                runBlocking {
                    val current = AdminAccess.verifyCurrentAdmin()
                    if (current !is AdminAccessVerification.Verified || current.identity.id != owner) AdminMediaWriteResult.Denied
                    else {
                        val verify = suspend {
                            verifyMediaAuthorization(owner, row)
                        }
                        var recovered = emptyList<DestinationImageMetadata>()
                        if (unresolved.isNotEmpty()) {
                            when (val recoveryResult = mediaRepository.reconcilePending(owner, row.id, unresolved, totalCount = slots.size, onProgress = ::reportPhotoProgress, verifyAdmin = verify)) {
                                is AdminMediaWriteResult.Confirmed -> recovered = recoveryResult.metadata
                                is AdminMediaWriteResult.Partial -> return@runBlocking recoveryResult
                                is AdminMediaWriteResult.Conflict -> return@runBlocking recoveryResult
                                is AdminMediaWriteResult.Rejected -> return@runBlocking recoveryResult
                                AdminMediaWriteResult.Denied -> return@runBlocking AdminMediaWriteResult.Denied
                            }
                        }
                        val removalsAlreadyCommitted = removalRows.filter { old -> recovered.any { done -> done.id == old.id && done.storageObjectPath == old.storageObjectPath } }
                        for (metadata in removalRows - removalsAlreadyCommitted.toSet()) {
                            when (val removed = mediaRepository.removePersisted(owner, row.id, metadata, verify)) {
                                is AdminMediaWriteResult.Confirmed -> recovered = recovered + metadata
                                is AdminMediaWriteResult.Partial -> return@runBlocking removed.copy(completed = recovered + removed.completed)
                                is AdminMediaWriteResult.Conflict -> return@runBlocking removed.copy(completed = recovered + removed.completed)
                                is AdminMediaWriteResult.Rejected -> return@runBlocking removed.copy(completed = recovered + removed.completed)
                                AdminMediaWriteResult.Denied -> return@runBlocking AdminMediaWriteResult.Denied
                            }
                        }
                        val alreadyLinked = recovered.filterNot { done -> removalRows.any { it.id == done.id } }
                        val remaining = slots.filterNot { slot -> alreadyLinked.any { it.imageKind == slot.kind && it.slot == slot.slot } }
                        val existing = mediaRepository.fetchMetadata(row.id)
                        if (remaining.isEmpty()) AdminMediaWriteResult.Confirmed(recovered)
                        else if (existing == null) AdminMediaWriteResult.Partial(recovered, "readback", true)
                        else when (val upload = mediaRepository.uploadPending(owner, row.id, row.slug, remaining, existing, verify,
                            initialCompleted = recovered.size, totalCount = slots.size + removalRows.size, onProgress = ::reportPhotoProgress)) {
                            is AdminMediaWriteResult.Confirmed -> AdminMediaWriteResult.Confirmed(recovered + upload.metadata)
                            is AdminMediaWriteResult.Partial -> upload.copy(completed = recovered + upload.completed)
                            is AdminMediaWriteResult.Conflict -> upload.copy(completed = recovered + upload.completed)
                            is AdminMediaWriteResult.Rejected -> upload.copy(completed = recovered + upload.completed)
                            AdminMediaWriteResult.Denied -> AdminMediaWriteResult.Denied
                        }
                    }
                }
            }.getOrElse { AdminMediaWriteResult.Partial(emptyList(), "request", true) }
            if (result is AdminMediaWriteResult.Confirmed || result is AdminMediaWriteResult.Partial && result.completed.isNotEmpty()) {
                PublicDestinationPhotoUi.invalidateDestination(row.id)
                runCatching { runBlocking { mediaRepository.invokeCleanupWorker(5) } }
                val pendingCleanup = runCatching { runBlocking { mediaRepository.cleanupJobs(row.id)?.any { it.state != "COMPLETE" } } }.getOrNull() == true
                if (result is AdminMediaWriteResult.Confirmed) result = result.copy(cleanupPending = pendingCleanup)
            }
            runOnUiThread {
                requestInFlight = false
                if (isFinishing || isDestroyed) return@runOnUiThread
                findViewById<View>(R.id.draftSaveProgress).visibility = View.GONE
                findViewById<View>(R.id.btnDraftPreviewBack).isEnabled = true
                when (result) {
                    is AdminMediaWriteResult.Confirmed -> {
                        result.metadata.forEach { metadata -> removeUploadedSelection(metadata.imageKind, metadata.slot) }
                        photoSelection = photoSelection.copy(removals = emptySet())
                        if (isEdit) openEditedDetail(row.id, row.name, refreshPublic = row.publicationStatus == "PUBLISHED", cleanupPending = result.cleanupPending) else finishCreatedDraft(row)
                    }
                    is AdminMediaWriteResult.Conflict -> {
                        findViewById<TextView>(R.id.tvDraftSaveProgress).visibility = View.GONE
                        showSaveMessage("Slot ${result.slot} sudah dipakai oleh foto tersimpan. Foto tersebut dipertahankan; pilih slot kosong untuk menambahkan foto.", false)
                        findViewById<View>(R.id.btnDraftSave).isEnabled = true
                    }
                    is AdminMediaWriteResult.Partial -> {
                        result.completed.filter { done -> persistedImages.none { old -> old.id == done.id && old.storageObjectPath == done.storageObjectPath } }
                            .forEach { metadata -> removeUploadedSelection(metadata.imageKind, metadata.slot) }
                        photoSelection = photoSelection.copy(removals = photoSelection.removals - removalRows.filter { removed -> result.completed.any { it.id == removed.id } }.map { "${it.imageKind}:${it.slot}" }.toSet())
                        findViewById<TextView>(R.id.tvDraftSaveProgress).visibility = View.GONE
                        if (result.failedSlot == "authorization") {
                            showAccessError(AdminAccess.connectionMessage(this))
                            renderStep()
                            return@runOnUiThread
                        }
                        val count = result.completed.size
                        showSaveMessage("Destinasi tersimpan${if (isEdit) "" else " sebagai Draft"}. Foto terkonfirmasi: $count/${slots.size}. Slot ${result.failedSlot} ${if (result.ambiguous) "belum dapat dipastikan; jangan unggah ulang sebelum pemeriksaan" else "gagal disimpan; periksa status sebelum melanjutkan"}.", true)
                        findViewById<View>(R.id.btnDraftSave).isEnabled = !result.ambiguous
                        if (isEdit) editState = AdminDestinationEditState.SAVED else submissionState = DraftSubmissionState.SAVED
                    }
                    is AdminMediaWriteResult.Rejected -> {
                        result.completed.forEach { metadata -> removeUploadedSelection(metadata.imageKind, metadata.slot) }
                        findViewById<TextView>(R.id.tvDraftSaveProgress).visibility = View.GONE
                        showSaveMessage("Upload foto ditolak (HTTP ${result.status}, kode ${result.code}). Tidak ada object yang tertinggal pada path percobaan ini. Perbaiki pilihan foto lalu simpan lagi.", false)
                        findViewById<View>(R.id.btnDraftSave).isEnabled = true
                        if (isEdit) editState = AdminDestinationEditState.SAVED else submissionState = DraftSubmissionState.SAVED
                    }
                    AdminMediaWriteResult.Denied -> {
                        findViewById<TextView>(R.id.tvDraftSaveProgress).visibility = View.GONE
                        showSaveMessage("Akses Admin atau data foto tidak dapat diverifikasi. Foto dan data tersimpan tetap dipertahankan.", true)
                        findViewById<View>(R.id.btnDraftSave).isEnabled = false
                    }
                }
                renderStep()
            }
        }
    }

    private fun removeUploadedSelection(kind: String, slot: Int) {
        val photo = if (kind == "MAIN" && slot == 0) photoSelection.main else photoSelection.gallery.getOrNull(slot - 1)
        photo?.file?.delete()
        photoSelection = if (kind == "MAIN" && slot == 0) photoSelection.replaceMain(null) else if (slot in 1..3) photoSelection.replaceGallery(slot - 1, null) else photoSelection
    }

    private fun reportPhotoProgress(completed: Int, total: Int) {
        runOnUiThread {
            if (isFinishing || isDestroyed || !requestInFlight) return@runOnUiThread
            findViewById<TextView>(R.id.tvDraftSaveProgress).apply {
                text = "Foto terverifikasi $completed dari $total"
                visibility = View.VISIBLE
            }
        }
    }

    private suspend fun verifyMediaAuthorization(owner: String, expected: RemoteDestinationDto): Boolean {
        val access = AdminAccess.verifyCurrentAdmin()
        if (access !is AdminAccessVerification.Verified || access.identity.id != owner) return false
        return when (val latest = repository.fetchDestination(expected.id)) {
            is AdminDestinationLookup.Found -> latest.row.id == expected.id && latest.row.slug == expected.slug
            AdminDestinationLookup.Missing, AdminDestinationLookup.Unavailable -> false
        }
    }

    private fun reconcileEdit() {
        val original = editOriginal ?: return
        val updatedAt = editOriginalUpdatedAt ?: return
        val payload = pendingUpdatePayload ?: return
        if (!authorized || requestInFlight || editState != AdminDestinationEditState.AMBIGUOUS) return
        requestInFlight = true
        editState = AdminDestinationEditState.RECONCILING
        setEditSavingUi(true, reconciling = true)
        executor.execute {
            val result = runCatching {
                runBlocking {
                    when (val access = AdminAccess.verifyCurrentAdmin()) {
                        is AdminAccessVerification.Verified -> if (access.identity.id == identityId)
                            EditSaveResult.Outcome(repository.reconcileUpdate(original, updatedAt, payload)) else EditSaveResult.Denied
                        AdminAccessVerification.TemporarilyUnavailable -> EditSaveResult.AuthorizationRetry
                        AdminAccessVerification.Denied -> EditSaveResult.Denied
                    }
                }
            }.getOrElse { EditSaveResult.Outcome(AdminDestinationUpdateResult.Ambiguous()) }
            runOnUiThread {
                requestInFlight = false
                if (isFinishing || isDestroyed) return@runOnUiThread
                when (result) {
                    EditSaveResult.Denied -> { clearPrivilegedDraft(); AdminAccess.returnToPublicHome(this) }
                    EditSaveResult.AuthorizationRetry -> {
                        editState = AdminDestinationEditPolicy.afterTransientAuthorizationFailure(AdminDestinationEditPolicy.Operation.RECONCILE)
                        setEditSavingUi(false, reconciling = false)
                        showAccessError(AdminAccess.connectionMessage(this))
                    }
                    is EditSaveResult.Outcome -> handleEditOutcome(result.value, original)
                }
            }
        }
    }

    private fun handleEditOutcome(result: AdminDestinationUpdateResult, original: RemoteDestinationDto) {
        setEditSavingUi(false, reconciling = false)
        when (result) {
            is AdminDestinationUpdateResult.Confirmed -> {
                editState = AdminDestinationEditState.SAVED
                pendingUpdatePayload = null
                editOriginal = result.row
                editOriginalUpdatedAt = result.row.updatedAt
                if (selectedMediaSlots().isEmpty()) openEditedDetail(result.row.id, result.row.name, refreshPublic = result.row.publicationStatus == "PUBLISHED")
                else startMediaPersistence(result.row, isEdit = true)
            }
            AdminDestinationUpdateResult.NoChanges -> {
                editState = AdminDestinationEditState.SAVED
                if (selectedMediaSlots().isEmpty()) openEditedDetail(original.id, original.name, refreshPublic = false)
                else startMediaPersistence(original, isEdit = true)
            }
            AdminDestinationUpdateResult.SafeToRetry -> {
                editState = AdminDestinationEditState.SAFE_TO_RETRY
                showEditMessage("Belum ada perubahan yang tersimpan dan data masih pada versi awal. Ketuk Simpan Perubahan untuk mencoba lagi secara eksplisit.", showAction = false)
            }
            is AdminDestinationUpdateResult.Conflict -> {
                editState = AdminDestinationEditState.CONFLICT
                showEditMessage("Destinasi berubah sejak formulir dibuka. Perubahan kamu tetap tersimpan di formulir; muat ulang untuk meninjau data terbaru.", showAction = true)
            }
            AdminDestinationUpdateResult.Missing -> {
                editState = AdminDestinationEditState.CONFLICT
                showEditMessage("Destinasi tidak ditemukan atau sudah dihapus. Tidak ada perubahan yang dikirim.", showAction = true)
            }
            is AdminDestinationUpdateResult.Ambiguous -> {
                editState = AdminDestinationEditState.AMBIGUOUS
                showEditMessage("Status perubahan belum dapat dipastikan. Periksa destinasi yang sama sebelum mencoba lagi.", showAction = true)
            }
            is AdminDestinationUpdateResult.Rejected -> {
                editState = AdminDestinationEditState.REJECTED
                val code = AdminDraftFailurePolicy.safeServerCode(result.serverCode)
                showEditMessage(if (code == "42501") "Server menolak perubahan. Pastikan akses Admin masih berlaku." else
                    "Perubahan ditolak server${result.httpStatus?.let { " (HTTP $it${code?.let { c -> ", kode $c" } ?: ""})"} ?: ""}. Periksa isian lalu coba lagi.", showAction = false)
            }
        }
        renderStep()
    }

    private fun showEditMessage(message: String, showAction: Boolean) {
        findViewById<TextView>(R.id.tvDraftSaveMessage).apply { text = message; visibility = View.VISIBLE }
        findViewById<View>(R.id.btnDraftReconcile).visibility = if (showAction) View.VISIBLE else View.GONE
        (findViewById<View>(R.id.btnDraftReconcile) as? TextView)?.text = if (editState == AdminDestinationEditState.CONFLICT) "Muat ulang data terbaru" else "Periksa status perubahan"
    }

    private fun setEditSavingUi(active: Boolean, reconciling: Boolean) {
        findViewById<View>(R.id.draftSaveProgress).visibility = if (active) View.VISIBLE else View.GONE
        findViewById<TextView>(R.id.tvDraftSaveProgress).apply {
            text = if (reconciling) "Memeriksa perubahan..." else "Menyimpan perubahan..."
            visibility = if (active) View.VISIBLE else View.GONE
        }
        findViewById<View>(R.id.btnDraftSave).isEnabled = !active && editState in setOf(
            AdminDestinationEditState.IDLE, AdminDestinationEditState.REJECTED, AdminDestinationEditState.SAFE_TO_RETRY
        )
        findViewById<View>(R.id.btnDraftPreviewBack).isEnabled = !active
        findViewById<View>(R.id.btnDraftReconcile).isEnabled = !active
    }

    private fun confirmReloadLatest() {
        AlertDialog.Builder(this)
            .setTitle("Muat ulang data terbaru?")
            .setMessage("Isian yang belum disimpan akan diganti dengan versi terbaru dari server.")
            .setNegativeButton("Batal", null)
            .setPositiveButton("Muat ulang") { _, _ -> reloadLatestEdit() }
            .show()
    }

    private fun reloadLatestEdit() {
        val id = editDestinationId ?: return
        if (requestInFlight) return
        requestInFlight = true
        editState = AdminDestinationEditState.RECONCILING
        setEditSavingUi(true, reconciling = true)
        executor.execute {
            val result = runCatching {
                runBlocking {
                    when (val access = AdminAccess.verifyCurrentAdmin()) {
                        is AdminAccessVerification.Verified -> if (access.identity.id == identityId)
                            EditReloadResult.Lookup(repository.fetchDestination(id)) else EditReloadResult.Denied
                        AdminAccessVerification.TemporarilyUnavailable -> EditReloadResult.Retry
                        AdminAccessVerification.Denied -> EditReloadResult.Denied
                    }
                }
            }.getOrElse { EditReloadResult.Retry }
            runOnUiThread {
                requestInFlight = false
                if (isFinishing || isDestroyed) return@runOnUiThread
                setEditSavingUi(false, reconciling = false)
                when (result) {
                    EditReloadResult.Denied -> { clearPrivilegedDraft(); AdminAccess.returnToPublicHome(this) }
                    EditReloadResult.Retry -> {
                        editState = AdminDestinationEditPolicy.afterTransientAuthorizationFailure(AdminDestinationEditPolicy.Operation.RELOAD)
                        showAccessError(AdminAccess.connectionMessage(this))
                    }
                    is EditReloadResult.Lookup -> when (val lookup = result.value) {
                    is AdminDestinationLookup.Found -> references?.let { populateEditForm(lookup.row, it); previewMode = false; renderStep() }
                    AdminDestinationLookup.Missing -> {
                        editState = AdminDestinationEditState.CONFLICT
                        showEditMessage("Destinasi tidak ditemukan atau sudah dihapus. Kembali ke daftar lalu muat ulang.", showAction = false)
                        renderStep()
                    }
                    AdminDestinationLookup.Unavailable -> {
                        editState = AdminDestinationEditState.CONFLICT
                        showEditMessage("Data terbaru belum dapat dimuat. Perubahan formulir tetap dipertahankan.", showAction = true)
                        renderStep()
                    }
                    }
                }
            }
        }
    }

    private fun openEditedDetail(id: String, name: String, refreshPublic: Boolean, cleanupPending: Boolean = false) {
        if (refreshPublic) DestinationRepository.enqueueRefresh(applicationContext, force = true)
        startActivity(Intent(this, AdminDestinationDetailActivity::class.java)
            .putExtra(AdminDestinationDetailActivity.EXTRA_ID, id)
            .putExtra(AdminDestinationDetailActivity.EXTRA_EDITED_NAME, name)
            .putExtra(AdminDestinationDetailActivity.EXTRA_CLEANUP_PENDING, cleanupPending)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        finish()
    }

    private fun setSavingUi(active: Boolean, reconciling: Boolean) {
        findViewById<View>(R.id.draftSaveProgress).visibility = if (active) View.VISIBLE else View.GONE
        findViewById<TextView>(R.id.tvDraftSaveProgress).text = if (reconciling) "Memeriksa status draft…" else "Menyimpan draft…"
        findViewById<View>(R.id.btnDraftSave).isEnabled = !active
        findViewById<View>(R.id.btnDraftReconcile).isEnabled = !active
        findViewById<View>(R.id.btnDraftPreviewBack).isEnabled = !active && DraftSubmissionPolicy.mayEdit(submissionState)
    }

    private fun showSaveMessage(message: String, canReconcile: Boolean) {
        findViewById<TextView>(R.id.tvDraftSaveMessage).apply { text = message; visibility = View.VISIBLE }
        findViewById<View>(R.id.btnDraftReconcile).visibility = if (canReconcile) View.VISIBLE else View.GONE
    }

    private fun ambiguousMessage(failure: AdminDestinationCreateResult.Ambiguous): String = buildString {
        append("Status penyimpanan belum dapat dipastikan")
        failure.httpStatus?.let { append(" (HTTP "); append(it); failure.serverCode?.let { code -> append(", kode "); append(code) }; append(")") }
        append(". Periksa UUID yang sama sebelum mengirim ulang.")
    }

    private fun logSafeDraftResult(id: String, result: DraftSaveResult) {
        if (!BuildConfig.DEBUG) return
        val (outcome, status, code, stage) = when (result) {
            is DraftSaveResult.Confirmed -> listOf("confirmed", "none", "none", "readback")
            is DraftSaveResult.Ambiguous -> listOf("ambiguous", result.failure.httpStatus?.toString() ?: "none", result.failure.serverCode ?: "none", result.failure.stage)
            is DraftSaveResult.Rejected -> listOf("rejected", result.failure.httpStatus?.toString() ?: "none", result.failure.serverCode ?: "none", "insert")
            DraftSaveResult.NotFound -> listOf("not_found", "none", "none", "reconcile")
            DraftSaveResult.Conflict -> listOf("conflict", "none", "none", "reconcile")
            DraftSaveResult.Retry -> listOf("access_unavailable", "none", "none", "authorization")
            DraftSaveResult.Denied -> listOf("access_denied", "none", "none", "authorization")
        }
        Log.i("BandooraDraft", "draftId=$id outcome=$outcome httpStatus=$status serverCode=$code stage=$stage")
    }

    private fun openConfirmedDraft(name: String) {
        startActivity(Intent(this, AdminDestinationsActivity::class.java)
            .putExtra(AdminDestinationsActivity.EXTRA_RESET_FILTERS, true)
            .putExtra(AdminDestinationsActivity.EXTRA_STATUS, AdminDestinationPolicy.Status.DRAFT.wire)
            .putExtra(AdminDestinationsActivity.EXTRA_CREATED_NAME, name)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        finish()
    }

    private fun applyRetained(state: AdminDraftActivitySnapshot) {
        identityId = state.identityId
        photoSelection = state.photos
        currentStep = state.step.coerceIn(0, 3)
        pendingPayload = state.payload
        submissionState = state.submissionState
        previewMode = state.previewMode
        val f = state.form
        restoredRegionCode = f.regionCode
        restoredCategoryCode = f.categoryCode
        findViewById<EditText>(R.id.etDraftName).setText(f.name)
        findViewById<EditText>(R.id.etDraftShortDescription).setText(f.shortDescription)
        findViewById<EditText>(R.id.etDraftFullDescription).setText(f.fullDescription)
        findViewById<EditText>(R.id.etDraftAddress).setText(f.address)
        findViewById<EditText>(R.id.etDraftLatitude).setText(f.latitude)
        findViewById<EditText>(R.id.etDraftLongitude).setText(f.longitude)
        findViewById<EditText>(R.id.etDraftPriceInformation).setText(f.priceInformation)
        findViewById<EditText>(R.id.etDraftOperatingHours).setText(f.operatingHours)
        facilityChecks.forEach { (name, check) -> check.isChecked = name in f.facilities }
        priceType.setSelection(when (f.priceType) { "FREE" -> 1; "PAID" -> 2; else -> 0 })
        operationalStatus.setSelection(when (f.operationalStatus) { "OPEN" -> 1; "TEMPORARILY_CLOSED" -> 2; "UNKNOWN" -> 3; else -> 0 })
    }

    private fun populateEditForm(row: RemoteDestinationDto, refs: AdminDestinationReferences) {
        editOriginal = row
        editOriginalUpdatedAt = row.updatedAt
        val form = AdminDestinationDraftPolicy.fromRow(row)
        editOriginalPayload = AdminDestinationDraftPolicy.updatePayload(form, refs)
        pendingUpdatePayload = null
        editState = AdminDestinationEditState.IDLE
        populateFormFields(form, refs)
    }

    private fun applyEditRetained(state: AdminDestinationEditSnapshot) {
        identityId = state.identityId
        photoSelection = state.photos
        editOriginal = state.original
        editOriginalUpdatedAt = state.originalUpdatedAt
        editOriginalPayload = references?.let { AdminDestinationDraftPolicy.updatePayload(AdminDestinationDraftPolicy.fromRow(state.original), it) }
        pendingUpdatePayload = state.pendingPayload
        editState = state.state
        currentStep = state.step.coerceIn(0, 3)
        previewMode = state.previewMode
        restoredRegionCode = state.form.regionCode
        restoredCategoryCode = state.form.categoryCode
        if (references != null) populateFormFields(state.form, references!!)
        if (state.previewMode && references != null) renderPreview(state.form, references!!)
    }

    private fun populateFormFields(form: AdminDestinationDraft, refs: AdminDestinationReferences) {
        restoredRegionCode = form.regionCode
        restoredCategoryCode = form.categoryCode
        selectReference(regions, refs.regions.map { it.code }, form.regionCode)
        selectReference(categories, refs.categories.map { it.code }, form.categoryCode)
        findViewById<EditText>(R.id.etDraftName).setText(form.name)
        findViewById<EditText>(R.id.etDraftShortDescription).setText(form.shortDescription)
        findViewById<EditText>(R.id.etDraftFullDescription).setText(form.fullDescription)
        findViewById<EditText>(R.id.etDraftAddress).setText(form.address)
        findViewById<EditText>(R.id.etDraftLatitude).setText(form.latitude)
        findViewById<EditText>(R.id.etDraftLongitude).setText(form.longitude)
        findViewById<EditText>(R.id.etDraftPriceInformation).setText(form.priceInformation)
        findViewById<EditText>(R.id.etDraftOperatingHours).setText(form.operatingHours)
        facilityChecks.forEach { (name, check) -> check.isChecked = name in form.facilities }
        priceType.setSelection(when (form.priceType) { "FREE" -> 1; "PAID" -> 2; else -> 0 })
        operationalStatus.setSelection(when (form.operationalStatus) { "OPEN" -> 1; "TEMPORARILY_CLOSED" -> 2; "UNKNOWN" -> 3; else -> 0 })
    }

    private fun readForm(): AdminDestinationDraft {
        val ref = references
        return AdminDestinationDraft(
            name = input(R.id.etDraftName), shortDescription = input(R.id.etDraftShortDescription),
            fullDescription = input(R.id.etDraftFullDescription),
            regionCode = ref?.regions?.getOrNull(regions.selectedItemPosition - 1)?.code,
            categoryCode = ref?.categories?.getOrNull(categories.selectedItemPosition - 1)?.code,
            address = input(R.id.etDraftAddress), latitude = input(R.id.etDraftLatitude), longitude = input(R.id.etDraftLongitude),
            priceType = when (priceType.selectedItemPosition) { 1 -> "FREE"; 2 -> "PAID"; else -> null },
            priceInformation = input(R.id.etDraftPriceInformation), facilities = facilityChecks.filterValues { it.isChecked }.keys,
            operatingHours = input(R.id.etDraftOperatingHours),
            operationalStatus = when (operationalStatus.selectedItemPosition) { 1 -> "OPEN"; 2 -> "TEMPORARILY_CLOSED"; 3 -> "UNKNOWN"; else -> null }
        )
    }

    private fun captureSelections() = Unit
    private fun input(id: Int) = findViewById<EditText>(id).text?.toString().orEmpty()
    private fun setSpinner(spinner: Spinner, values: List<String>) { spinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, values) }
    private fun hideKeyboard() { (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(findViewById<View>(R.id.adminDraftScroll).windowToken, 0) }
    private fun isModified(): Boolean = if (editDestinationId != null) {
        val original = editOriginal
        val refs = references
        original != null && refs != null && AdminDestinationDraftPolicy.updatePayload(readForm(), refs)?.let {
            AdminDestinationEditPolicy.isChanged(original, it)
        } == true || photoSelection.hasPendingChanges
    } else pendingPayload != null || readForm() != AdminDestinationDraft() || photoSelection.hasPendingChanges

    private fun clearPrivilegedDraft(clearRecovery: Boolean = true) {
        val previousIdentity = identityId
        pendingPhotoTarget = null
        deferredPhotoPreparation = null
        photoPickerOwnerId = null
        photoPickerNeedsVerification = false
        cleanupPhotoSelectionPreservingRecovery()
        photoSelection = WizardPhotoSelection()
        photoPreparing = false
        if (clearRecovery) AdminDraftRecoveryStore.clear(previousIdentity)
        val empty = AdminDraftFormLifecycle.discarded()
        identityId = null; pendingPayload = null; submissionState = DraftSubmissionState.IDLE; authorized = false; references = null
        editOriginal = null; editOriginalUpdatedAt = null; editOriginalPayload = null; pendingUpdatePayload = null
        editState = AdminDestinationEditState.IDLE
        persistedImages = emptyList(); persistedImagesLoaded = false; confirmedDraftRow = null
        findViewById<EditText>(R.id.etDraftName).setText(empty.name)
        findViewById<EditText>(R.id.etDraftShortDescription).setText(empty.shortDescription)
        findViewById<EditText>(R.id.etDraftFullDescription).setText(empty.fullDescription)
        findViewById<EditText>(R.id.etDraftAddress).setText(empty.address)
        findViewById<EditText>(R.id.etDraftLatitude).setText(empty.latitude)
        findViewById<EditText>(R.id.etDraftLongitude).setText(empty.longitude)
        findViewById<EditText>(R.id.etDraftPriceInformation).setText(empty.priceInformation)
        findViewById<EditText>(R.id.etDraftOperatingHours).setText(empty.operatingHours)
        facilityChecks.forEach { (name, check) -> check.isChecked = name in empty.facilities }
        priceType.setSelection(0); operationalStatus.setSelection(0); regions.setSelection(0); categories.setSelection(0)
        findViewById<View>(R.id.tvDraftSaveMessage).visibility = View.GONE
        currentStep = 0; previewMode = false
        renderLocalPhotoControls()
    }

    private fun cleanupPhotoSelectionPreservingRecovery() {
        val owner = identityId ?: return WizardPhotoPolicy.cleanup(photoSelection)
        val protected = AdminMediaRecoveryJournal(applicationContext).pendingForOwner(owner).map { it.localFilePath }.toSet()
        (listOfNotNull(photoSelection.main) + photoSelection.gallery.filterNotNull())
            .filterNot { it.filePath in protected }.map { it.file }.distinct().forEach { it.delete() }
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    private sealed interface DraftAccessResult {
        data class Verified(val identity: VerifiedIdentity, val references: AdminDestinationReferences?,
                            val pending: AdminDraftRecoveryStore.Pending?, val pendingResult: AdminDestinationCreateResult?,
                            val editLookup: AdminDestinationLookup?, val editMedia: List<DestinationImageMetadata>?) : DraftAccessResult
        data object Retry : DraftAccessResult
        data object Denied : DraftAccessResult
    }
    private sealed interface DraftSaveResult {
        data class Confirmed(val row: RemoteDestinationDto) : DraftSaveResult
        data class Ambiguous(val failure: AdminDestinationCreateResult.Ambiguous) : DraftSaveResult
        data class Rejected(val failure: AdminDestinationCreateResult.Rejected) : DraftSaveResult
        data object NotFound : DraftSaveResult
        data object Conflict : DraftSaveResult
        data object Retry : DraftSaveResult
        data object Denied : DraftSaveResult
    }
    private sealed interface EditSaveResult {
        data class Outcome(val value: AdminDestinationUpdateResult) : EditSaveResult
        data object AuthorizationRetry : EditSaveResult
        data object Denied : EditSaveResult
    }
    private sealed interface EditReloadResult {
        data class Lookup(val value: AdminDestinationLookup) : EditReloadResult
        data object Retry : EditReloadResult
        data object Denied : EditReloadResult
    }

    companion object { const val EXTRA_DESTINATION_ID = "admin_edit_destination_id" }
}
