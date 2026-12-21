package com.example.bandoora

import io.github.jan.supabase.postgrest.from
import io.github.jan.supabase.postgrest.query.Columns
import io.github.jan.supabase.postgrest.query.Order
import kotlinx.coroutines.CancellationException
import io.ktor.client.plugins.HttpRequestTimeoutException
import kotlinx.serialization.SerializationException
import java.io.IOException

sealed interface PublishedDestinationRead {
    data class Success(val destinations: List<RemoteDestinationDto>) : PublishedDestinationRead
    data object NotConfigured : PublishedDestinationRead
    data class Failed(val reason: FailureReason) : PublishedDestinationRead

    enum class FailureReason { NETWORK, RESPONSE_OR_SCHEMA, UNKNOWN }
}

class RemoteDestinationRepository(
    private val clientProvider: () -> io.github.jan.supabase.SupabaseClient? = SupabaseClientProvider::clientOrNull
) {
    suspend fun fetchPublicSnapshot(): DestinationSnapshotRead {
        val client = clientProvider() ?: return DestinationSnapshotRead(notConfigured = true)
        return try {
            val destinations = fetchPublished(client)
            val regions = client.from("regions").select(
                columns = Columns.raw("code,name,slug,display_order,image_storage_path,created_at,updated_at")
            ).decodeList<RemoteReferenceDto>()
            val categories = client.from("categories").select(
                columns = Columns.raw("code,name,slug,display_order,image_storage_path,created_at,updated_at")
            ).decodeList<RemoteReferenceDto>()
            val snapshot = DestinationMapper.mapPublic(destinations, regions, categories)
                ?: return DestinationSnapshotRead(failure = PublishedDestinationRead.FailureReason.RESPONSE_OR_SCHEMA)
            if (!DestinationMapper.isValidPublicSnapshot(snapshot)) {
                DestinationSnapshotRead(failure = PublishedDestinationRead.FailureReason.RESPONSE_OR_SCHEMA)
            } else {
                DestinationSnapshotRead(snapshot = snapshot)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: HttpRequestTimeoutException) {
            DestinationSnapshotRead(failure = PublishedDestinationRead.FailureReason.NETWORK)
        } catch (_: IOException) {
            DestinationSnapshotRead(failure = PublishedDestinationRead.FailureReason.NETWORK)
        } catch (_: SerializationException) {
            DestinationSnapshotRead(failure = PublishedDestinationRead.FailureReason.RESPONSE_OR_SCHEMA)
        } catch (_: Exception) {
            DestinationSnapshotRead(failure = PublishedDestinationRead.FailureReason.UNKNOWN)
        }
    }

    suspend fun fetchPublished(): PublishedDestinationRead {
        val client = clientProvider() ?: return PublishedDestinationRead.NotConfigured
        return try {
            val rows = fetchPublished(client)
            if (rows.any { it.publicationStatus != "PUBLISHED" || it.id.toUuidOrNull() == null }) {
                PublishedDestinationRead.Failed(PublishedDestinationRead.FailureReason.RESPONSE_OR_SCHEMA)
            } else {
                PublishedDestinationRead.Success(rows)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: HttpRequestTimeoutException) {
            PublishedDestinationRead.Failed(PublishedDestinationRead.FailureReason.NETWORK)
        } catch (_: IOException) {
            PublishedDestinationRead.Failed(PublishedDestinationRead.FailureReason.NETWORK)
        } catch (_: SerializationException) {
            PublishedDestinationRead.Failed(PublishedDestinationRead.FailureReason.RESPONSE_OR_SCHEMA)
        } catch (_: Exception) {
            // SDK/server messages may contain request details; expose a safe category only.
            PublishedDestinationRead.Failed(PublishedDestinationRead.FailureReason.UNKNOWN)
        }
    }

    private suspend fun fetchPublished(client: io.github.jan.supabase.SupabaseClient): List<RemoteDestinationDto> {
        val columns = Columns.raw(
                """id,name,slug,short_description,full_description,region_code,category_code,address,
                    price_type,price_information,facilities,operating_hours,operational_status,
                    publication_status,latitude,longitude,featured_order,created_at,updated_at,
                    region:regions!destinations_region_code_fkey(code,name,slug,display_order,image_storage_path,created_at,updated_at),
                    category:categories!destinations_category_code_fkey(code,name,slug,display_order,image_storage_path,created_at,updated_at)""".trimIndent()
            )
        return client.from("destinations").select(columns = columns) {
                filter { eq("publication_status", "PUBLISHED") }
                order("name", Order.ASCENDING)
            }.decodeList<RemoteDestinationDto>()
    }

    private fun String.toUuidOrNull() = runCatching { java.util.UUID.fromString(this) }.getOrNull()
}
