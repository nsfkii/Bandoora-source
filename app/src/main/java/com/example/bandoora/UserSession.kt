package com.example.bandoora

import android.content.Context
import java.util.UUID

/** Non-secret presentation cache. A cold start clears it and AuthRepository re-verifies it via RLS. */
object UserSession {
    private const val PREFS_NAME = "bandoora_session"
    private const val KEY_ID = "user_id"
    private const val KEY_NAME = "user_name"
    private const val KEY_EMAIL = "user_email"
    private const val KEY_ROLE = "user_role"
    private const val KEY_ADMIN_PREVIEW_USER_ID = "admin_public_preview_user_id"

    fun saveVerifiedIdentity(context: Context, identity: VerifiedIdentity) {
        require(runCatching { UUID.fromString(identity.id) }.isSuccess)
        require(identity.role == "USER" || identity.role == "ADMIN")
        val preferences = getPreferences(context)
        val editor = preferences.edit()
        if (!AdminDashboardPolicy.preservePreviewForIdentity(
                preferences.getString(KEY_ID, null),
                preferences.getString(KEY_ROLE, null),
                identity
            )
        ) {
            editor.remove(KEY_ADMIN_PREVIEW_USER_ID)
        }
        editor
            .putString(KEY_ID, identity.id)
            .putString(KEY_NAME, identity.displayName)
            .putString(KEY_EMAIL, identity.email)
            .putString(KEY_ROLE, identity.role)
            .apply()
    }

    fun getUserId(context: Context): String? = getPreferences(context).getString(KEY_ID, null)
    fun getName(context: Context): String? = getPreferences(context).getString(KEY_NAME, null)
    fun getEmail(context: Context): String? = getPreferences(context).getString(KEY_EMAIL, null)
    fun getRole(context: Context): String? = getPreferences(context).getString(KEY_ROLE, null)

    fun isLoggedIn(context: Context): Boolean =
        runCatching { UUID.fromString(getUserId(context)) }.isSuccess &&
            getRole(context) in setOf("USER", "ADMIN")

    /** UI presentation only; backend authorization always comes from the current Supabase JWT/RLS. */
    fun isAdmin(context: Context): Boolean = isLoggedIn(context) && getRole(context) == "ADMIN"
    fun isUser(context: Context): Boolean = isLoggedIn(context) && getRole(context) == "USER"

    /** Navigation state only; it never grants Admin access and is bound to the verified Admin UUID. */
    fun beginAdminPublicPreview(context: Context, verifiedIdentity: VerifiedIdentity): Boolean {
        if (verifiedIdentity.role != "ADMIN" || verifiedIdentity.id != getUserId(context) || !isAdmin(context)) return false
        getPreferences(context).edit().putString(KEY_ADMIN_PREVIEW_USER_ID, verifiedIdentity.id).apply()
        return true
    }

    fun isAdminPublicPreviewActive(context: Context): Boolean = AdminDashboardPolicy.isPreviewActive(
        getRole(context), getUserId(context), getPreferences(context).getString(KEY_ADMIN_PREVIEW_USER_ID, null)
    )

    fun adminPreviewReturnLanding(context: Context): AdminDashboardPolicy.Landing =
        AdminDashboardPolicy.previewReturnLanding(
            getRole(context), getUserId(context), getPreferences(context).getString(KEY_ADMIN_PREVIEW_USER_ID, null)
        )

    fun clearAdminPublicPreview(context: Context) {
        getPreferences(context).edit().remove(KEY_ADMIN_PREVIEW_USER_ID).apply()
    }

    fun clearSession(context: Context) {
        getPreferences(context).edit()
            .remove(KEY_ID)
            .remove(KEY_NAME)
            .remove(KEY_EMAIL)
            .remove(KEY_ROLE)
            .remove(KEY_ADMIN_PREVIEW_USER_ID)
            .apply()
    }

    private fun getPreferences(context: Context) =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
}
