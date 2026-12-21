package com.example.bandoora

import java.net.URI

data class SupabaseSettings(
    val projectUrl: String,
    val publishableKey: String
)

object SupabaseConfiguration {
    fun validate(projectUrl: String, publishableKey: String): SupabaseSettings? {
        val url = projectUrl.trim()
        val key = publishableKey.trim()
        if (url.isEmpty() ||
            key.startsWith("sb_secret_", ignoreCase = true) ||
            key.startsWith("eyJ") ||
            key.contains("service_role", ignoreCase = true) ||
            !key.matches(Regex("^sb_publishable_[A-Za-z0-9_-]+$"))
        ) return null

        val uri = runCatching { URI(url) }.getOrNull() ?: return null
        if (uri.scheme != "https" || uri.userInfo != null || uri.query != null || uri.fragment != null) return null
        if (uri.host.isNullOrBlank() || !uri.host.endsWith(".supabase.co", ignoreCase = true)) return null
        if (uri.path.isNotEmpty() && uri.path != "/") return null
        if (uri.port != -1 && uri.port != 443) return null

        return SupabaseSettings(projectUrl = url.trimEnd('/'), publishableKey = key)
    }
}
