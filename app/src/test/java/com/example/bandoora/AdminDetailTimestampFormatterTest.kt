package com.example.bandoora

import org.junit.Assert.assertEquals
import org.junit.Test

class AdminDetailTimestampFormatterTest {
    @Test fun formatsBackendInstantAsReadableIndonesianWibTime() {
        assertEquals(
            "16 Desember 2026, 11:56 WIB",
            AdminDetailTimestampFormatter.format("2026-12-16T04:56:20.508586+00:00")
        )
    }

    @Test fun missingOrInvalidTimestampUsesSafeFallback() {
        assertEquals("Tidak tersedia", AdminDetailTimestampFormatter.format(null))
        assertEquals("Tidak tersedia", AdminDetailTimestampFormatter.format("not-a-timestamp"))
    }

    @Test fun labelRangesIgnoreColonsInsideValuesAndTimestamps() {
        val text = "Dibuat: 16 Desember 2026, 11:56 WIB\nKoordinat: -6.9, 107.6"
        val ranges = AdminDetailTimestampFormatter.labelRangesBeforeFirstColonPerLine(text)

        assertEquals(listOf("Dibuat", "Koordinat"), ranges.map { text.substring(it.first, it.last + 1) })
    }
}
