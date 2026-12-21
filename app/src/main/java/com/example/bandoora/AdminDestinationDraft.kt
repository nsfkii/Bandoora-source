package com.example.bandoora

import java.text.Normalizer
import java.util.Locale
import java.util.UUID
import java.math.BigDecimal
import java.math.RoundingMode

data class AdminDestinationDraft(
    val name: String = "",
    val shortDescription: String = "",
    val fullDescription: String = "",
    val regionCode: String? = null,
    val categoryCode: String? = null,
    val address: String = "",
    val latitude: String = "",
    val longitude: String = "",
    val priceType: String? = null,
    val priceInformation: String = "",
    val facilities: Set<String> = emptySet(),
    val operatingHours: String = "",
    val operationalStatus: String? = null
)

object AdminDestinationDraftPolicy {
    val facilityOptions = listOf("Parkir", "Toilet", "Musala", "Tempat Makan", "Spot Foto")

    data class Validation(val field: String, val message: String)

    fun validateStep(step: Int, form: AdminDestinationDraft, references: AdminDestinationReferences): Validation? = when (step) {
        0 -> when {
            form.name.trim().isEmpty() -> Validation("name", "Nama wisata wajib diisi.")
            form.shortDescription.trim().isEmpty() -> Validation("shortDescription", "Deskripsi singkat wajib diisi.")
            form.fullDescription.trim().isEmpty() -> Validation("fullDescription", "Deskripsi lengkap wajib diisi.")
            else -> null
        }
        1 -> when {
            references.regions.none { it.code == form.regionCode } -> Validation("region", "Pilih salah satu wilayah.")
            references.categories.none { it.code == form.categoryCode } -> Validation("category", "Pilih salah satu kategori.")
            form.address.trim().isEmpty() -> Validation("address", "Alamat lengkap wajib diisi.")
            form.latitude.isBlank() != form.longitude.isBlank() -> Validation("coordinates", "Isi latitude dan longitude bersama-sama, atau kosongkan keduanya.")
            form.latitude.isNotBlank() && parseCoordinate(form.latitude, form.longitude) == null ->
                Validation("coordinates", "Koordinat harus berupa angka yang valid dalam rentang geografis.")
            else -> null
        }
        2 -> null
        3 -> when {
            form.priceType !in setOf("FREE", "PAID") -> Validation("priceType", "Pilih gratis atau berbayar.")
            form.priceType == "PAID" && form.priceInformation.trim().isEmpty() -> Validation("priceInformation", "Informasi harga wajib diisi untuk wisata berbayar.")
            form.operationalStatus !in setOf("OPEN", "TEMPORARILY_CLOSED", "UNKNOWN") -> Validation("operationalStatus", "Pilih status operasional.")
            else -> null
        }
        else -> Validation("form", "Langkah formulir tidak valid.")
    }

    fun payload(form: AdminDestinationDraft, references: AdminDestinationReferences, id: UUID): AdminDestinationInsertPayload? {
        if ((0..3).any { validateStep(it, form, references) != null }) return null
        val name = form.name.trim()
        val slugBase = Normalizer.normalize(name.lowercase(Locale.ROOT), Normalizer.Form.NFD)
            .replace(Regex("\\p{Mn}+"), "")
            .replace(Regex("[^a-z0-9]+"), "-")
            .trim('-')
            .ifBlank { "wisata" }
        val coordinates = if (form.latitude.isBlank()) null else parseCoordinate(form.latitude, form.longitude) ?: return null
        val validFacilities = form.facilities.intersect(facilityOptions.toSet()).toList()
        return AdminDestinationInsertPayload(
            submissionId = id.toString(), name = name, slug = "$slugBase-${id.toString().replace("-", "")}",
            shortDescription = form.shortDescription.trim(), fullDescription = form.fullDescription.trim(),
            regionCode = form.regionCode!!, categoryCode = form.categoryCode!!,
            address = form.address.trim(), priceType = form.priceType!!,
            priceInformation = form.priceInformation.trim().ifEmpty { null }, facilities = validFacilities,
            operatingHours = form.operatingHours.trim().ifEmpty { null }, operationalStatus = form.operationalStatus!!,
            publicationStatus = "DRAFT", latitude = coordinates?.first, longitude = coordinates?.second
        )
    }

    fun updatePayload(form: AdminDestinationDraft, references: AdminDestinationReferences): AdminDestinationUpdatePayload? {
        if ((0..3).any { validateStep(it, form, references) != null }) return null
        val coordinates = if (form.latitude.isBlank()) null else parseCoordinate(form.latitude, form.longitude) ?: return null
        return AdminDestinationUpdatePayload(
            name = form.name.trim(),
            shortDescription = form.shortDescription.trim(),
            fullDescription = form.fullDescription.trim(),
            regionCode = form.regionCode!!,
            categoryCode = form.categoryCode!!,
            address = form.address.trim(),
            priceType = form.priceType!!,
            priceInformation = form.priceInformation.trim().ifEmpty { null },
            facilities = form.facilities.intersect(facilityOptions.toSet()).toList(),
            operatingHours = form.operatingHours.trim().ifEmpty { null },
            operationalStatus = form.operationalStatus!!,
            latitude = coordinates?.first,
            longitude = coordinates?.second
        )
    }

    fun fromRow(row: RemoteDestinationDto): AdminDestinationDraft = AdminDestinationDraft(
        name = row.name,
        shortDescription = row.shortDescription.orEmpty(),
        fullDescription = row.fullDescription.orEmpty(),
        regionCode = row.regionCode,
        categoryCode = row.categoryCode,
        address = row.address.orEmpty(),
        latitude = row.latitude?.toString().orEmpty(),
        longitude = row.longitude?.toString().orEmpty(),
        priceType = row.priceType,
        priceInformation = row.priceInformation.orEmpty(),
        facilities = row.facilities.toSet(),
        operatingHours = row.operatingHours.orEmpty(),
        operationalStatus = row.operationalStatus
    )

    fun parseCoordinate(latitude: String, longitude: String): Pair<Double, Double>? {
        val lat = latitude.trim().toDoubleOrNull() ?: return null
        val lon = longitude.trim().toDoubleOrNull() ?: return null
        if (!lat.isFinite() || !lon.isFinite() || lat !in -90.0..90.0 || lon !in -180.0..180.0) return null
        // destinations.latitude/longitude are numeric(10,7); normalize before both
        // insertion and reconciliation so Postgres scale does not look like a conflict.
        return lat.setScaleForCoordinate() to lon.setScaleForCoordinate()
    }

    private fun Double.setScaleForCoordinate(): Double =
        BigDecimal.valueOf(this).setScale(7, RoundingMode.HALF_UP).toDouble()
}

data class AdminDestinationEditSnapshot(
    val identityId: String,
    val original: RemoteDestinationDto,
    val originalUpdatedAt: String,
    val form: AdminDestinationDraft,
    val step: Int,
    val previewMode: Boolean,
    val pendingPayload: AdminDestinationUpdatePayload?,
    val state: AdminDestinationEditState,
    val photos: WizardPhotoSelection = WizardPhotoSelection()
)

enum class AdminDestinationEditState { IDLE, SAVING, RECONCILING, AMBIGUOUS, SAFE_TO_RETRY, REJECTED, CONFLICT, SAVED }

object AdminDestinationEditPolicy {
    enum class Reconciliation { CONFIRMED, SAFE_TO_RETRY, CONFLICT, MISSING }
    enum class Operation { SAVE, RECONCILE, RELOAD }

    fun afterTransientAuthorizationFailure(operation: Operation): AdminDestinationEditState = when (operation) {
        // Authorization failed before the PATCH request was sent.
        Operation.SAVE -> AdminDestinationEditState.IDLE
        // Preserve the unresolved write checkpoint until a later read succeeds.
        Operation.RECONCILE -> AdminDestinationEditState.AMBIGUOUS
        // Keep the conflict gate and require an explicit reload after reauthorization.
        Operation.RELOAD -> AdminDestinationEditState.CONFLICT
    }
    fun matches(row: RemoteDestinationDto, payload: AdminDestinationUpdatePayload): Boolean =
        row.name == payload.name && row.shortDescription == payload.shortDescription &&
            row.fullDescription == payload.fullDescription && row.regionCode == payload.regionCode &&
            row.categoryCode == payload.categoryCode && row.address == payload.address &&
            row.priceType == payload.priceType && row.priceInformation == payload.priceInformation &&
            row.facilities == payload.facilities && row.operatingHours == payload.operatingHours &&
            row.operationalStatus == payload.operationalStatus && sameCoordinate(row.latitude, payload.latitude) &&
            sameCoordinate(row.longitude, payload.longitude)

    fun sameEditable(a: RemoteDestinationDto, b: RemoteDestinationDto): Boolean =
        matches(a, AdminDestinationUpdatePayload(
            b.name, b.shortDescription, b.fullDescription, b.regionCode, b.categoryCode, b.address,
            b.priceType, b.priceInformation, b.facilities, b.operatingHours, b.operationalStatus,
            b.latitude, b.longitude
        ))

    fun protectedFieldsUnchanged(original: RemoteDestinationDto, latest: RemoteDestinationDto): Boolean =
        original.id == latest.id && original.slug == latest.slug && original.createdAt == latest.createdAt &&
            original.publicationStatus == latest.publicationStatus && original.featuredOrder == latest.featuredOrder

    fun isChanged(original: RemoteDestinationDto, payload: AdminDestinationUpdatePayload): Boolean =
        !matches(original, payload)

    fun reconcile(
        latest: RemoteDestinationDto?,
        original: RemoteDestinationDto,
        originalUpdatedAt: String,
        intended: AdminDestinationUpdatePayload
    ): Reconciliation {
        if (latest == null) return Reconciliation.MISSING
        if (!protectedFieldsUnchanged(original, latest)) return Reconciliation.CONFLICT
        if (matches(latest, intended)) return Reconciliation.CONFIRMED
        if (latest.updatedAt != originalUpdatedAt) return Reconciliation.CONFLICT
        return if (sameEditable(latest, original)) Reconciliation.SAFE_TO_RETRY else Reconciliation.CONFLICT
    }

    private fun sameCoordinate(actual: Double?, expected: Double?): Boolean {
        if (actual == null || expected == null) return actual == expected
        return BigDecimal.valueOf(actual).setScale(7, RoundingMode.HALF_UP)
            .compareTo(BigDecimal.valueOf(expected).setScale(7, RoundingMode.HALF_UP)) == 0
    }
}

enum class DraftSubmissionState { IDLE, SUBMITTING, RECONCILING, AMBIGUOUS, SAFE_TO_RETRY, REJECTED, SAVED, FAILED }

data class AdminDraftActivitySnapshot(
    val identityId: String?,
    val form: AdminDestinationDraft,
    val step: Int,
    val payload: AdminDestinationInsertPayload?,
    val submissionState: DraftSubmissionState,
    val previewMode: Boolean,
    val photos: WizardPhotoSelection = WizardPhotoSelection()
)

object AdminDraftFormLifecycle {
    fun discarded(): AdminDestinationDraft = AdminDestinationDraft()

    fun snapshot(
        identityId: String?,
        form: AdminDestinationDraft,
        step: Int,
        payload: AdminDestinationInsertPayload?,
        state: DraftSubmissionState,
        previewMode: Boolean,
        photos: WizardPhotoSelection = WizardPhotoSelection()
    ) = AdminDraftActivitySnapshot(
        identityId = identityId,
        form = form,
        step = step.coerceIn(0, 3),
        payload = payload,
        submissionState = if (state == DraftSubmissionState.SUBMITTING || state == DraftSubmissionState.RECONCILING)
            DraftSubmissionState.AMBIGUOUS else state,
        previewMode = previewMode,
        photos = photos
    )
}

object DraftSubmissionPolicy {
    fun maySubmit(state: DraftSubmissionState): Boolean = state in setOf(
        DraftSubmissionState.IDLE, DraftSubmissionState.REJECTED, DraftSubmissionState.SAFE_TO_RETRY
    )
    fun mayReconcile(state: DraftSubmissionState): Boolean = state == DraftSubmissionState.AMBIGUOUS
    fun mayEdit(state: DraftSubmissionState): Boolean = state !in setOf(DraftSubmissionState.SUBMITTING, DraftSubmissionState.RECONCILING, DraftSubmissionState.AMBIGUOUS)
}

object AdminDraftPayloadMatcher {
    fun matches(row: RemoteDestinationDto, payload: AdminDestinationInsertPayload): Boolean =
        row.slug == payload.slug && row.slug.endsWith("-${payload.submissionId.replace("-", "")}") &&
            row.name == payload.name &&
            row.shortDescription == payload.shortDescription && row.fullDescription == payload.fullDescription &&
            row.regionCode == payload.regionCode && row.categoryCode == payload.categoryCode && row.address == payload.address &&
            row.priceType == payload.priceType && row.priceInformation == payload.priceInformation &&
            row.facilities == payload.facilities && row.operatingHours == payload.operatingHours &&
            row.operationalStatus == payload.operationalStatus && row.publicationStatus == "DRAFT" &&
            sameCoordinate(row.latitude, payload.latitude) && sameCoordinate(row.longitude, payload.longitude) && row.featuredOrder == null

    private fun sameCoordinate(actual: Double?, expected: Double?): Boolean {
        if (actual == null || expected == null) return actual == expected
        return BigDecimal.valueOf(actual).setScale(7, RoundingMode.HALF_UP)
            .compareTo(BigDecimal.valueOf(expected).setScale(7, RoundingMode.HALF_UP)) == 0
    }
}

object AdminDraftFailurePolicy {
    fun isDefinitiveHttpRejection(status: Int): Boolean = status in 400..499 && status !in setOf(408, 429)

    fun safeServerCode(code: String?): String? = code?.uppercase(Locale.ROOT)
        ?.takeIf { it.matches(Regex("(?:PGRST[0-9]{3}|[0-9A-Z]{5})")) }

    fun message(status: Int?, code: String?, reason: RejectionReason): String = when (reason) {
        RejectionReason.INVALID_PAYLOAD -> "Data draft tidak valid. Periksa kembali isian formulir."
        RejectionReason.NOT_CONFIGURED -> "Layanan penyimpanan belum dikonfigurasi. Draft belum dikirim."
        RejectionReason.SERIALIZATION -> "Data draft tidak dapat disiapkan. Periksa isian lalu coba lagi."
        RejectionReason.SERVER_REJECTED -> when (safeServerCode(code)) {
            "42501" -> "Server menolak akses penyimpanan. Verifikasi kembali akses Admin."
            "23503" -> "Wilayah atau kategori tidak lagi tersedia. Muat ulang lalu pilih kembali."
            "23505" -> "Slug wisata sudah digunakan. Ubah nama wisata lalu coba lagi."
            "23514" -> "Sebagian data tidak sesuai aturan database. Periksa kembali isian."
            "PGRST301", "PGRST302", "PGRST303" -> "Sesi Admin perlu diverifikasi ulang sebelum menyimpan."
            else -> "Server menolak draft${status?.let { " (HTTP $it${safeServerCode(code)?.let { c -> ", kode $c" } ?: ""})" } ?: ""}. Periksa data lalu coba lagi."
        }
    }
}

/** Process-only checkpoint for a submission whose network outcome could not be established. */
object AdminDraftRecoveryStore {
    data class Pending(val identityId: String, val payload: AdminDestinationInsertPayload)
    @Volatile private var pending: Pending? = null

    @Synchronized fun retain(identityId: String?, payload: AdminDestinationInsertPayload?) {
        if (!identityId.isNullOrBlank() && payload != null) pending = Pending(identityId, payload)
    }

    @Synchronized fun get(identityId: String): Pending? = pending?.takeIf { it.identityId == identityId }

    @Synchronized fun clearUnless(identityId: String) {
        if (pending?.identityId != identityId) pending = null
    }

    @Synchronized fun clear(identityId: String? = null) {
        if (identityId == null || pending?.identityId == identityId) pending = null
    }
}
