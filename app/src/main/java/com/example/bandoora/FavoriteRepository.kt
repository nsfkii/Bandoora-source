package com.example.bandoora

import android.content.Context
import java.util.UUID

object FavoriteRepository {
    private const val PREFS_NAME = "bandoora_favorites"
    const val GUEST_ID = "guest"

    private fun legacyKey(ownerId: String) = "favorites_$ownerId"
    private fun idKey(ownerId: String) = FavoriteOwnerPolicy.storageKey(ownerId)
    private fun unresolvedKey(ownerId: String) = "favorite_unresolved_$ownerId"
    private fun migrationKey(ownerId: String) = "favorite_legacy_migration_v1_$ownerId"
    private fun cloudMigrationKey(ownerId: String) = "favorite_cloud_migration_v1_$ownerId"
    private fun cloudUploadKey(ownerId: String) = "favorite_cloud_upload_pending_$ownerId"
    private fun cloudRemovalKey(ownerId: String) = "favorite_cloud_removal_pending_$ownerId"

    fun getFavorites(context: Context, ownerId: String): Set<String> {
        if (!isAllowedOwner(context, ownerId)) return emptySet()
        val preferences = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return synchronized(preferences) {
            if (!migrateIfEligible(preferences, ownerId)) return@synchronized emptySet()
            preferences.getStringSet(idKey(ownerId), emptySet())?.toSet().orEmpty()
                .filterTo(mutableSetOf(), ::isCanonicalUuid)
        }
    }

    fun getUnresolvedLegacyFavorites(context: Context, ownerId: String): Set<String> {
        if (!isAllowedOwner(context, ownerId)) return emptySet()
        val preferences = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return synchronized(preferences) {
            if (!migrateIfEligible(preferences, ownerId)) return@synchronized emptySet()
            preferences.getStringSet(unresolvedKey(ownerId), emptySet())?.toSet().orEmpty()
        }
    }

    fun isFavorite(context: Context, ownerId: String, destinationId: String): Boolean =
        isCanonicalUuid(destinationId) && destinationId in getFavorites(context, ownerId)

    fun toggleFavorite(context: Context, ownerId: String, destinationId: String): Boolean {
        if (!isAllowedOwner(context, ownerId) || !isCanonicalUuid(destinationId)) return false
        val preferences = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return synchronized(preferences) {
            if (!migrateIfEligible(preferences, ownerId)) return@synchronized false
            val favorites = preferences.getStringSet(idKey(ownerId), emptySet())?.toMutableSet() ?: mutableSetOf()
            val wasFavorite = destinationId in favorites
            val editor = preferences.edit()
            if (wasFavorite) {
                favorites.remove(destinationId)
                if (ownerId != GUEST_ID) {
                    val uploads = preferences.getStringSet(cloudUploadKey(ownerId), emptySet())?.toMutableSet().orEmpty().toMutableSet()
                    val removals = preferences.getStringSet(cloudRemovalKey(ownerId), emptySet())?.toMutableSet().orEmpty().toMutableSet()
                    val outbox = FavoriteCloudSyncPolicy.recordRemoval(FavoriteCloudSyncPolicy.Outbox(uploads, removals), destinationId)
                    editor.putStringSet(cloudUploadKey(ownerId), outbox.uploads)
                        .putStringSet(cloudRemovalKey(ownerId), outbox.removals)
                }
            } else {
                favorites.add(destinationId)
                if (ownerId != GUEST_ID) {
                    val removals = preferences.getStringSet(cloudRemovalKey(ownerId), emptySet())?.toMutableSet().orEmpty().toMutableSet()
                    val uploads = preferences.getStringSet(cloudUploadKey(ownerId), emptySet())?.toMutableSet().orEmpty().toMutableSet()
                    val outbox = FavoriteCloudSyncPolicy.recordAdd(FavoriteCloudSyncPolicy.Outbox(uploads, removals), destinationId)
                    editor.putStringSet(cloudUploadKey(ownerId), outbox.uploads)
                        .putStringSet(cloudRemovalKey(ownerId), outbox.removals)
                }
            }
            if (editor.putStringSet(idKey(ownerId), favorites).commit()) !wasFavorite else wasFavorite
        }
    }

    fun removeFavorite(context: Context, ownerId: String, destinationId: String) {
        if (!isAllowedOwner(context, ownerId) || !isCanonicalUuid(destinationId)) return
        val preferences = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        synchronized(preferences) {
            if (!migrateIfEligible(preferences, ownerId)) return
            val favorites = preferences.getStringSet(idKey(ownerId), emptySet())?.toMutableSet() ?: mutableSetOf()
            if (favorites.remove(destinationId)) {
                val editor = preferences.edit().putStringSet(idKey(ownerId), favorites)
                if (ownerId != GUEST_ID) {
                    val uploads = preferences.getStringSet(cloudUploadKey(ownerId), emptySet())?.toMutableSet().orEmpty().toMutableSet()
                    val removals = preferences.getStringSet(cloudRemovalKey(ownerId), emptySet())?.toMutableSet().orEmpty().toMutableSet()
                    val outbox = FavoriteCloudSyncPolicy.recordRemoval(FavoriteCloudSyncPolicy.Outbox(uploads, removals), destinationId)
                    editor.putStringSet(cloudUploadKey(ownerId), outbox.uploads)
                        .putStringSet(cloudRemovalKey(ownerId), outbox.removals)
                }
                editor.commit()
            }
        }
    }

    /** USER-only merge source access; the caller must supply the just-revalidated identity. */
    fun guestFavoritesForConfirmedUser(context: Context, identity: VerifiedIdentity): Set<String> {
        if (!FavoriteCloudSyncPolicy.isVerifiedUser(UserSession.getUserId(context).orEmpty(), identity.id, identity.role)) return emptySet()
        val preferences = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return synchronized(preferences) {
            if (!migrateIfEligible(preferences, GUEST_ID)) return@synchronized emptySet()
            preferences.getStringSet(idKey(GUEST_ID), emptySet())?.toSet().orEmpty()
        }
    }

    /** Adds only after explicit merge confirmation. Guest source data is never cleared. */
    fun addConfirmedGuestMerge(context: Context, identity: VerifiedIdentity, destinationIds: Set<String>): Boolean {
        if (!isAllowedOwner(context, identity.id) || identity.role != "USER" || UserSession.getUserId(context) != identity.id) return false
        val acceptedIds = destinationIds.filterTo(mutableSetOf(), ::isCanonicalUuid)
        val preferences = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return synchronized(preferences) {
            if (!migrateIfEligible(preferences, identity.id)) return@synchronized false
            val favorites = preferences.getStringSet(idKey(identity.id), emptySet())?.toMutableSet().orEmpty().toMutableSet()
            val uploads = preferences.getStringSet(cloudUploadKey(identity.id), emptySet())?.toMutableSet().orEmpty().toMutableSet()
            val removals = preferences.getStringSet(cloudRemovalKey(identity.id), emptySet())?.toMutableSet().orEmpty().toMutableSet()
            favorites.addAll(acceptedIds)
            uploads.addAll(acceptedIds)
            removals.removeAll(acceptedIds)
            preferences.edit().putStringSet(idKey(identity.id), favorites)
                .putStringSet(cloudUploadKey(identity.id), uploads)
                .putStringSet(cloudRemovalKey(identity.id), removals)
                .commit()
        }
    }

    internal fun cloudUploadCandidates(context: Context, ownerId: String): Set<String> {
        if (!isAllowedOwner(context, ownerId) || ownerId == GUEST_ID) return emptySet()
        val preferences = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return synchronized(preferences) {
            if (!migrateIfEligible(preferences, ownerId)) return@synchronized emptySet()
            val local = preferences.getStringSet(idKey(ownerId), emptySet()).orEmpty().filterTo(mutableSetOf(), ::isCanonicalUuid)
            val removals = preferences.getStringSet(cloudRemovalKey(ownerId), emptySet()).orEmpty()
            val candidates = if (preferences.getBoolean(cloudMigrationKey(ownerId), false)) {
                preferences.getStringSet(cloudUploadKey(ownerId), emptySet()).orEmpty()
            } else local
            candidates.filterTo(mutableSetOf(), ::isCanonicalUuid) - removals
        }
    }

    internal fun pendingCloudRemovals(context: Context, ownerId: String): Set<String> {
        if (!isAllowedOwner(context, ownerId) || ownerId == GUEST_ID) return emptySet()
        val preferences = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return synchronized(preferences) {
            preferences.getStringSet(cloudRemovalKey(ownerId), emptySet())?.toSet().orEmpty().filterTo(mutableSetOf(), ::isCanonicalUuid)
        }
    }

    internal fun resolveCloudRemoval(context: Context, ownerId: String, destinationId: String) {
        if (!isAllowedOwner(context, ownerId)) return
        val preferences = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        synchronized(preferences) {
            val removals = preferences.getStringSet(cloudRemovalKey(ownerId), emptySet())?.toMutableSet() ?: return
            if (removals.remove(destinationId)) preferences.edit().putStringSet(cloudRemovalKey(ownerId), removals).commit()
        }
    }

    internal fun mergeVisibleCloudFavorites(context: Context, ownerId: String, destinationIds: Set<String>) {
        if (!isAllowedOwner(context, ownerId) || ownerId == GUEST_ID) return
        val preferences = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        synchronized(preferences) {
            if (!migrateIfEligible(preferences, ownerId)) return
            val removals = preferences.getStringSet(cloudRemovalKey(ownerId), emptySet()).orEmpty()
            val favorites = preferences.getStringSet(idKey(ownerId), emptySet())?.toMutableSet().orEmpty().toMutableSet()
            favorites.addAll(destinationIds.filter(::isCanonicalUuid).filterNot { it in removals })
            preferences.edit().putStringSet(idKey(ownerId), favorites).commit()
        }
    }

    internal fun acknowledgeCloudReadback(context: Context, ownerId: String, readbackIds: Set<String>): Boolean {
        if (!isAllowedOwner(context, ownerId) || ownerId == GUEST_ID) return false
        val preferences = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return synchronized(preferences) {
            val uploads = preferences.getStringSet(cloudUploadKey(ownerId), emptySet())?.toMutableSet() ?: mutableSetOf()
            val acknowledged = FavoriteCloudSyncPolicy.acknowledgeUploads(
                FavoriteCloudSyncPolicy.Outbox(uploads, emptySet()), readbackIds
            )
            uploads.clear()
            uploads.addAll(acknowledged.uploads)
            val removals = preferences.getStringSet(cloudRemovalKey(ownerId), emptySet()).orEmpty()
            val local = preferences.getStringSet(idKey(ownerId), emptySet()).orEmpty().filterTo(mutableSetOf(), ::isCanonicalUuid) - removals
            val complete = local.all { it in readbackIds }
            val alreadyMigrated = preferences.getBoolean(cloudMigrationKey(ownerId), false)
            val editor = preferences.edit().putStringSet(cloudUploadKey(ownerId), uploads)
            if (complete) editor.putBoolean(cloudMigrationKey(ownerId), true)
            editor.commit() && (complete || alreadyMigrated)
        }
    }

    private fun migrateIfEligible(preferences: android.content.SharedPreferences, ownerId: String): Boolean {
        if (!FavoriteOwnerPolicy.mayMigrateLegacyNamespace(ownerId)) return false
        val marker = migrationKey(ownerId)
        if (preferences.getBoolean(marker, false)) return true

        val idsKey = idKey(ownerId)
        val oldUnresolvedKey = unresolvedKey(ownerId)
        val priorUuidNamespaceExists = preferences.contains(idsKey) || preferences.contains(oldUnresolvedKey)
        val migrated = migrateLegacyFavoriteSnapshot(
            legacyNames = preferences.getStringSet(legacyKey(ownerId), emptySet())?.toSet().orEmpty(),
            existingIds = preferences.getStringSet(idsKey, emptySet())?.toSet().orEmpty(),
            existingUnresolvedNames = preferences.getStringSet(oldUnresolvedKey, emptySet())?.toSet().orEmpty(),
            alreadyCompleted = false,
            priorUuidNamespaceExists = priorUuidNamespaceExists
        )
        return preferences.edit()
            .putStringSet(idsKey, migrated.destinationIds)
            .putStringSet(oldUnresolvedKey, migrated.unresolvedNames)
            .putBoolean(marker, migrated.completed)
            .commit()
    }

    private fun isAllowedOwner(context: Context, ownerId: String): Boolean =
        FavoriteOwnerPolicy.mayRead(ownerId, UserSession.getUserId(context), UserSession.getRole(context))

    private fun isCanonicalUuid(value: String): Boolean = runCatching {
        UUID.fromString(value).toString().equals(value, ignoreCase = true)
    }.getOrDefault(false)
}
