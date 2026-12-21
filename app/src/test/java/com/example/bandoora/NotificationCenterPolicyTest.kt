package com.example.bandoora

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationCenterPolicyTest {
    private val older = NotificationEvent(
        id = "10000000-0000-4000-8000-000000000001",
        eventType = NotificationEventPolicy.FIRST_PUBLISHED,
        destinationId = "20000000-0000-4000-8000-000000000001",
        title = "Destinasi baru di Bandoora",
        message = "Temukan destinasi terbaru di Bandoora.",
        createdAt = "2026-12-19T08:00:00Z"
    )
    private val newer = older.copy(
        id = "10000000-0000-4000-8000-000000000002",
        eventType = NotificationEventPolicy.FEATURED_ADDED,
        destinationId = "20000000-0000-4000-8000-000000000002",
        title = "Destinasi Unggulan baru",
        message = "Destinasi pilihan baru ditambahkan ke Unggulan Bandoora.",
        createdAt = "2026-12-19T09:00:00Z"
    )

    @Test fun syntheticFeedRowsRenderNewestFirstWithUnreadState() {
        val feed = NotificationCenterPolicy.validatedNewestFirst(listOf(older, newer))!!
        val rows = NotificationCenterPolicy.rows(feed, setOf(older.id))
        assertEquals(listOf(newer.id, older.id), rows.map { it.event.id })
        assertEquals(listOf(false, true), rows.map { it.isRead })
        assertEquals(1, NotificationCenterPolicy.unreadCount(feed, setOf(older.id)))
        assertEquals("1", NotificationEventPolicy.badgeLabel(NotificationCenterPolicy.unreadCount(feed, setOf(older.id))))
    }

    @Test fun markingOneAndAllReadIsRepeatSafeAndBounded() {
        val one = NotificationCenterPolicy.markRead(emptyList(), older.id)!!
        assertEquals(listOf(older.id), one)
        assertEquals(one, NotificationCenterPolicy.markRead(one, older.id))
        val all = NotificationCenterPolicy.markAllRead(one, listOf(older, newer))
        assertEquals(listOf(older.id, newer.id), all)
        assertEquals(0, NotificationCenterPolicy.unreadCount(listOf(older, newer), all.toSet()))
        assertNull(NotificationCenterPolicy.markRead(all, "bad-id"))
    }

    @Test fun guestAndUserReadNamespacesRemainIsolated() {
        val guestKey = NotificationEventPolicy.localOwnerKey(null, null)
        val userAKey = NotificationEventPolicy.localOwnerKey("USER", "30000000-0000-4000-8000-000000000001")
        val userBKey = NotificationEventPolicy.localOwnerKey("USER", "30000000-0000-4000-8000-000000000002")
        val adminKey = NotificationEventPolicy.localOwnerKey("ADMIN", "30000000-0000-4000-8000-000000000003")
        assertEquals(4, setOf(guestKey, userAKey, userBKey, adminKey).size)
        val guestRows = NotificationCenterPolicy.rows(listOf(older), setOf(older.id))
        val userRows = NotificationCenterPolicy.rows(listOf(older), emptySet())
        assertTrue(guestRows.single().isRead)
        assertFalse(userRows.single().isRead)
        assertTrue(NotificationCenterPolicy.rows(listOf(older), emptySet(), readOnly = true).single().isRead)
        assertEquals(0, NotificationCenterPolicy.unreadCount(listOf(older), emptySet(), readOnly = true))
    }

    @Test fun duplicateOrInvalidSyntheticEventsAreRejected() {
        assertNull(NotificationCenterPolicy.validatedNewestFirst(listOf(older, older)))
        assertNull(NotificationCenterPolicy.validatedNewestFirst(listOf(older.copy(title = "Private"))))
    }

    @Test fun navigationRequiresValidIdInCurrentPublicSnapshot() {
        val currentlyPublic = setOf(older.destinationId)
        assertTrue(NotificationCenterPolicy.canNavigateTo(older.destinationId, currentlyPublic))
        assertFalse(NotificationCenterPolicy.canNavigateTo(newer.destinationId, currentlyPublic))
        assertFalse(NotificationCenterPolicy.canNavigateTo("not-a-uuid", currentlyPublic))
        assertFalse(NotificationCenterPolicy.canNavigateTo(older.destinationId, emptySet()))
    }

    @Test fun eventTypesUseCocoaPresentationIconsWithSafeFallback() {
        assertEquals(
            NotificationCenterPolicy.IconKind.DESTINATION,
            NotificationCenterPolicy.iconForEventType(NotificationEventPolicy.FIRST_PUBLISHED)
        )
        assertEquals(
            NotificationCenterPolicy.IconKind.FEATURED,
            NotificationCenterPolicy.iconForEventType(NotificationEventPolicy.FEATURED_ADDED)
        )
        assertEquals(NotificationCenterPolicy.IconKind.GENERIC, NotificationCenterPolicy.iconForEventType("UNKNOWN"))
        assertEquals(NotificationCenterPolicy.IconKind.GENERIC, NotificationCenterPolicy.iconForEventType(""))
    }
}
