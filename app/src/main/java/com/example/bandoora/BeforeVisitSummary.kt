package com.example.bandoora

data class BeforeVisitSummary(
    val location: String,
    val admissionPrice: String,
    val operatingStatus: String,
    val openingHours: String,
    val facilities: List<String>
)

/** Formats only supplied destination data and explicit missing-data copy; it never invents details. */
object BeforeVisitSummaryPolicy {
    private const val UNKNOWN_ADDRESS = "Alamat lengkap belum ditambahkan."
    private const val UNKNOWN_PRICE = "Nominal tiket belum dikonfirmasi oleh Admin."
    private const val UNKNOWN_HOURS = "Belum diisi oleh Admin"
    private const val UNKNOWN_STATUS = "Belum diatur oleh Admin"

    fun from(destination: Destination): BeforeVisitSummary {
        val address = meaningful(destination.address) ?: meaningful(destination.alamat, UNKNOWN_ADDRESS)
        val region = destination.wilayah.trim().takeIf(String::isNotEmpty)
        val location = when {
            address == null && region == null -> "Lokasi belum ditambahkan oleh Admin."
            address == null -> region!!
            region == null || address.contains(region, ignoreCase = true) -> address
            else -> "$address, $region"
        }

        val priceInformation = meaningful(destination.priceInformation)
            ?: meaningful(destination.informasiHarga, UNKNOWN_PRICE)
        val price = when {
            destination.priceType == "FREE" || destination.harga.equals("Gratis", ignoreCase = true) -> "Gratis"
            destination.priceType == "PAID" || destination.harga.equals("Berbayar", ignoreCase = true) ->
                priceInformation ?: "Berbayar; nominal belum dikonfirmasi oleh Admin."
            else -> priceInformation ?: "Informasi harga belum dikonfirmasi oleh Admin."
        }

        val status = when (destination.operationalStatus) {
            "OPEN" -> "Buka"
            "TEMPORARILY_CLOSED" -> "Tutup sementara"
            else -> meaningful(destination.statusOperasional, UNKNOWN_STATUS)
                ?: "Status operasional belum diatur oleh Admin."
        }
        val hours = meaningful(destination.operatingHours)
            ?: meaningful(destination.jamOperasional, UNKNOWN_HOURS)
            ?: "Jam operasional belum diisi oleh Admin."

        return BeforeVisitSummary(
            location = location,
            admissionPrice = price,
            operatingStatus = status,
            openingHours = hours,
            facilities = destination.fasilitas.map(String::trim).filter(String::isNotEmpty)
        )
    }

    private fun meaningful(value: String?, sentinel: String? = null): String? = value?.trim()
        ?.takeIf { it.isNotEmpty() && (sentinel == null || !it.equals(sentinel, ignoreCase = true)) }
}
