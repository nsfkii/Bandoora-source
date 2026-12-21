package com.example.bandoora

import android.content.Context
import org.json.JSONArray
import java.util.Locale
import java.util.UUID

object RecentSearchPolicy {
    const val LIMIT = 8
    const val MAX_QUERY_LENGTH = 80

    fun scopeKey(role: String?, userId: String?): String {
        val canonicalId = userId?.let { runCatching { UUID.fromString(it).toString() }.getOrNull() }
        val canonicalRole = role?.takeIf { it == "USER" || it == "ADMIN" }
        return if (canonicalRole != null && canonicalId != null) "${canonicalRole.lowercase(Locale.ROOT)}_$canonicalId" else "guest"
    }

    fun add(existing: List<String>, query: String): List<String> {
        val value = committedQuery(query) ?: return cleanList(existing)
        val normalized = value.lowercase(Locale.ROOT)
        return (listOf(value) + cleanList(existing).filterNot { it.lowercase(Locale.ROOT) == normalized })
            .take(LIMIT)
    }

    fun cleanList(values: List<String>): List<String> {
        val result = mutableListOf<String>()
        values.forEach { raw ->
            val value = committedQuery(raw) ?: return@forEach
            if (result.none { it.equals(value, ignoreCase = true) }) result += value
        }
        return result.take(LIMIT)
    }

    fun committedQuery(value: String): String? = value.trim().replace(Regex("\\s+"), " ")
        .take(MAX_QUERY_LENGTH).trim().takeIf { it.isNotEmpty() }
}

/** A committed search records only nonblank input, then routes the same normalized query. */
object RecentSearchSubmission {
    fun submit(query: String, record: (String) -> Unit, navigate: (String) -> Unit) {
        val committed = RecentSearchPolicy.committedQuery(query)
        if (committed != null) record(committed)
        navigate(committed.orEmpty())
    }
}

/** Local, role-scoped search history. It never syncs to Supabase or affects catalog visibility. */
object RecentSearchRepository {
    private const val PREFS_NAME = "bandoora_recent_searches"
    private const val KEY_PREFIX = "queries_"

    fun recent(context: Context): List<String> = read(context, currentScope(context))

    fun record(context: Context, query: String) {
        val committed = RecentSearchPolicy.committedQuery(query) ?: return
        val scope = currentScope(context)
        val updated = RecentSearchPolicy.add(read(context, scope), committed)
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString(KEY_PREFIX + scope, JSONArray(updated).toString())
            .apply()
    }

    fun clearCurrent(context: Context) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .remove(KEY_PREFIX + currentScope(context))
            .apply()
    }

    private fun currentScope(context: Context): String = RecentSearchPolicy.scopeKey(
        UserSession.getRole(context), UserSession.getUserId(context)
    )

    private fun read(context: Context, scope: String): List<String> {
        val raw = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_PREFIX + scope, null) ?: return emptyList()
        return runCatching {
            val json = JSONArray(raw)
            RecentSearchPolicy.cleanList(List(json.length()) { index -> json.optString(index) })
        }.getOrDefault(emptyList())
    }
}
