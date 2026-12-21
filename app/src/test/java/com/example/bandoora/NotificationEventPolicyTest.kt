package com.example.bandoora

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationEventPolicyTest {
    private val event = NotificationEvent(
        id = "10000000-0000-4000-8000-000000000001",
        eventType = NotificationEventPolicy.FIRST_PUBLISHED,
        destinationId = "10000000-0000-4000-8000-000000000002",
        title = "Destinasi baru di Bandoora",
        message = "Temukan destinasi terbaru di Bandoora.",
        createdAt = "2026-12-19T00:00:00Z"
    )

    @Test fun acceptsOnlyServerDefinedSafeEventCopy() {
        assertTrue(NotificationEventPolicy.isValid(event))
        assertFalse(NotificationEventPolicy.isValid(event.copy(title = "Private destination")))
        assertFalse(NotificationEventPolicy.isValid(event.copy(eventType = "ARBITRARY")))
        assertFalse(NotificationEventPolicy.isValid(event.copy(destinationId = "bucket/private/path")))
    }

    @Test fun localReadStateOwnerIsIsolatedByUserAndGuest() {
        val userA = NotificationEventPolicy.localOwnerKey("USER", "10000000-0000-4000-8000-000000000001")
        val userB = NotificationEventPolicy.localOwnerKey("USER", "10000000-0000-4000-8000-000000000002")
        assertTrue(userA != userB)
        assertEquals("guest", NotificationEventPolicy.localOwnerKey(null, null))
        assertTrue(userA != NotificationEventPolicy.localOwnerKey(null, null))
        assertEquals("admin_read_only", NotificationEventPolicy.localOwnerKey("ADMIN", "10000000-0000-4000-8000-000000000003"))
    }

    @Test fun unreadBadgeIsHiddenThenBoundedAtNinetyNine() {
        assertNull(NotificationEventPolicy.badgeLabel(0))
        assertEquals("1", NotificationEventPolicy.badgeLabel(1))
        assertEquals("99", NotificationEventPolicy.badgeLabel(99))
        assertEquals("99+", NotificationEventPolicy.badgeLabel(100))
    }
}
