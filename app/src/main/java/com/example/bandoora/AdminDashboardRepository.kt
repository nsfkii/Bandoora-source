package com.example.bandoora

import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.postgrest.from
import io.github.jan.supabase.postgrest.query.Columns
import io.github.jan.supabase.postgrest.query.Order
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

data class AdminActivityItem(
    val action: String,
    val entity: String,
    val occurredAt: String
)

data class AdminDashboardData(
    val statistics: AdminDashboardPolicy.Statistics,
    val recentActivity: List<AdminActivityItem>
)

sealed interface AdminDashboardRead {
    data class Success(val data: AdminDashboardData) : AdminDashboardRead
    data object Unavailable : AdminDashboardRead
}

@Serializable
private data class PublicationStatusRow(val id: String, @SerialName("publication_status") val status: String)

@Serializable
private data class AdminActivityRow(
    @SerialName("action_type") val action: String,
    @SerialName("entity_type") val entityType: String,
    @SerialName("entity_name_snapshot") val entityName: String? = null,
    @SerialName("occurred_at") val occurredAt: String
)

/** Separate, non-cached Admin read path. All access is still enforced by the current JWT and RLS. */
class AdminDashboardRepository(
    private val clientProvider: () -> SupabaseClient? = SupabaseClientProvider::clientOrNull
) {
    private companion object { const val STATUS_PAGE_SIZE = 500L }
    private val destinationReader by lazy { AdminDestinationRepository(clientProvider) }

    /** Full, non-cached management read; access remains governed by the same Admin JWT and RLS. */
    suspend fun fetchDestinations(): AdminDestinationRead = destinationReader.fetchAll()

    suspend fun fetchDestination(id: String): AdminDestinationLookup = destinationReader.fetchById(id)

    suspend fun updateDestination(
        original: RemoteDestinationDto,
        originalUpdatedAt: String,
        payload: AdminDestinationUpdatePayload
    ): AdminDestinationUpdateResult = destinationReader.updateDestination(original, originalUpdatedAt, payload)

    suspend fun changePublicationStatus(original: RemoteDestinationDto, targetStatus: String): AdminDestinationStatusResult =
        destinationReader.changePublicationStatus(original, targetStatus)

    suspend fun permanentlyDeleteArchived(original: RemoteDestinationDto, confirmationName: String): AdminDestinationDeleteResult =
        destinationReader.permanentlyDeleteArchived(original, confirmationName)


    suspend fun reconcileUpdate(
        original: RemoteDestinationDto,
        originalUpdatedAt: String,
        payload: AdminDestinationUpdatePayload
    ): AdminDestinationUpdateResult = destinationReader.reconcileUpdate(original, originalUpdatedAt, payload)

    suspend fun loadDraftReferences(): AdminDestinationReferences? = destinationReader.fetchReferences().getOrNull()

    suspend fun createDraft(payload: AdminDestinationInsertPayload): AdminDestinationCreateResult = destinationReader.createDraft(payload)

    /** Read-only exact UUID and payload reconciliation; never inserts or updates. */
    suspend fun reconcileDraft(payload: AdminDestinationInsertPayload): AdminDestinationCreateResult =
        destinationReader.reconcileDraft(payload)

    suspend fun reconcileOrRetryDraft(payload: AdminDestinationInsertPayload): AdminDestinationCreateResult =
        destinationReader.retryDraftAfterReconciliation(payload)

    suspend fun load(): AdminDashboardRead {
        val client = clientProvider() ?: return AdminDashboardRead.Unavailable
        return try {
            // This table has an Admin SELECT policy. The projection deliberately includes every
            // publication state, including ARCHIVED, and does not enter the public snapshot cache.
            val statuses = mutableListOf<String>()
            var from = 0L
            while (true) {
                val page = client.from("destinations").select(columns = Columns.list("id", "publication_status")) {
                    order("id", Order.ASCENDING)
                    range(from, from + STATUS_PAGE_SIZE - 1)
                }.decodeList<PublicationStatusRow>()
                statuses += page.map { it.status }
                if (page.size < STATUS_PAGE_SIZE) break
                from += STATUS_PAGE_SIZE
            }
            val activities = client.from("admin_activity_logs").select(
                columns = Columns.list("action_type", "entity_type", "entity_name_snapshot", "occurred_at")
            ) {
                order("occurred_at", Order.DESCENDING)
                limit(5)
            }.decodeList<AdminActivityRow>()
            AdminDashboardRead.Success(
                AdminDashboardData(
                    statistics = AdminDashboardPolicy.statistics(statuses),
                    recentActivity = activities.map(::toActivityItem)
                )
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Never convert an unavailable privileged read to zero-valued statistics.
            AdminDashboardRead.Unavailable
        }
    }

    private fun toActivityItem(row: AdminActivityRow): AdminActivityItem {
        val action = when (row.action.uppercase()) {
            "INSERT" -> "Ditambahkan"
            "UPDATE" -> "Diperbarui"
            "DELETE" -> "Dihapus"
            else -> "Aktivitas"
        }
        val entityType = when (row.entityType.lowercase()) {
            "destination", "destinations" -> "Wisata"
            "destination_image", "destination_images" -> "Media wisata"
            "region", "regions" -> "Wilayah"
            "category", "categories" -> "Kategori"
            else -> "Konten"
        }
        val name = row.entityName?.trim()?.takeIf(String::isNotEmpty)
        val timestamp = runCatching {
            val formatter = DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm", Locale.forLanguageTag("id-ID"))
            Instant.parse(row.occurredAt).atZone(ZoneId.systemDefault()).format(formatter)
        }.getOrDefault("Waktu tidak tersedia")
        return AdminActivityItem(action, name?.let { "$entityType · $it" } ?: entityType, timestamp)
    }
}
