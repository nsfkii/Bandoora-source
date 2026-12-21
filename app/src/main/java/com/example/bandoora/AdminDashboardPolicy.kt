package com.example.bandoora

/** Pure presentation policy; server-verified identity and RLS remain the authorization boundary. */
object AdminDashboardPolicy {
    enum class Landing { PUBLIC_HOME, ADMIN_DASHBOARD }
    enum class Tab { DASHBOARD, DESTINATIONS, FEATURED, ACCOUNT }

    fun landingForVerifiedRole(role: String?): Landing =
        if (role == "ADMIN") Landing.ADMIN_DASHBOARD else Landing.PUBLIC_HOME

    fun mayEnterAdmin(role: String?): Boolean = role == "ADMIN"

    fun isPreviewActive(role: String?, currentUserId: String?, previewUserId: String?): Boolean =
        role == "ADMIN" && !currentUserId.isNullOrBlank() && currentUserId == previewUserId

    fun previewReturnLanding(role: String?, currentUserId: String?, previewUserId: String?): Landing =
        if (isPreviewActive(role, currentUserId, previewUserId)) Landing.ADMIN_DASHBOARD else Landing.PUBLIC_HOME

    fun preservePreviewForIdentity(
        oldUserId: String?,
        oldRole: String?,
        newIdentity: VerifiedIdentity
    ): Boolean = isPreviewActive(oldRole, oldUserId, newIdentity.id) && newIdentity.role == "ADMIN"

    fun archivedCountLabel(count: Int): String = "Diarsipkan: ${count.coerceAtLeast(0)}"

    fun selectedTab(active: String, tab: Tab): Boolean = active == tab.name

    const val clearAdminTaskOnLogout = true

    data class Statistics(
        val total: Int,
        val published: Int,
        val draft: Int,
        val hidden: Int,
        val archived: Int,
        val other: Int
    )

    fun statistics(statuses: List<String>): Statistics {
        val normalized = statuses.map(String::uppercase)
        return Statistics(
            total = normalized.size,
            published = normalized.count { it == "PUBLISHED" },
            draft = normalized.count { it == "DRAFT" },
            hidden = normalized.count { it == "HIDDEN" },
            archived = normalized.count { it == "ARCHIVED" },
            other = normalized.count { it !in setOf("PUBLISHED", "DRAFT", "HIDDEN", "ARCHIVED") }
        )
    }

    enum class ContentState { LOADING, READY, EMPTY, ERROR }

    fun contentState(loading: Boolean, failed: Boolean, total: Int): ContentState = when {
        loading -> ContentState.LOADING
        failed -> ContentState.ERROR
        total == 0 -> ContentState.EMPTY
        else -> ContentState.READY
    }
}
