package com.example.bandoora

import org.junit.Assert.assertEquals
import org.junit.Test

class BeforeVisitSummaryPolicyTest {
    @Test fun unknownVisitorDataUsesHonestAdminMissingCopy() {
        val summary = BeforeVisitSummaryPolicy.from(destination())
        assertEquals("Kota Bandung", summary.location)
        assertEquals("Berbayar; nominal belum dikonfirmasi oleh Admin.", summary.admissionPrice)
        assertEquals("Status operasional belum diatur oleh Admin.", summary.operatingStatus)
        assertEquals("Jam operasional belum diisi oleh Admin.", summary.openingHours)
        assertEquals(emptyList<String>(), summary.facilities)
    }

    @Test fun suppliedVisitorDataIsPreservedWithoutInventedDetails() {
        val summary = BeforeVisitSummaryPolicy.from(destination().copy(
            wilayah = "Kabupaten Bandung",
            address = "Jl. Ciwidey, Kabupaten Bandung",
            priceType = "PAID",
            priceInformation = "Rp 28.000 (data Admin)",
            operationalStatus = "TEMPORARILY_CLOSED",
            operatingHours = "08.00–17.00",
            fasilitas = listOf("Area parkir", "Toilet")
        ))
        assertEquals("Jl. Ciwidey, Kabupaten Bandung", summary.location)
        assertEquals("Rp 28.000 (data Admin)", summary.admissionPrice)
        assertEquals("Tutup sementara", summary.operatingStatus)
        assertEquals("08.00–17.00", summary.openingHours)
        assertEquals(listOf("Area parkir", "Toilet"), summary.facilities)
    }

    @Test fun explicitFreePriceAndOpenStatusArePresentedFromBackendValues() {
        val summary = BeforeVisitSummaryPolicy.from(destination().copy(
            harga = "Gratis", priceType = "FREE", operationalStatus = "OPEN"
        ))
        assertEquals("Gratis", summary.admissionPrice)
        assertEquals("Buka", summary.operatingStatus)
    }

    private fun destination() = Destination(
        nama = "Contoh",
        wilayah = "Kota Bandung",
        kategori = "Alam",
        harga = "Berbayar",
        alamat = "Alamat lengkap belum ditambahkan.",
        informasiHarga = "Nominal tiket belum dikonfirmasi oleh Admin.",
        statusOperasional = "Belum diatur oleh Admin",
        jamOperasional = "Belum diisi oleh Admin"
    )
}
