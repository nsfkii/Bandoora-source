package com.example.bandoora

import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.postgrest.from
import io.github.jan.supabase.postgrest.query.Columns
import io.github.jan.supabase.postgrest.query.Order
import io.github.jan.supabase.postgrest.postgrest
import io.github.jan.supabase.postgrest.rpc
import io.github.jan.supabase.postgrest.exception.PostgrestRestException
import io.github.jan.supabase.exceptions.HttpRequestException
import io.github.jan.supabase.exceptions.SupabaseEncodingException
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.Transient
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.SerializationException
import java.io.IOException
import java.util.UUID

sealed interface AdminDestinationRead {
    data class Success(val rows: List<RemoteDestinationDto>) : AdminDestinationRead
    data object Unavailable : AdminDestinationRead
}
sealed interface AdminDestinationLookup {
    data class Found(val row: RemoteDestinationDto) : AdminDestinationLookup
    data object Missing : AdminDestinationLookup
    data object Unavailable : AdminDestinationLookup
}

data class AdminDestinationReferences(
    val regions: List<RemoteReferenceDto>,
    val categories: List<RemoteReferenceDto>
)

sealed interface AdminDestinationCreateResult {
    data class Confirmed(val row: RemoteDestinationDto) : AdminDestinationCreateResult
    data object NotFound : AdminDestinationCreateResult
    data class Ambiguous(val httpStatus: Int? = null, val serverCode: String? = null, val stage: String = "request") : AdminDestinationCreateResult
    data class Rejected(val httpStatus: Int? = null, val serverCode: String? = null, val reason: RejectionReason) : AdminDestinationCreateResult
    data object Conflict : AdminDestinationCreateResult
}

enum class RejectionReason { INVALID_PAYLOAD, NOT_CONFIGURED, SERIALIZATION, SERVER_REJECTED }

sealed interface AdminDestinationUpdateResult {
    data class Confirmed(val row: RemoteDestinationDto) : AdminDestinationUpdateResult
    data class Conflict(val latest: RemoteDestinationDto?) : AdminDestinationUpdateResult
    data object SafeToRetry : AdminDestinationUpdateResult
    data class Ambiguous(val httpStatus: Int? = null, val serverCode: String? = null) : AdminDestinationUpdateResult
    data class Rejected(val httpStatus: Int? = null, val serverCode: String? = null) : AdminDestinationUpdateResult
    data object NoChanges : AdminDestinationUpdateResult
    data object Missing : AdminDestinationUpdateResult
}

sealed interface AdminDestinationStatusResult {
    data class Confirmed(val row: RemoteDestinationDto) : AdminDestinationStatusResult
    data class Conflict(val latest: RemoteDestinationDto?) : AdminDestinationStatusResult
    data class Rejected(val httpStatus: Int? = null, val serverCode: String? = null) : AdminDestinationStatusResult
    data class Ambiguous(val httpStatus: Int? = null, val serverCode: String? = null) : AdminDestinationStatusResult
    data object Missing : AdminDestinationStatusResult
}

sealed interface AdminDestinationDeleteResult {
    data object Confirmed : AdminDestinationDeleteResult
    data object BlockedByMedia : AdminDestinationDeleteResult
    data object DependencyCheckUnavailable : AdminDestinationDeleteResult
    data class Conflict(val latest: RemoteDestinationDto?) : AdminDestinationDeleteResult
    data class Rejected(val httpStatus: Int? = null, val serverCode: String? = null) : AdminDestinationDeleteResult
    data class Ambiguous(val httpStatus: Int? = null, val serverCode: String? = null) : AdminDestinationDeleteResult
    data object Missing : AdminDestinationDeleteResult
}

@Serializable
data class AdminDestinationUpdatePayload(
    val name: String,
    @SerialName("short_description") val shortDescription: String?,
    @SerialName("full_description") val fullDescription: String?,
    @SerialName("region_code") val regionCode: String,
    @SerialName("category_code") val categoryCode: String,
    val address: String?,
    @SerialName("price_type") val priceType: String,
    @SerialName("price_information") val priceInformation: String?,
    val facilities: List<String>,
    @SerialName("operating_hours") val operatingHours: String?,
    @SerialName("operational_status") val operationalStatus: String,
    val latitude: Double?,
    val longitude: Double?
)

@Serializable
internal data class AdminDestinationStatusPayload(
    @SerialName("publication_status") val publicationStatus: String
)

@Serializable
data class AdminDestinationInsertPayload(
    /** Stable client submission key; intentionally not a database column or INSERT field. */
    @Transient val submissionId: String = "",
    val name: String,
    val slug: String,
    @SerialName("short_description") val shortDescription: String?,
    @SerialName("full_description") val fullDescription: String?,
    @SerialName("region_code") val regionCode: String,
    @SerialName("category_code") val categoryCode: String,
    val address: String?,
    @SerialName("price_type") val priceType: String,
    @SerialName("price_information") val priceInformation: String?,
    val facilities: List<String>,
    @SerialName("operating_hours") val operatingHours: String?,
    @SerialName("operational_status") val operationalStatus: String,
    @SerialName("publication_status") @EncodeDefault(EncodeDefault.Mode.ALWAYS) val publicationStatus: String = "DRAFT",
    val latitude: Double? = null,
    val longitude: Double? = null
)

/** Reads privileged rows only in memory. It never writes to the public snapshot/cache. */
class AdminDestinationRepository(private val clientProvider: () -> SupabaseClient? = SupabaseClientProvider::clientOrNull) {
    companion object {
        private const val PAGE_SIZE = 500L
        val COLUMNS = Columns.raw("""id,name,slug,short_description,full_description,region_code,category_code,address,
            price_type,price_information,facilities,operating_hours,operational_status,publication_status,
            latitude,longitude,featured_order,created_at,updated_at,
            region:regions!destinations_region_code_fkey(code,name,slug,display_order,image_storage_path,created_at,updated_at),
            category:categories!destinations_category_code_fkey(code,name,slug,display_order,image_storage_path,created_at,updated_at)""".trimIndent())
    }

    suspend fun fetchAll(): AdminDestinationRead {
        val client = clientProvider() ?: return AdminDestinationRead.Unavailable
        return try {
            val result = mutableListOf<RemoteDestinationDto>()
            var offset = 0L
            while (true) {
                val page = client.from("destinations").select(columns = COLUMNS) {
                    order("id", Order.ASCENDING)
                    range(offset, offset + PAGE_SIZE - 1)
                }.decodeList<RemoteDestinationDto>()
                if (page.any { !valid(it) }) return AdminDestinationRead.Unavailable
                result += page
                if (page.size < PAGE_SIZE) break
                offset += PAGE_SIZE
            }
            if (result.map { it.id }.distinct().size != result.size) return AdminDestinationRead.Unavailable
            AdminDestinationRead.Success(result)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: IOException) {
            AdminDestinationRead.Unavailable
        } catch (_: SerializationException) {
            AdminDestinationRead.Unavailable
        } catch (_: Exception) {
            AdminDestinationRead.Unavailable
        }
    }

    suspend fun fetchById(id: String): AdminDestinationLookup {
        val uuid = runCatching { UUID.fromString(id).toString() }.getOrNull() ?: return AdminDestinationLookup.Missing
        val client = clientProvider() ?: return AdminDestinationLookup.Unavailable
        return try {
            val rows = client.from("destinations").select(columns = COLUMNS) {
                filter { eq("id", uuid) }
                limit(2)
            }.decodeList<RemoteDestinationDto>()
            when {
                rows.isEmpty() -> AdminDestinationLookup.Missing
                rows.size != 1 -> AdminDestinationLookup.Unavailable
                valid(rows.single()) && rows.single().id.equals(uuid, ignoreCase = true) -> AdminDestinationLookup.Found(rows.single())
                else -> AdminDestinationLookup.Unavailable
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            safeDiagnostic("readback", error)
            AdminDestinationLookup.Unavailable
        }
    }

    /** Reconcile an idempotent submission key through its unique slug; the database owns row UUIDs. */
    suspend fun fetchBySlug(slug: String): AdminDestinationLookup {
        if (slug.isBlank()) return AdminDestinationLookup.Missing
        val client = clientProvider() ?: return AdminDestinationLookup.Unavailable
        return try {
            val rows = client.from("destinations").select(columns = COLUMNS) {
                filter { eq("slug", slug) }
                limit(2)
            }.decodeList<RemoteDestinationDto>()
            when {
                rows.isEmpty() -> AdminDestinationLookup.Missing
                rows.size != 1 -> AdminDestinationLookup.Unavailable
                valid(rows.single()) && rows.single().slug == slug -> AdminDestinationLookup.Found(rows.single())
                else -> AdminDestinationLookup.Unavailable
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            safeDiagnostic("slug_readback", error)
            AdminDestinationLookup.Unavailable
        }
    }

    /** Conditional PATCH sends only editable grant columns; identity and protected state stay server-owned. */
    suspend fun updateDestination(
        original: RemoteDestinationDto,
        originalUpdatedAt: String,
        payload: AdminDestinationUpdatePayload
    ): AdminDestinationUpdateResult {
        val id = runCatching { UUID.fromString(original.id).toString() }.getOrNull()
            ?: return AdminDestinationUpdateResult.Missing
        if (original.updatedAt != originalUpdatedAt || runCatching { java.time.Instant.parse(originalUpdatedAt) }.isFailure) {
            return AdminDestinationUpdateResult.Conflict(original)
        }
        if (AdminDestinationEditPolicy.matches(original, payload)) return AdminDestinationUpdateResult.NoChanges
        val client = clientProvider() ?: return AdminDestinationUpdateResult.Ambiguous()
        val before = when (val lookup = fetchById(id)) {
            AdminDestinationLookup.Missing -> return AdminDestinationUpdateResult.Missing
            AdminDestinationLookup.Unavailable -> return AdminDestinationUpdateResult.Ambiguous()
            is AdminDestinationLookup.Found -> lookup.row
        }
        if (before.updatedAt != originalUpdatedAt || !AdminDestinationEditPolicy.sameEditable(before, original)) {
            return AdminDestinationUpdateResult.Conflict(before)
        }
        return try {
            val returned = client.from("destinations").update(payload) {
                filter {
                    eq("id", id)
                    eq("updated_at", originalUpdatedAt)
                }
                select(columns = COLUMNS)
            }.decodeList<RemoteDestinationDto>()
            when {
                returned.size > 1 -> AdminDestinationUpdateResult.Ambiguous()
                returned.size == 1 && returned.single().id.equals(id, ignoreCase = true) ->
                    confirmUpdatedRow(id, original, originalUpdatedAt, payload)
                else -> classifyLatest(id, original, originalUpdatedAt, payload, rejected = false)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: PostgrestRestException) {
            val code = AdminDraftFailurePolicy.safeServerCode(error.code)
            safeDiagnostic("update_response", error)
            classifyLatest(id, original, originalUpdatedAt, payload,
                rejected = AdminDraftFailurePolicy.isDefinitiveHttpRejection(error.statusCode),
                status = error.statusCode, code = code)
        } catch (error: SupabaseEncodingException) {
            safeDiagnostic("update_encoding", error)
            AdminDestinationUpdateResult.Rejected()
        } catch (error: SerializationException) {
            safeDiagnostic("update_serialization", error)
            AdminDestinationUpdateResult.Rejected()
        } catch (error: Exception) {
            safeDiagnostic("update_transport", error)
            classifyLatest(id, original, originalUpdatedAt, payload, rejected = false)
        }
    }

    /** Status-only PATCH bound to the original UUID/status/timestamp. Featured membership is never restored. */
    suspend fun changePublicationStatus(
        original: RemoteDestinationDto,
        targetStatus: String
    ): AdminDestinationStatusResult {
        val id = runCatching { UUID.fromString(original.id).toString() }.getOrNull()
            ?: return AdminDestinationStatusResult.Missing
        if (!AdminDestinationPolicy.canTransition(original.publicationStatus, targetStatus)) {
            return AdminDestinationStatusResult.Rejected()
        }
        val verifiedMain = if (targetStatus == "PUBLISHED" && original.publicationStatus != "PUBLISHED")
            AdminDestinationMediaRepository(clientProvider = clientProvider).hasVerifiedMainPhoto(id) else false
        if (!AdminDestinationMediaPolicy.transitionIntoPublishedAllowed(original.publicationStatus, targetStatus, verifiedMain)) {
            return AdminDestinationStatusResult.Rejected()
        }
        if (runCatching { java.time.Instant.parse(original.updatedAt) }.isFailure) return AdminDestinationStatusResult.Conflict(original)
        val client = clientProvider() ?: return AdminDestinationStatusResult.Ambiguous()
        val before = when (val current = fetchById(id)) {
            AdminDestinationLookup.Missing -> return AdminDestinationStatusResult.Missing
            AdminDestinationLookup.Unavailable -> return AdminDestinationStatusResult.Ambiguous()
            is AdminDestinationLookup.Found -> current.row
        }
        if (before.updatedAt != original.updatedAt || !AdminDestinationPolicy.unchangedDestinationContent(before, original) ||
            before.publicationStatus != original.publicationStatus || before.featuredOrder != original.featuredOrder
        ) return AdminDestinationStatusResult.Conflict(before)

        return try {
            client.from("destinations").update(AdminDestinationStatusPayload(targetStatus)) {
                filter { eq("id", id); eq("updated_at", original.updatedAt); eq("publication_status", original.publicationStatus) }
            }
            reconcileStatus(original, targetStatus, rejected = false)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: PostgrestRestException) {
            val code = AdminDraftFailurePolicy.safeServerCode(error.code)
            safeDiagnostic("status_update", error)
            reconcileStatus(original, targetStatus, rejected = AdminDraftFailurePolicy.isDefinitiveHttpRejection(error.statusCode), error.statusCode, code)
        } catch (error: Exception) {
            safeDiagnostic("status_update_transport", error)
            reconcileStatus(original, targetStatus, rejected = false)
        }
    }

    suspend fun reconcilePublicationStatus(original: RemoteDestinationDto, targetStatus: String): AdminDestinationStatusResult =
        reconcileStatus(original, targetStatus, rejected = false)

    private suspend fun reconcileStatus(
        original: RemoteDestinationDto,
        targetStatus: String,
        rejected: Boolean,
        status: Int? = null,
        code: String? = null
    ): AdminDestinationStatusResult = when (val latest = fetchById(original.id)) {
        AdminDestinationLookup.Missing -> AdminDestinationStatusResult.Missing
        AdminDestinationLookup.Unavailable -> AdminDestinationStatusResult.Ambiguous(status, code)
        is AdminDestinationLookup.Found -> {
            val row = latest.row
            when (AdminDestinationPolicy.classifyStatusReadback(original, targetStatus, row, rejected)) {
                AdminDestinationPolicy.MutationReadback.CONFIRMED -> AdminDestinationStatusResult.Confirmed(row)
                AdminDestinationPolicy.MutationReadback.REJECTED -> AdminDestinationStatusResult.Rejected(status, code)
                AdminDestinationPolicy.MutationReadback.AMBIGUOUS -> AdminDestinationStatusResult.Ambiguous(status, code)
                AdminDestinationPolicy.MutationReadback.CONFLICT -> AdminDestinationStatusResult.Conflict(row)
            }
        }
    }

    /** Server transaction deletes only an ARCHIVED destination and queues its exact media paths. */
    suspend fun permanentlyDeleteArchived(original: RemoteDestinationDto, confirmationName: String): AdminDestinationDeleteResult {
        val id = runCatching { UUID.fromString(original.id).toString() }.getOrNull()
            ?: return AdminDestinationDeleteResult.Missing
        if (confirmationName != original.name) return AdminDestinationDeleteResult.Rejected()
        if (original.publicationStatus != "ARCHIVED" || runCatching { java.time.Instant.parse(original.updatedAt) }.isFailure) {
            return AdminDestinationDeleteResult.Conflict(original)
        }
        val client = clientProvider() ?: return AdminDestinationDeleteResult.DependencyCheckUnavailable
        val current = when (val lookup = fetchById(id)) {
            AdminDestinationLookup.Missing -> return AdminDestinationDeleteResult.Missing
            AdminDestinationLookup.Unavailable -> return AdminDestinationDeleteResult.DependencyCheckUnavailable
            is AdminDestinationLookup.Found -> lookup.row
        }
        if (current.updatedAt != original.updatedAt || current.publicationStatus != "ARCHIVED" ||
            !AdminDestinationPolicy.unchangedDestinationContent(current, original) || current.featuredOrder != null
        ) return AdminDestinationDeleteResult.Conflict(current)

        return try {
            val operationId = UUID.randomUUID().toString()
            val response = client.postgrest.rpc("delete_archived_destination_with_media", kotlinx.serialization.json.buildJsonObject {
                put("p_operation_id", operationId); put("p_destination_id", id)
                put("p_expected_updated_at", original.updatedAt); put("p_expected_name", original.name)
            }).decodeAs<kotlinx.serialization.json.JsonObject>()
            when (response["state"]?.jsonPrimitive?.contentOrNull) {
                "COMMITTED", "MISSING" -> {
                    if (response["state"]?.jsonPrimitive?.contentOrNull == "COMMITTED") {
                        runCatching { AdminDestinationMediaRepository(clientProvider).invokeCleanupWorker(5) }
                    }
                    reconcileDelete(original, rejected = false)
                }
                "CONFLICT", "NOT_ARCHIVED", "MEDIA_OPERATION_ACTIVE" -> AdminDestinationDeleteResult.Conflict(current)
                else -> AdminDestinationDeleteResult.Ambiguous()
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: PostgrestRestException) {
            val code = AdminDraftFailurePolicy.safeServerCode(error.code)
            safeDiagnostic("delete_response", error)
            reconcileDelete(original, AdminDraftFailurePolicy.isDefinitiveHttpRejection(error.statusCode), error.statusCode, code)
        } catch (error: Exception) {
            safeDiagnostic("delete_transport", error)
            reconcileDelete(original, rejected = false)
        }
    }

    suspend fun reconcileDelete(original: RemoteDestinationDto): AdminDestinationDeleteResult =
        reconcileDelete(original, rejected = false)

    private suspend fun reconcileDelete(
        original: RemoteDestinationDto,
        rejected: Boolean,
        status: Int? = null,
        code: String? = null
    ): AdminDestinationDeleteResult = when (val latest = fetchById(original.id)) {
        AdminDestinationLookup.Missing -> AdminDestinationDeleteResult.Confirmed
        AdminDestinationLookup.Unavailable -> AdminDestinationDeleteResult.Ambiguous(status, code)
        is AdminDestinationLookup.Found -> if (latest.row.updatedAt != original.updatedAt || latest.row.publicationStatus != "ARCHIVED") {
            AdminDestinationDeleteResult.Conflict(latest.row)
        } else if (rejected) AdminDestinationDeleteResult.Rejected(status, code) else AdminDestinationDeleteResult.Ambiguous(status, code)
    }

    suspend fun reconcileUpdate(
        original: RemoteDestinationDto,
        originalUpdatedAt: String,
        payload: AdminDestinationUpdatePayload
    ): AdminDestinationUpdateResult = classifyLatest(original.id, original, originalUpdatedAt, payload, rejected = false)

    private suspend fun confirmUpdatedRow(
        id: String,
        original: RemoteDestinationDto,
        originalUpdatedAt: String,
        payload: AdminDestinationUpdatePayload
    ): AdminDestinationUpdateResult = when (val latest = fetchById(id)) {
        AdminDestinationLookup.Missing -> AdminDestinationUpdateResult.Missing
        AdminDestinationLookup.Unavailable -> AdminDestinationUpdateResult.Ambiguous()
        is AdminDestinationLookup.Found -> when (AdminDestinationEditPolicy.reconcile(latest.row, original, originalUpdatedAt, payload)) {
            AdminDestinationEditPolicy.Reconciliation.CONFIRMED -> AdminDestinationUpdateResult.Confirmed(latest.row)
            AdminDestinationEditPolicy.Reconciliation.CONFLICT -> AdminDestinationUpdateResult.Conflict(latest.row)
            AdminDestinationEditPolicy.Reconciliation.MISSING -> AdminDestinationUpdateResult.Missing
            AdminDestinationEditPolicy.Reconciliation.SAFE_TO_RETRY -> AdminDestinationUpdateResult.Ambiguous()
        }
    }

    private suspend fun classifyLatest(
        id: String,
        original: RemoteDestinationDto,
        originalUpdatedAt: String,
        payload: AdminDestinationUpdatePayload,
        rejected: Boolean,
        status: Int? = null,
        code: String? = null
    ): AdminDestinationUpdateResult = when (val latest = fetchById(id)) {
        AdminDestinationLookup.Missing -> AdminDestinationUpdateResult.Missing
        AdminDestinationLookup.Unavailable -> AdminDestinationUpdateResult.Ambiguous(status, code)
        is AdminDestinationLookup.Found -> when (AdminDestinationEditPolicy.reconcile(latest.row, original, originalUpdatedAt, payload)) {
                AdminDestinationEditPolicy.Reconciliation.CONFIRMED -> AdminDestinationUpdateResult.Confirmed(latest.row)
                AdminDestinationEditPolicy.Reconciliation.CONFLICT -> AdminDestinationUpdateResult.Conflict(latest.row)
                AdminDestinationEditPolicy.Reconciliation.MISSING -> AdminDestinationUpdateResult.Missing
                AdminDestinationEditPolicy.Reconciliation.SAFE_TO_RETRY ->
                    if (rejected) AdminDestinationUpdateResult.Rejected(status, code) else AdminDestinationUpdateResult.SafeToRetry
        }
    }

    suspend fun fetchReferences(): Result<AdminDestinationReferences> {
        val client = clientProvider() ?: return Result.failure(IllegalStateException("Supabase belum dikonfigurasi"))
        return try {
            val regions = client.from("regions").select(columns = Columns.list("code", "name", "slug", "display_order")) {
                order("display_order", Order.ASCENDING)
            }.decodeList<RemoteReferenceDto>()
            val categories = client.from("categories").select(columns = Columns.list("code", "name", "slug", "display_order")) {
                order("display_order", Order.ASCENDING)
            }.decodeList<RemoteReferenceDto>()
            if (regions.isEmpty() || categories.isEmpty() || regions.any { it.code.isBlank() || it.name.isBlank() } ||
                categories.any { it.code.isBlank() || it.name.isBlank() } ||
                regions.map { it.code }.distinct().size != regions.size || categories.map { it.code }.distinct().size != categories.size
            ) Result.failure(SerializationException("Referensi wilayah atau kategori tidak valid"))
            else Result.success(AdminDestinationReferences(regions, categories))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Result.failure(error)
        }
    }

    /** Insert once, then independently reconcile the stable submission slug. Never retries an uncertain write. */
    suspend fun createDraft(payload: AdminDestinationInsertPayload): AdminDestinationCreateResult {
        if (!isValidPayload(payload)) return AdminDestinationCreateResult.Rejected(reason = RejectionReason.INVALID_PAYLOAD)
        val client = clientProvider() ?: return AdminDestinationCreateResult.Rejected(reason = RejectionReason.NOT_CONFIGURED)
        when (val existing = reconcileDraft(payload)) {
            is AdminDestinationCreateResult.Confirmed, AdminDestinationCreateResult.Conflict -> return existing
            is AdminDestinationCreateResult.Ambiguous -> return existing
            is AdminDestinationCreateResult.Rejected -> return existing
            AdminDestinationCreateResult.NotFound -> Unit
        }
        return try {
            client.from("destinations").insert(payload)
            when (val read = reconcileDraft(payload)) {
                AdminDestinationCreateResult.NotFound -> AdminDestinationCreateResult.Ambiguous(stage = "successful_response_readback")
                else -> read
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: PostgrestRestException) {
            val code = AdminDraftFailurePolicy.safeServerCode(error.code)
            val read = reconcileDraft(payload)
            when (read) {
                is AdminDestinationCreateResult.Confirmed, AdminDestinationCreateResult.Conflict -> read
                AdminDestinationCreateResult.NotFound -> if (AdminDraftFailurePolicy.isDefinitiveHttpRejection(error.statusCode)) {
                    safeDiagnostic("insert_rejected", error)
                    AdminDestinationCreateResult.Rejected(error.statusCode, code, RejectionReason.SERVER_REJECTED)
                } else {
                    safeDiagnostic("insert_ambiguous", error)
                    AdminDestinationCreateResult.Ambiguous(error.statusCode, code, "server_response")
                }
                is AdminDestinationCreateResult.Ambiguous -> {
                    safeDiagnostic("insert_readback_unavailable", error)
                    AdminDestinationCreateResult.Ambiguous(error.statusCode, code, "readback")
                }
                is AdminDestinationCreateResult.Rejected -> read
            }
        } catch (error: SupabaseEncodingException) {
            safeDiagnostic("local_encoding", error)
            AdminDestinationCreateResult.Rejected(reason = RejectionReason.SERIALIZATION)
        } catch (error: SerializationException) {
            safeDiagnostic("local_serialization", error)
            AdminDestinationCreateResult.Rejected(reason = RejectionReason.SERIALIZATION)
        } catch (error: HttpRequestException) {
            val read = reconcileDraft(payload)
            when (read) {
                is AdminDestinationCreateResult.Confirmed, AdminDestinationCreateResult.Conflict -> read
                else -> {
                    safeDiagnostic("transport_ambiguous", error)
                    AdminDestinationCreateResult.Ambiguous(stage = "transport")
                }
            }
        } catch (error: Exception) {
            val read = reconcileDraft(payload)
            when (read) {
                is AdminDestinationCreateResult.Confirmed, AdminDestinationCreateResult.Conflict -> read
                else -> {
                    safeDiagnostic("unexpected_ambiguous", error)
                    AdminDestinationCreateResult.Ambiguous(stage = "unexpected")
                }
            }
        }
    }

    /** Explicit follow-up check; a repeat insert is allowed only after the exact submission slug is absent. */
    suspend fun retryDraftAfterReconciliation(payload: AdminDestinationInsertPayload): AdminDestinationCreateResult {
        when (val existing = reconcileDraft(payload)) {
            is AdminDestinationCreateResult.Confirmed -> return existing
            AdminDestinationCreateResult.Conflict -> return existing
            is AdminDestinationCreateResult.Ambiguous, is AdminDestinationCreateResult.Rejected -> return existing
            AdminDestinationCreateResult.NotFound -> Unit
        }
        return createDraft(payload)
    }

    suspend fun reconcileDraft(payload: AdminDestinationInsertPayload): AdminDestinationCreateResult =
        when (val lookup = fetchBySlug(payload.slug)) {
            AdminDestinationLookup.Unavailable -> AdminDestinationCreateResult.Ambiguous(stage = "readback")
            AdminDestinationLookup.Missing -> AdminDestinationCreateResult.NotFound
            is AdminDestinationLookup.Found -> if (matches(lookup.row, payload)) {
                AdminDestinationCreateResult.Confirmed(lookup.row)
            } else AdminDestinationCreateResult.Conflict
        }

    private fun matches(row: RemoteDestinationDto, payload: AdminDestinationInsertPayload): Boolean =
        AdminDraftPayloadMatcher.matches(row, payload)

    private fun isValidPayload(payload: AdminDestinationInsertPayload): Boolean =
        runCatching { UUID.fromString(payload.submissionId) }.isSuccess &&
            payload.slug.endsWith("-${payload.submissionId.replace("-", "")}") && payload.name.isNotBlank() &&
            payload.slug.isNotBlank() && payload.regionCode.isNotBlank() && payload.categoryCode.isNotBlank() &&
            payload.priceType in setOf("FREE", "PAID") &&
            payload.operationalStatus in setOf("OPEN", "TEMPORARILY_CLOSED", "UNKNOWN") &&
            payload.publicationStatus == "DRAFT" &&
            ((payload.latitude == null && payload.longitude == null) ||
                (payload.latitude?.isFinite() == true && payload.longitude?.isFinite() == true &&
                    payload.latitude in -90.0..90.0 && payload.longitude in -180.0..180.0))

    private fun safeDiagnostic(stage: String, error: Exception) {
        if (!BuildConfig.DEBUG) return
        val rest = error as? PostgrestRestException
        val code = AdminDraftFailurePolicy.safeServerCode(rest?.code)
        Log.w("BandooraDraft", "stage=$stage exception=${error::class.simpleName ?: "Unknown"} httpStatus=${rest?.statusCode ?: "none"} serverCode=${code ?: "none"}")
    }

    private fun valid(row: RemoteDestinationDto): Boolean =
        runCatching { UUID.fromString(row.id) }.isSuccess && row.name.isNotBlank() &&
            row.publicationStatus in setOf("PUBLISHED", "DRAFT", "HIDDEN", "ARCHIVED") &&
            row.region.code == row.regionCode && row.category.code == row.categoryCode
}
