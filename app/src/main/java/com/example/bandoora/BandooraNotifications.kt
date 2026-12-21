package com.example.bandoora

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.RemoteMessage
import io.github.jan.supabase.postgrest.rpc
import io.github.jan.supabase.postgrest.postgrest
import io.github.jan.supabase.auth.auth
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.UUID

object PushNotificationManager {
    private const val PREFS = "bandoora_push_preferences"
    private const val INSTALLATION = "installation_id"
    private const val TOKEN = "pending_token"
    private const val ENABLED_PREFIX = "enabled_"
    private const val FIRST_HOME_PERMISSION_ATTEMPTED = "first_home_permission_attempted_v1"
    // Channel importance is immutable once created, so use a new version when
    // upgrading the default from DEFAULT to HIGH. The previous channel remains
    // installed and its user-controlled settings are not deleted or rewritten.
    const val CHANNEL_ID = "bandoora_public_updates_v2"

    fun enabled(context: Context): Boolean = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        .getBoolean(ENABLED_PREFIX + ownerKey(context), false)

    fun setEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(ENABLED_PREFIX + ownerKey(context), enabled).apply()
    }

    fun hasOwnerPreference(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).contains(ENABLED_PREFIX + ownerKey(context))

    fun firstHomePermissionAttempted(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(FIRST_HOME_PERMISSION_ATTEMPTED, false)

    fun markFirstHomePermissionHandled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(FIRST_HOME_PERMISSION_ATTEMPTED, true).commit()

    /** Atomically consumes the single automatic first-Home prompt opportunity. */
    fun claimFirstHomePermissionPrompt(context: Context): Boolean {
        val preferences = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        synchronized(preferences) {
            if (preferences.getBoolean(FIRST_HOME_PERMISSION_ATTEMPTED, false)) return false
            return preferences.edit().putBoolean(FIRST_HOME_PERMISSION_ATTEMPTED, true).commit()
        }
    }

    fun recordToken(context: Context, token: String) {
        if (token.isBlank() || token.length > 4096) return
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(TOKEN, token).apply()
    }

    fun requestTokenAndSync(context: Context, onResult: ((Boolean) -> Unit)? = null) {
        FirebaseMessaging.getInstance().token.addOnSuccessListener { token ->
            recordToken(context.applicationContext, token)
            CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                val result = sync(context, token, enabled(context))
                if (onResult != null) android.os.Handler(android.os.Looper.getMainLooper()).post { onResult(result) }
            }
        }.addOnFailureListener {
            onResult?.let { callback -> android.os.Handler(android.os.Looper.getMainLooper()).post { callback(false) } }
        }
    }

    fun syncStoredSubscription(context: Context) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val token = prefs.getString(TOKEN, null) ?: return
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch { sync(context, token, enabled(context)) }
    }

    suspend fun sync(context: Context, token: String? = null, active: Boolean = enabled(context)): Boolean {
        val safeContext = context.applicationContext
        val preferences = safeContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val resolvedToken = token ?: preferences.getString(TOKEN, null) ?: return false
        val client = SupabaseClientProvider.clientOrNull() ?: return false
        val expected = UserSession.getUserId(safeContext)
        val sdkUserId = try {
            client.auth.awaitInitialization()
            client.auth.currentSessionOrNull()?.user?.id
        } catch (_: Exception) { return false }
        if (UserSession.isAdmin(safeContext)) {
            if (sdkUserId != expected) return false
            return deactivate(safeContext, resolvedToken)
        }
        if (UserSession.isUser(safeContext) && (sdkUserId == null || sdkUserId != expected)) return false
        if (!UserSession.isUser(safeContext) && sdkUserId != null) return false
        return runCatching {
            val state = client.postgrest.rpc("set_notification_push_subscription", buildJsonObject {
                put("p_installation_id", installationId(safeContext))
                put("p_fcm_token", resolvedToken)
                put("p_push_enabled", active)
            }).decodeAs<String>()
            state == if (active) "ENABLED" else "DISABLED"
        }.getOrDefault(false)
    }

    private suspend fun deactivate(context: Context, token: String): Boolean {
        val client = SupabaseClientProvider.clientOrNull() ?: return false
        return runCatching {
            val state = client.postgrest.rpc("set_notification_push_subscription", buildJsonObject {
                put("p_installation_id", installationId(context))
                put("p_fcm_token", token)
                put("p_push_enabled", false)
            }).decodeAs<String>()
            state == "ADMIN_EXCLUDED"
        }.getOrDefault(false)
    }

    private fun installationId(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val existing = prefs.getString(INSTALLATION, null)
        if (existing != null && runCatching { UUID.fromString(existing) }.isSuccess) return existing
        val generated = UUID.randomUUID().toString()
        prefs.edit().putString(INSTALLATION, generated).commit()
        return generated
    }

    private fun ownerKey(context: Context): String = when {
        UserSession.isUser(context) -> "user_${UserSession.getUserId(context).orEmpty()}"
        UserSession.isAdmin(context) -> "admin"
        else -> "guest"
    }

    fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(CHANNEL_ID, context.getString(R.string.notification_channel_name), NotificationManager.IMPORTANCE_HIGH)
                .apply { description = context.getString(R.string.notification_channel_description) }
            context.getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    fun post(context: Context, eventId: String, destinationId: String, recipientRole: String, recipientId: String, title: String, message: String) {
        if (runCatching { UUID.fromString(eventId) }.isFailure || runCatching { UUID.fromString(destinationId) }.isFailure) return
        if (Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        if (UserSession.isAdmin(context) || !enabled(context)) return
        val recipientMatches = when (recipientRole) {
            "USER" -> UserSession.isUser(context) && UserSession.getUserId(context) == recipientId
            "GUEST" -> !UserSession.isLoggedIn(context) && recipientId.isEmpty()
            else -> false
        }
        if (!recipientMatches) return
        if (!NotificationDeliveryDeduper.accept(context, eventId)) return
        ensureChannel(context)
        val intent = Intent(context, NotificationActivity::class.java).apply {
            putExtra(NotificationActivity.EXTRA_EVENT_ID, eventId)
            putExtra(NotificationActivity.EXTRA_DESTINATION_ID, destinationId)
            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val pending = PendingIntent.getActivity(context, eventId.hashCode(), intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_event)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentTitle(title.take(80))
            .setContentText(message.take(180))
            .setStyle(NotificationCompat.BigTextStyle().bigText(message.take(240)))
            .setContentIntent(pending).setAutoCancel(true).setOnlyAlertOnce(true)
            .build()
        runCatching { NotificationManagerCompat.from(context).notify(eventId.hashCode(), notification) }
    }
}

private object NotificationDeliveryDeduper {
    private const val PREFS = "bandoora_notification_delivery"
    private const val KEY = "shown_v1"
    @Synchronized fun accept(context: Context, id: String): Boolean {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val ids = prefs.getString(KEY, null).orEmpty().split('|').filter(String::isNotBlank).toMutableList()
        if (id in ids) return false
        ids += id
        while (ids.size > 200) ids.removeAt(0)
        return prefs.edit().putString(KEY, ids.joinToString("|")).commit()
    }
}

class BandooraFirebaseMessagingService : FirebaseMessagingService() {
    override fun onNewToken(token: String) {
        PushNotificationManager.recordToken(applicationContext, token)
        if (PushNotificationManager.enabled(applicationContext)) {
            CoroutineScope(SupervisorJob() + Dispatchers.IO).launch { PushNotificationManager.sync(applicationContext, token, true) }
        }
    }

    override fun onMessageReceived(message: RemoteMessage) {
        val data = message.data
        PushNotificationManager.post(
            applicationContext,
            data["event_id"].orEmpty(),
            data["destination_id"].orEmpty(),
            data["recipient_role"].orEmpty(),
            data["recipient_id"].orEmpty(),
            data["title"].orEmpty(),
            data["message"].orEmpty()
        )
    }
}
