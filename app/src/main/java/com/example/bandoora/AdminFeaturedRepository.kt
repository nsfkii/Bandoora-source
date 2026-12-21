package com.example.bandoora

import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.postgrest.exception.PostgrestRestException
import io.github.jan.supabase.postgrest.postgrest
import io.github.jan.supabase.postgrest.rpc
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.IOException
import java.time.Instant
import java.util.UUID

sealed interface AdminFeaturedMutation {
    data class Confirmed(val row: RemoteDestinationDto) : AdminFeaturedMutation
    data class Conflict(val latest: RemoteDestinationDto?) : AdminFeaturedMutation
    data object LimitReached : AdminFeaturedMutation
    data object NotPublished : AdminFeaturedMutation
    data object Rejected : AdminFeaturedMutation
    data object Unavailable : AdminFeaturedMutation
    data object Missing : AdminFeaturedMutation
}

sealed interface AdminFeaturedMoveMutation {
    data class Confirmed(val rows: List<RemoteDestinationDto>) : AdminFeaturedMoveMutation
    data class Conflict(val rows: List<RemoteDestinationDto>? = null) : AdminFeaturedMoveMutation
    data object Edge : AdminFeaturedMoveMutation
    data object NotFeatured : AdminFeaturedMoveMutation
    data object NotPublished : AdminFeaturedMoveMutation
    data object Rejected : AdminFeaturedMoveMutation
    data object Unavailable : AdminFeaturedMoveMutation
    data object Missing : AdminFeaturedMoveMutation
}

/** All membership writes use the transactional server RPC; reads stay in the privileged Admin repository. */
class AdminFeaturedRepository(
    private val clientProvider: () -> SupabaseClient? = SupabaseClientProvider::clientOrNull,
    private val reader: AdminDestinationRepository = AdminDestinationRepository(clientProvider)
) {
    suspend fun fetchAll(): AdminDestinationRead = reader.fetchAll()

    suspend fun setFeatured(original: RemoteDestinationDto, featured: Boolean): AdminFeaturedMutation {
        val id = runCatching { UUID.fromString(original.id).toString() }.getOrNull()
            ?: return AdminFeaturedMutation.Missing
        if (runCatching { Instant.parse(original.updatedAt) }.isFailure) return AdminFeaturedMutation.Conflict(original)
        if (featured && original.publicationStatus != "PUBLISHED") return AdminFeaturedMutation.NotPublished
        if ((original.featuredOrder != null) == featured) return AdminFeaturedMutation.Confirmed(original)
        val client = clientProvider() ?: return AdminFeaturedMutation.Unavailable
        return try {
            val response = client.postgrest.rpc("set_destination_featured", buildJsonObject {
                put("p_destination_id", id)
                put("p_expected_updated_at", original.updatedAt)
                put("p_featured", featured)
            }).decodeAs<JsonObject>()
            when (response["state"]?.jsonPrimitive?.contentOrNull) {
                "COMMITTED", "ALREADY_SET" -> readBack(id, featured, original, rejected = false)
                "CONFLICT" -> AdminFeaturedMutation.Conflict(readRow(id))
                "LIMIT_REACHED" -> AdminFeaturedMutation.LimitReached
                "NOT_PUBLISHED" -> AdminFeaturedMutation.NotPublished
                "MISSING" -> AdminFeaturedMutation.Missing
                else -> readBack(id, featured, original, rejected = false)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: PostgrestRestException) {
            readBack(id, featured, original, rejected = error.statusCode in 400..499)
        } catch (_: SerializationException) {
            readBack(id, featured, original, rejected = false)
        } catch (_: IOException) {
            readBack(id, featured, original, rejected = false)
        } catch (_: Exception) {
            readBack(id, featured, original, rejected = false)
        }
    }

    /** Swaps one displayed featured row with its expected adjacent neighbor in one server transaction. */
    suspend fun moveFeatured(request: AdminFeaturedPolicy.MoveRequest): AdminFeaturedMoveMutation {
        val destination = request.destination
        val neighbor = request.neighbor
        val destinationId = runCatching { UUID.fromString(destination.id).toString() }.getOrNull()
            ?: return AdminFeaturedMoveMutation.Missing
        val neighborId = runCatching { UUID.fromString(neighbor.id).toString() }.getOrNull()
            ?: return AdminFeaturedMoveMutation.Missing
        if (destinationId == neighborId || destination.featuredOrder == null || neighbor.featuredOrder == null ||
            destination.publicationStatus != "PUBLISHED" || neighbor.publicationStatus != "PUBLISHED" ||
            runCatching { Instant.parse(destination.updatedAt) }.isFailure ||
            runCatching { Instant.parse(neighbor.updatedAt) }.isFailure) return AdminFeaturedMoveMutation.Conflict()
        val client = clientProvider() ?: return AdminFeaturedMoveMutation.Unavailable
        return try {
            val response = client.postgrest.rpc("move_destination_featured", buildJsonObject {
                put("p_destination_id", destinationId)
                put("p_expected_destination_updated_at", destination.updatedAt)
                put("p_expected_destination_order", destination.featuredOrder)
                put("p_expected_neighbor_id", neighborId)
                put("p_expected_neighbor_updated_at", neighbor.updatedAt)
                put("p_expected_neighbor_order", neighbor.featuredOrder)
                put("p_direction", request.direction.rpcValue)
            }).decodeAs<JsonObject>()
            when (response["state"]?.jsonPrimitive?.contentOrNull) {
                "COMMITTED" -> reconcileMove(request, rejected = false)
                "EDGE" -> AdminFeaturedMoveMutation.Edge
                "CONFLICT" -> reconcileMove(request, rejected = false, explicitConflict = true)
                "MISSING" -> AdminFeaturedMoveMutation.Missing
                "NOT_FEATURED" -> AdminFeaturedMoveMutation.NotFeatured
                "NOT_PUBLISHED" -> AdminFeaturedMoveMutation.NotPublished
                else -> reconcileMove(request, rejected = false)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: PostgrestRestException) {
            reconcileMove(request, rejected = error.statusCode in 400..499)
        } catch (_: SerializationException) {
            reconcileMove(request, rejected = false)
        } catch (_: IOException) {
            reconcileMove(request, rejected = false)
        } catch (_: Exception) {
            reconcileMove(request, rejected = false)
        }
    }

    private suspend fun reconcileMove(
        request: AdminFeaturedPolicy.MoveRequest,
        rejected: Boolean,
        explicitConflict: Boolean = false
    ): AdminFeaturedMoveMutation {
        val read = fetchAll()
        if (read !is AdminDestinationRead.Success) return AdminFeaturedMoveMutation.Unavailable
        val destination = read.rows.firstOrNull { it.id == request.destination.id }
            ?: return AdminFeaturedMoveMutation.Missing
        val neighbor = read.rows.firstOrNull { it.id == request.neighbor.id }
            ?: return AdminFeaturedMoveMutation.Missing
        if (AdminFeaturedPolicy.moveApplied(read.rows, request)) return AdminFeaturedMoveMutation.Confirmed(read.rows)
        val unchanged = destination.publicationStatus == request.destination.publicationStatus &&
            neighbor.publicationStatus == request.neighbor.publicationStatus &&
            destination.featuredOrder == request.destination.featuredOrder &&
            neighbor.featuredOrder == request.neighbor.featuredOrder
        return when {
            unchanged && rejected -> AdminFeaturedMoveMutation.Rejected
            unchanged && explicitConflict -> AdminFeaturedMoveMutation.Conflict(read.rows)
            unchanged -> AdminFeaturedMoveMutation.Unavailable
            else -> AdminFeaturedMoveMutation.Conflict(read.rows)
        }
    }

    private suspend fun readBack(
        id: String,
        desired: Boolean,
        original: RemoteDestinationDto,
        rejected: Boolean
    ): AdminFeaturedMutation = when (val lookup = reader.fetchById(id)) {
        AdminDestinationLookup.Missing -> AdminFeaturedMutation.Missing
        AdminDestinationLookup.Unavailable -> AdminFeaturedMutation.Unavailable
        is AdminDestinationLookup.Found -> when {
            AdminFeaturedPolicy.desiredStateReached(lookup.row, desired) -> AdminFeaturedMutation.Confirmed(lookup.row)
            lookup.row.updatedAt == original.updatedAt && lookup.row.featuredOrder == original.featuredOrder && rejected ->
                AdminFeaturedMutation.Rejected
            lookup.row.updatedAt == original.updatedAt && lookup.row.featuredOrder == original.featuredOrder ->
                AdminFeaturedMutation.Unavailable
            else -> AdminFeaturedMutation.Conflict(lookup.row)
        }
    }

    private suspend fun readRow(id: String): RemoteDestinationDto? =
        (reader.fetchById(id) as? AdminDestinationLookup.Found)?.row
}
