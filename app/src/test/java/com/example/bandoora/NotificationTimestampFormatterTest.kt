package com.example.bandoora

import java.time.ZoneId
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NotificationTimestampFormatterTest {
    private val jakarta = ZoneId.of("Asia/Jakarta")
    private val indonesia = Locale("id", "ID")

    @Test fun formatsServerInstantInIndonesianDeviceTimeZone() {
        assertEquals(
            "19 Des 2026, 15:23",
            NotificationTimestampFormatter.format("2026-12-19T08:23:35Z", jakarta, indonesia)
        )
    }

    @Test fun safelyRejectsMissingMalformedAndUnsupportedTimestamps() {
        assertNull(NotificationTimestampFormatter.format(null, jakarta, indonesia))
        assertNull(NotificationTimestampFormatter.format("  ", jakarta, indonesia))
        assertNull(NotificationTimestampFormatter.format("not-a-timestamp", jakarta, indonesia))
        assertNull(NotificationTimestampFormatter.format("2026-12-19T08:23:35", jakarta, indonesia))
    }

    @Test fun acceptsOffsetTimestampAndConvertsItToDeviceZone() {
        assertEquals(
            "19 Des 2026, 15:23",
            NotificationTimestampFormatter.format("2026-12-19T10:23:35+02:00", jakarta, indonesia)
        )
    }
}
