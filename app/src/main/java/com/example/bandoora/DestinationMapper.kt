package com.example.bandoora

import java.util.UUID
import java.time.Instant

object DestinationMapper {
    fun mapPublic(
        rows: List<RemoteDestinationDto>,
        regions: List<RemoteReferenceDto>,
        categories: List<RemoteReferenceDto>
    ): PublicDestinationSnapshot? {
        if (!validReferences(regions) || !validReferences(categories)) return null
        val regionByCode = regions.associateBy { it.code }
        val categoryByCode = categories.associateBy { it.code }
        val destinations = rows.map { row ->
            val uuid = row.id.toCanonicalUuid() ?: return null
            if (row.name.isBlank() || row.slug.isBlank() || row.publicationStatus != "PUBLISHED") return null
            if (row.priceType !in setOf("FREE", "PAID") ||
                row.operationalStatus !in setOf("OPEN", "TEMPORARILY_CLOSED", "UNKNOWN")
            ) return null
            if (row.latitude != null && (!row.latitude.isFinite() || row.latitude !in -90.0..90.0)) return null
            if (row.longitude != null && (!row.longitude.isFinite() || row.longitude !in -180.0..180.0)) return null
            if ((row.latitude == null) != (row.longitude == null)) return null
            if (row.facilities.any { it.isBlank() }) return null
            val region = regionByCode[row.regionCode]?.takeIf {
                it.code == row.region.code && it.name == row.region.name
            } ?: return null
            val category = categoryByCode[row.categoryCode]?.takeIf {
                it.code == row.category.code && it.name == row.category.name
            } ?: return null
            if (row.featuredOrder != null && row.featuredOrder <= 0) return null
            if (row.createdAt.isBlank() || row.updatedAt.isBlank()) return null
            if (runCatching { Instant.parse(row.createdAt); Instant.parse(row.updatedAt) }.isFailure) return null

            Destination(
                nama = row.name,
                wilayah = region.name,
                kategori = category.name,
                harga = if (row.priceType == "FREE") "Gratis" else "Berbayar",
                deskripsi = row.fullDescription ?: row.shortDescription ?: "Deskripsi destinasi belum ditambahkan.",
                alamat = row.address ?: "Alamat lengkap belum ditambahkan.",
                informasiHarga = row.priceInformation ?: "Nominal tiket belum dikonfirmasi oleh Admin.",
                fasilitas = row.facilities,
                jamOperasional = row.operatingHours ?: "Belum diisi oleh Admin",
                statusOperasional = when (row.operationalStatus) {
                    "OPEN" -> "Buka"
                    "TEMPORARILY_CLOSED" -> "Tutup Sementara"
                    else -> "Belum diatur oleh Admin"
                },
                statusPublikasi = true,
                latitude = row.latitude,
                longitude = row.longitude,
                id = uuid,
                slug = row.slug,
                regionCode = row.regionCode,
                categoryCode = row.categoryCode,
                shortDescription = row.shortDescription,
                fullDescription = row.fullDescription,
                address = row.address,
                priceType = row.priceType,
                priceInformation = row.priceInformation,
                operatingHours = row.operatingHours,
                operationalStatus = row.operationalStatus,
                publicationStatus = row.publicationStatus,
                featuredOrder = row.featuredOrder,
                createdAt = row.createdAt,
                updatedAt = row.updatedAt
            )
        }
        if (destinations.map { it.id }.toSet().size != destinations.size) return null
        return PublicDestinationSnapshot(
            refreshedAtMillis = System.currentTimeMillis(),
            destinations = destinations,
            regions = regions.sortedBy { it.displayOrder },
            categories = categories.sortedBy { it.displayOrder }
        )
    }

    fun isValidPublicSnapshot(snapshot: PublicDestinationSnapshot): Boolean =
        snapshot.version == 1 && snapshot.regions.size == 4 && snapshot.categories.size == 6 &&
            validReferences(snapshot.regions) && validReferences(snapshot.categories) &&
            snapshot.destinations.all { destination ->
                destination.id.toCanonicalUuid() == destination.id && destination.publicationStatus == "PUBLISHED" &&
                    destination.statusPublikasi && destination.nama.isNotBlank() && destination.slug.isNotBlank() &&
                    destination.priceType in setOf("FREE", "PAID") &&
                    destination.operationalStatus in setOf("OPEN", "TEMPORARILY_CLOSED", "UNKNOWN") &&
                    destination.regionCode in snapshot.regions.map { it.code } &&
                    destination.categoryCode in snapshot.categories.map { it.code } &&
                    destination.createdAt.isNotBlank() && destination.updatedAt.isNotBlank() &&
                    destination.fasilitas.none(String::isBlank) &&
                    (destination.featuredOrder == null || destination.featuredOrder > 0) &&
                    ((destination.latitude == null && destination.longitude == null) ||
                        destination.geoPoint?.isValid == true)
            } && snapshot.destinations.map { it.id }.toSet().size == snapshot.destinations.size

    private fun validReferences(values: List<RemoteReferenceDto>): Boolean =
        values.isNotEmpty() && values.all { it.code.isNotBlank() && it.name.isNotBlank() && it.slug.isNotBlank() } &&
            values.all { it.displayOrder > 0 } &&
            values.map { it.code }.toSet().size == values.size &&
            values.map { it.name }.toSet().size == values.size &&
            values.map { it.slug }.toSet().size == values.size &&
            values.map { it.displayOrder }.toSet().size == values.size

    private fun String.toCanonicalUuid(): String? = runCatching {
        UUID.fromString(this).toString().takeIf { it.equals(this, ignoreCase = true) }?.lowercase()
    }.getOrNull()
}
