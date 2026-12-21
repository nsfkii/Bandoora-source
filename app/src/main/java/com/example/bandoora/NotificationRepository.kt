package com.example.bandoora

import android.content.Context
import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.postgrest.from
import io.github.jan.supabase.postgrest.query.Columns
import io.github.jan.supabase.postgrest.query.Order
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.io.IOException
import java.util.UUID

@Serializable
data class NotificationEvent(
    val id: String,
    @SerialName("event_type") val eventType: String,
    @SerialName("destination_id") val destinationId: String,
    val title: String,
    val message: String,
    @SerialName("created_at") val createdAt: String
)

sealed interface NotificationFeedRead {
    data class Ready(val events: List<NotificationEvent>, val fromCache: Boolean, val offline: Boolean) : NotificationFeedRead
    data object NotConfigured : NotificationFeedRead
    data object Failed : NotificationFeedRead
}

object NotificationEventPolicy {
    const val FIRST_PUBLISHED = "DESTINATION_PUBLISHED_FIRST"
    const val FEATURED_ADDED = "DESTINATION_FEATURED_ADDED"
    const val MAX_FEED_ITEMS = 100
    const val MAX_READ_IDS = 500

    fun isValid(event: NotificationEvent): Boolean {
        if (runCatching { UUID.fromString(event.id) }.isFailure ||
            runCatching { UUID.fromString(event.destinationId) }.isFailure ||
            event.createdAt.isBlank()
        ) return false
        return when (event.eventType) {
            FIRST_PUBLISHED -> event.title == "Destinasi baru di Bandoora" &&
                event.message == "Temukan destinasi terbaru di Bandoora."
            FEATURED_ADDED -> event.title == "Destinasi Unggulan baru" &&
                event.message == "Destinasi pilihan baru ditambahkan ke Unggulan Bandoora."
            else -> false
        }
    }

    fun localOwnerKey(role: String?, userId: String?): String = when {
        role == "USER" && runCatching { UUID.fromString(userId) }.isSuccess -> "user_$userId"
        role == "ADMIN" -> "admin_read_only"
        else -> "guest"
    }

    fun badgeLabel(count: Int): String? = when {
        count <= 0 -> null
        count > 99 -> "99+"
        else -> count.toString()
    }
}

class NotificationRepository(
    private val clientProvider: () -> SupabaseClient? = SupabaseClientProvider::clientOrNull
) {
    private val json = Json { ignoreUnknownKeys = false }

    suspend fun fetch(context: Context): NotificationFeedRead {
        val client = clientProvider() ?: return cached(context, offline = !DestinationRepository.hasValidatedInternet(context))
        return try {
            val events = client.from("notification_events").select(
                columns = Columns.raw("id,event_type,destination_id,title,message,created_at")
            ) {
                order("created_at", Order.DESCENDING)
                limit(NotificationEventPolicy.MAX_FEED_ITEMS.toLong())
            }.decodeList<NotificationEvent>()
            val valid = NotificationCenterPolicy.validatedNewestFirst(events)
                ?: return cached(context, offline = false)
            cache(context, valid)
            NotificationFeedRead.Ready(valid, fromCache = false, offline = false)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: IOException) {
            cached(context, offline = true)
        } catch (_: SerializationException) {
            cached(context, offline = false)
        } catch (_: Exception) {
            cached(context, offline = !DestinationRepository.hasValidatedInternet(context))
        }
    }

    private fun cache(context: Context, events: List<NotificationEvent>) {
        runCatching {
            val payload = json.encodeToString(ListSerializer(NotificationEvent.serializer()), events)
            context.getSharedPreferences(CACHE_PREFS, Context.MODE_PRIVATE)
                .edit().putString(CACHE_EVENTS, payload).apply()
        }
    }

    private fun cached(context: Context, offline: Boolean): NotificationFeedRead {
        val raw = context.getSharedPreferences(CACHE_PREFS, Context.MODE_PRIVATE).getString(CACHE_EVENTS, null)
            ?: return NotificationFeedRead.Failed
        val events = runCatching { json.decodeFromString(ListSerializer(NotificationEvent.serializer()), raw) }
            .getOrNull()?.take(NotificationEventPolicy.MAX_FEED_ITEMS)
            ?: return NotificationFeedRead.Failed
        val valid = NotificationCenterPolicy.validatedNewestFirst(events)
        if (valid == null) {
            return NotificationFeedRead.Failed
        }
        return NotificationFeedRead.Ready(valid, fromCache = true, offline = offline)
    }

    companion object {
        private const val CACHE_PREFS = "bandoora_notification_feed_cache"
        private const val CACHE_EVENTS = "events_v1"
    }
}

object NotificationReadStateStore {
    private const val PREFS = "bandoora_notification_read_state"

    fun isRead(context: Context, eventId: String): Boolean =
        eventId in readIds(context)

    fun markRead(context: Context, eventId: String): Boolean {
        if (isAdminReadOnlyPreview(context) || runCatching { UUID.fromString(eventId) }.isFailure) return false
        val preferences = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        synchronized(preferences) {
            val values = NotificationCenterPolicy.markRead(
                readOrdered(preferences.getString(key(context), null)), eventId
            ) ?: return false
            return preferences.edit().putString(key(context), Json.encodeToString(values)).commit()
        }
    }

    fun markAllRead(context: Context, events: List<NotificationEvent>): Boolean {
        if (isAdminReadOnlyPreview(context)) return false
        val preferences = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        synchronized(preferences) {
            val values = NotificationCenterPolicy.markAllRead(
                readOrdered(preferences.getString(key(context), null)), events
            )
            return preferences.edit().putString(key(context), Json.encodeToString(values)).commit()
        }
    }

    fun unreadCount(context: Context, events: List<NotificationEvent>): Int =
        NotificationCenterPolicy.unreadCount(events, readIds(context), isAdminReadOnlyPreview(context))

    fun readIds(context: Context): Set<String> =
        if (isAdminReadOnlyPreview(context)) emptySet() else readOrdered(
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(key(context), null)
        ).toSet()

    private fun key(context: Context): String = NotificationEventPolicy.localOwnerKey(
        UserSession.getRole(context), UserSession.getUserId(context)
    )

    private fun isAdminReadOnlyPreview(context: Context): Boolean =
        UserSession.isAdmin(context)

    private fun readOrdered(raw: String?): LinkedHashSet<String> {
        val values = runCatching { Json.decodeFromString(ListSerializer(String.serializer()), raw.orEmpty()) }
            .getOrNull().orEmpty().filter { runCatching { UUID.fromString(it) }.isSuccess }
        return LinkedHashSet(values.takeLast(NotificationEventPolicy.MAX_READ_IDS))
    }
}
