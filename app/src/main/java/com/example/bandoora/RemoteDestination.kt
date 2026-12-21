package com.example.bandoora

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class RemoteReferenceDto(
    val code: String,
    val name: String,
    val slug: String = "",
    @SerialName("display_order") val displayOrder: Int = 0,
    @SerialName("image_storage_path") val imageStoragePath: String? = null,
    @SerialName("created_at") val createdAt: String = "",
    @SerialName("updated_at") val updatedAt: String = ""
)

@Serializable
data class RemoteDestinationDto(
    val id: String,
    val name: String,
    val slug: String,
    @SerialName("short_description") val shortDescription: String? = null,
    @SerialName("full_description") val fullDescription: String? = null,
    @SerialName("region_code") val regionCode: String,
    @SerialName("category_code") val categoryCode: String,
    val address: String? = null,
    @SerialName("price_type") val priceType: String,
    @SerialName("price_information") val priceInformation: String? = null,
    val facilities: List<String> = emptyList(),
    @SerialName("operating_hours") val operatingHours: String? = null,
    @SerialName("operational_status") val operationalStatus: String,
    @SerialName("publication_status") val publicationStatus: String,
    val latitude: Double? = null,
    val longitude: Double? = null,
    @SerialName("featured_order") val featuredOrder: Int? = null,
    @SerialName("created_at") val createdAt: String = "",
    @SerialName("updated_at") val updatedAt: String = "",
    val region: RemoteReferenceDto,
    val category: RemoteReferenceDto
)

@Serializable
data class PublicDestinationSnapshot(
    val version: Int = 1,
    val refreshedAtMillis: Long,
    val destinations: List<Destination>,
    val regions: List<RemoteReferenceDto>,
    val categories: List<RemoteReferenceDto>
)

data class DestinationSnapshotRead(
    val snapshot: PublicDestinationSnapshot? = null,
    val failure: PublishedDestinationRead.FailureReason? = null,
    val notConfigured: Boolean = false
)
