package com.example.bandoora

import java.util.UUID

data class ServerProfileIdentity(val userId: String, val displayName: String?)
data class ServerRoleIdentity(val userId: String, val role: String)

object AuthIdentityPolicy {
    fun verify(
        authUserId: String?,
        authEmail: String?,
        expectedEmail: String,
        profiles: List<ServerProfileIdentity>,
        roles: List<ServerRoleIdentity>
    ): VerifiedIdentity? {
        val id = authUserId?.takeIf { runCatching { UUID.fromString(it) }.isSuccess } ?: return null
        if (authEmail.isNullOrBlank() || !authEmail.equals(expectedEmail, ignoreCase = true)) return null
        val profile = profiles.singleOrNull()?.takeIf { it.userId == id } ?: return null
        val role = roles.singleOrNull()?.takeIf { it.userId == id }?.role ?: return null
        if (role != "USER" && role != "ADMIN") return null
        return VerifiedIdentity(
            id = id,
            displayName = profile.displayName?.trim().orEmpty().ifBlank { "Pengguna Bandoora" },
            email = authEmail,
            role = role
        )
    }

    fun signupRequiresConfirmation(hasAuthenticatedSession: Boolean): Boolean = !hasAuthenticatedSession
}
