package com.example.bandoora

/** Exact migration allowlist from canonical seed names to deployed UUIDs. */
object CanonicalDestinationIds {
    val byExactLegacyName = mapOf(
        "Kawah Putih" to "e397430e-10a9-56e1-bb82-941b8fc9ea7f",
        "Ranca Upas" to "6ea9fb8c-4081-52af-8e59-c0fd471acb4e",
        "Situ Patenggang" to "1777f2af-3ad2-541f-8dff-a88ab46c2f76",
        "Taman Hutan Raya Djuanda" to "0576a7ef-6520-5304-80c0-cafb5783c11f",
        "Museum Geologi" to "838593a0-d8b6-584d-860e-fcb487f94eb6",
        "Gedung Sate" to "a22f4e93-2724-5b36-a261-6bd88bb1a002",
        "Sudirman Street" to "8ed3d746-e0a1-5b89-afc7-f628c1acdbc7",
        "Farm House Lembang" to "ffeb8aa7-1474-5e14-891c-b092ec4f7071",
        "Orchid Forest Cikole" to "b9b555a7-02c4-5341-b36a-bcd402b2c33d",
        "The Great Asia Africa" to "7b2a3ff7-42e2-59ec-9af8-e6781bb9ea2c",
        "Alun-Alun Cimahi" to "d5b77cda-a699-5cde-8e2f-a534733df669",
        "Taman Kartini Cimahi" to "da9ff7f3-4033-5168-942f-bb261684cfa2"
    )
}

data class LegacyFavoriteMigration(val destinationIds: Set<String>, val unresolvedNames: Set<String>)

data class FavoriteMigrationSnapshot(
    val destinationIds: Set<String>,
    val unresolvedNames: Set<String>,
    val completed: Boolean
)

fun migrateLegacyFavoriteNames(names: Set<String>): LegacyFavoriteMigration {
    val ids = names.mapNotNull(CanonicalDestinationIds.byExactLegacyName::get).toSet()
    return LegacyFavoriteMigration(ids, names - CanonicalDestinationIds.byExactLegacyName.keys)
}

/** Migrate once; a pre-existing UUID namespace identifies installs that ran the old migration. */
fun migrateLegacyFavoriteSnapshot(
    legacyNames: Set<String>,
    existingIds: Set<String>,
    existingUnresolvedNames: Set<String>,
    alreadyCompleted: Boolean,
    priorUuidNamespaceExists: Boolean
): FavoriteMigrationSnapshot {
    if (alreadyCompleted || priorUuidNamespaceExists) {
        return FavoriteMigrationSnapshot(existingIds, existingUnresolvedNames, completed = true)
    }
    val migrated = migrateLegacyFavoriteNames(legacyNames)
    return FavoriteMigrationSnapshot(
        destinationIds = existingIds + migrated.destinationIds,
        unresolvedNames = existingUnresolvedNames + migrated.unresolvedNames,
        completed = true
    )
}

object FavoriteOwnerPolicy {
    /** Resolve the local favorite namespace from the cached identity hint; transient auth loss must not fall back to Guest. */
    fun actionOwnerId(localUserId: String?, localRole: String?): String? {
        val loggedIn = isUuid(localUserId.orEmpty()) && (localRole == "USER" || localRole == "ADMIN")
        return when {
            loggedIn && localRole == "USER" -> localUserId
            !loggedIn -> FavoriteRepository.GUEST_ID
            else -> null
        }
    }

    fun mayRead(ownerId: String, authUserId: String?, role: String?): Boolean = when {
        ownerId == FavoriteRepository.GUEST_ID -> authUserId == null && role == null
        else -> isUuid(ownerId) && role == "USER" && authUserId == ownerId
    }

    fun mayMigrateLegacyNamespace(ownerId: String): Boolean =
        ownerId == FavoriteRepository.GUEST_ID || isUuid(ownerId)

    fun storageKey(ownerId: String): String = "favorite_ids_$ownerId"

    private fun isUuid(value: String): Boolean = runCatching {
        java.util.UUID.fromString(value).toString().equals(value, ignoreCase = true)
    }.getOrDefault(false)
}
