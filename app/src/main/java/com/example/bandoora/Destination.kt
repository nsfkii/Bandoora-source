package com.example.bandoora

import kotlinx.serialization.Serializable

/** Public destination snapshot. UUID is the identity; labels remain mutable presentation data. */
@Serializable
data class Destination(
    val nama: String,
    val wilayah: String,
    val kategori: String,
    val harga: String,
    val deskripsi: String = "Deskripsi destinasi belum ditambahkan.",
    val alamat: String = "Alamat lengkap belum ditambahkan.",
    val informasiHarga: String = "Nominal tiket belum dikonfirmasi oleh Admin.",
    val fasilitas: List<String> = emptyList(),
    val jamOperasional: String = "Belum diisi oleh Admin",
    val statusOperasional: String = "Belum diatur oleh Admin",
    val statusPublikasi: Boolean = true,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val id: String = "",
    val slug: String = "",
    val regionCode: String = "",
    val categoryCode: String = "",
    val shortDescription: String? = null,
    val fullDescription: String? = null,
    val address: String? = null,
    val priceType: String = "PAID",
    val priceInformation: String? = null,
    val operatingHours: String? = null,
    val operationalStatus: String = "UNKNOWN",
    val publicationStatus: String = "PUBLISHED",
    val featuredOrder: Int? = null,
    val createdAt: String = "",
    val updatedAt: String = ""
)
