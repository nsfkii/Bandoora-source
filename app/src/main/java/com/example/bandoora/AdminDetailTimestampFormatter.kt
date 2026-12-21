package com.example.bandoora

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

object AdminDetailTimestampFormatter {
    private val jakarta = ZoneId.of("Asia/Jakarta")
    private val displayFormat = DateTimeFormatter.ofPattern("d MMMM yyyy, HH:mm 'WIB'", Locale("id", "ID"))

    fun format(value: String?): String {
        val instant = value?.trim()?.takeIf(String::isNotEmpty)
            ?.let { runCatching { Instant.parse(it) }.getOrNull() }
            ?: return "Tidak tersedia"
        return displayFormat.format(instant.atZone(jakarta))
    }

    /** Only the first colon on each line separates a label from its value. */
    fun labelRangesBeforeFirstColonPerLine(value: String): List<IntRange> {
        val ranges = mutableListOf<IntRange>()
        var lineStart = 0
        while (lineStart < value.length) {
            val lineEnd = value.indexOf('\n', lineStart).let { if (it < 0) value.length else it }
            val colon = value.indexOf(':', lineStart).takeIf { it in lineStart until lineEnd }
            if (colon != null && colon > lineStart) ranges += lineStart until colon
            lineStart = lineEnd + 1
        }
        return ranges
    }
}
