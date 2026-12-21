package com.example.bandoora

import java.util.UUID

/**
 * Pure ownership, merge, and retry-intent rules used by USER cloud-favorites synchronization.
 * Persistence and Supabase requests remain in FavoriteRepository and FavoriteCloudSyncRepository.
 */
object FavoriteCloudSyncPolicy {
    data class Outbox(val uploads: Set<String>, val removals: Set<String>)
    data class SyncPlan(
        val authorized: Boolean,
        /** Local entries are returned unchanged so callers cannot accidentally discard them. */
        val preservedLocalIds: Set<String>,
        /** Only idempotent INSERT candidates; never inferred cloud deletions. */
        val uploadIds: Set<String>,
        /** Safe additive import from the RLS-filtered cloud read. */
        val importIds: Set<String>,
        val unsupportedLocalValues: Set<String>,
        /** A legacy-to-cloud marker may be written only after this exact readback. */
        val migrationMarkerEligible: Boolean
    )

    data class GuestMergePlan(
        val authorized: Boolean,
        val confirmationRequired: Boolean,
        val confirmed: Boolean,
        /** Guest source remains intact, including after a successful upload. */
        val preservedGuestIds: Set<String>,
        val preservedUserLocalIds: Set<String>,
        val duplicateIds: Set<String>,
        val uploadIds: Set<String>,
        val unsupportedGuestValues: Set<String>
    )

    fun planUserSync(
        localOwnerId: String,
        verifiedAuthUserId: String?,
        verifiedRole: String?,
        localIds: Set<String>,
        visibleCloudIds: Set<String>,
        verifiedCloudReadbackIds: Set<String>? = null
    ): SyncPlan {
        val authorized = isVerifiedUser(localOwnerId, verifiedAuthUserId, verifiedRole)
        val validLocal = localIds.filterTo(mutableSetOf(), ::isUuid)
        val validCloud = visibleCloudIds.filterTo(mutableSetOf(), ::isUuid)
        val unsupported = localIds - validLocal
        val readbackContainsLocal = authorized && verifiedCloudReadbackIds != null &&
            validLocal.all { it in verifiedCloudReadbackIds }
        return SyncPlan(
            authorized = authorized,
            preservedLocalIds = localIds.toSet(),
            uploadIds = if (authorized) validLocal - validCloud else emptySet(),
            importIds = if (authorized) validCloud - validLocal else emptySet(),
            unsupportedLocalValues = unsupported,
            migrationMarkerEligible = readbackContainsLocal
        )
    }

    fun planGuestMerge(
        localOwnerId: String,
        verifiedAuthUserId: String?,
        verifiedRole: String?,
        guestIds: Set<String>,
        userLocalIds: Set<String>,
        visibleCloudIds: Set<String>,
        userConfirmed: Boolean
    ): GuestMergePlan {
        val authorized = isVerifiedUser(localOwnerId, verifiedAuthUserId, verifiedRole)
        val validGuest = guestIds.filterTo(mutableSetOf(), ::isUuid)
        val validUser = userLocalIds.filterTo(mutableSetOf(), ::isUuid)
        val validCloud = visibleCloudIds.filterTo(mutableSetOf(), ::isUuid)
        val duplicates = validGuest.intersect(validUser + validCloud)
        val candidates = validGuest - validCloud
        return GuestMergePlan(
            authorized = authorized,
            confirmationRequired = true,
            confirmed = authorized && userConfirmed,
            preservedGuestIds = guestIds.toSet(),
            preservedUserLocalIds = userLocalIds.toSet(),
            duplicateIds = duplicates,
            uploadIds = if (authorized && userConfirmed) candidates else emptySet(),
            unsupportedGuestValues = guestIds - validGuest
        )
    }

    fun isVerifiedUser(localOwnerId: String, verifiedAuthUserId: String?, verifiedRole: String?): Boolean =
        verifiedRole == "USER" && isUuid(localOwnerId) && isUuid(verifiedAuthUserId) &&
            localOwnerId.equals(verifiedAuthUserId, ignoreCase = true)

    fun recordAdd(outbox: Outbox, destinationId: String): Outbox = Outbox(
        uploads = outbox.uploads + destinationId,
        removals = outbox.removals - destinationId
    )

    fun recordRemoval(outbox: Outbox, destinationId: String): Outbox = Outbox(
        uploads = outbox.uploads - destinationId,
        removals = outbox.removals + destinationId
    )

    fun acknowledgeUploads(outbox: Outbox, verifiedReadbackIds: Set<String>): Outbox = outbox.copy(
        uploads = outbox.uploads - verifiedReadbackIds
    )

    fun acknowledgeRemoval(outbox: Outbox, destinationId: String, rpcResponded: Boolean): Outbox =
        if (rpcResponded) outbox.copy(removals = outbox.removals - destinationId) else outbox

    private fun isUuid(value: String?): Boolean = value != null && runCatching {
        UUID.fromString(value).toString().equals(value, ignoreCase = true)
    }.getOrDefault(false)
}
