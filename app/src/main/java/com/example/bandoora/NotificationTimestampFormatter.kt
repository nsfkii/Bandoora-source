package com.example.bandoora

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Formats server instants in Indonesian using the device's current time zone. */
internal object NotificationTimestampFormatter {
    fun format(
        value: String?,
        zoneId: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale("id", "ID")
    ): String? {
        if (value.isNullOrBlank()) return null
        val instant = runCatching { Instant.parse(value.trim()) }.getOrNull() ?: return null
        val formatter = DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm", locale).withZone(zoneId)
        return runCatching { formatter.format(instant) }.getOrNull()
    }
}
