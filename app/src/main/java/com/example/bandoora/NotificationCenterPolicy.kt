package com.example.bandoora

/** Pure policies shared by the Notification Center and synthetic JVM tests. */
internal object NotificationCenterPolicy {
    enum class IconKind { DESTINATION, FEATURED, GENERIC }
    data class Row(val event: NotificationEvent, val isRead: Boolean)

    fun iconForEventType(eventType: String): IconKind = when (eventType) {
        NotificationEventPolicy.FIRST_PUBLISHED -> IconKind.DESTINATION
        NotificationEventPolicy.FEATURED_ADDED -> IconKind.FEATURED
        else -> IconKind.GENERIC
    }

    fun validatedNewestFirst(events: List<NotificationEvent>): List<NotificationEvent>? {
        val bounded = events.take(NotificationEventPolicy.MAX_FEED_ITEMS)
        if (bounded.any { !NotificationEventPolicy.isValid(it) } ||
            bounded.map { it.id }.toSet().size != bounded.size
        ) return null
        return bounded.sortedByDescending { it.createdAt }
    }

    fun rows(events: List<NotificationEvent>, readIds: Set<String>, readOnly: Boolean = false): List<Row> =
        events.map { Row(it, readOnly || it.id in readIds) }

    fun unreadCount(events: List<NotificationEvent>, readIds: Set<String>, readOnly: Boolean = false): Int =
        if (readOnly) 0 else events.count { it.id !in readIds }

    fun markRead(readIds: Collection<String>, eventId: String): List<String>? {
        if (runCatching { java.util.UUID.fromString(eventId) }.isFailure) return null
        return (readIds.filter { it != eventId } + eventId).takeLast(NotificationEventPolicy.MAX_READ_IDS)
    }

    fun markAllRead(readIds: Collection<String>, events: List<NotificationEvent>): List<String> {
        val merged = LinkedHashSet(readIds)
        events.asSequence().map { it.id }
            .filter { runCatching { java.util.UUID.fromString(it) }.isSuccess }
            .forEach { merged.remove(it); merged.add(it) }
        return merged.toList().takeLast(NotificationEventPolicy.MAX_READ_IDS)
    }

    fun canNavigateTo(destinationId: String, currentlyPublicDestinationIds: Set<String>): Boolean =
        runCatching { java.util.UUID.fromString(destinationId) }.isSuccess &&
            destinationId in currentlyPublicDestinationIds
}
