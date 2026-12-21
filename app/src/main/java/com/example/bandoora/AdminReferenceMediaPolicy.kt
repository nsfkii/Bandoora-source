package com.example.bandoora

/** Read-only Admin reference media screen rules. Stable codes are the database owner identities. */
object AdminReferenceMediaPolicy {
    const val REGION = "REGION"
    const val CATEGORY = "CATEGORY"

    val regionCodes = setOf("kota-bandung", "kabupaten-bandung", "kabupaten-bandung-barat", "kota-cimahi")
    val categoryCodes = setOf("alam", "keluarga", "edukasi", "sejarah", "rekreasi", "kuliner")

    data class Summary(val total: Int, val regions: Int, val categories: Int)

    fun validInventory(regions: List<RemoteReferenceDto>, categories: List<RemoteReferenceDto>): Boolean =
        regions.size == regionCodes.size && regions.map { it.code }.toSet() == regionCodes &&
            categories.size == categoryCodes.size && categories.map { it.code }.toSet() == categoryCodes &&
            regions.map { it.code }.distinct().size == regions.size &&
            categories.map { it.code }.distinct().size == categories.size &&
            (regions + categories).all { it.name.isNotBlank() && it.displayOrder >= 0 }

    fun summary(regions: List<RemoteReferenceDto>, categories: List<RemoteReferenceDto>): Summary {
        val regionCount = regions.count { hasPhotoReference(it.imageStoragePath) }.coerceIn(0, 4)
        val categoryCount = categories.count { hasPhotoReference(it.imageStoragePath) }.coerceIn(0, 6)
        return Summary((regionCount + categoryCount).coerceIn(0, 10), regionCount, categoryCount)
    }

    fun hasPhotoReference(path: String?): Boolean = !path.isNullOrBlank()

    /** Prevent an async owner refresh from stacking another confirmation for the same staged file. */
    fun shouldShowPhotoConfirmation(
        stagedFilePath: String,
        visibleDialogFilePath: String?,
        visibleDialogShowing: Boolean,
        operationInFlight: Boolean
    ): Boolean = stagedFilePath.isNotBlank() && !operationInFlight &&
        !(visibleDialogShowing && visibleDialogFilePath == stagedFilePath)

    fun expectedObjectPath(ownerType: String, ownerCode: String, slug: String, operationId: String): String? {
        val codes = if (ownerType == REGION) regionCodes else if (ownerType == CATEGORY) categoryCodes else return null
        if (ownerCode !in codes || !slug.matches(Regex("[a-z0-9][a-z0-9-]{0,60}"))) return null
        val id = runCatching { java.util.UUID.fromString(operationId).toString() }.getOrNull() ?: return null
        val prefix = if (ownerType == REGION) "regions" else "categories"
        return "$prefix/$ownerCode/$slug-$id.jpg"
    }

    fun registeredOperationMatches(
        expectedId: String, expectedType: String, expectedCode: String, expectedAction: String,
        expectedOldPath: String?, actualId: String?, actualType: String?, actualCode: String?,
        actualAction: String?, actualOldPath: String?
    ): Boolean = actualId.equals(expectedId, ignoreCase = true) && actualType == expectedType &&
        actualCode == expectedCode && actualAction == expectedAction && actualOldPath == expectedOldPath

    fun reservedPathMatches(type: String, code: String, slug: String, operationId: String, actualPath: String?): Boolean {
        val expected = expectedObjectPath(type, code, slug, operationId) ?: return false
        return actualPath == expected && validObjectPath(type, code, expected)
    }

    fun cleanupWorkerMayRunAfterRetries(states: List<String>): Boolean =
        states.isNotEmpty() && states.all { it == "PENDING" || it == "COMPLETE" } && states.any { it == "PENDING" }

    fun isExactObjectAbsent(status: Int, code: String?): Boolean =
        status in setOf(400, 404) && code.equals("NoSuchKey", ignoreCase = true)

    fun isExpiredReservation(state: String?, cleanupJobId: String?, action: ReferenceMediaAction): Boolean =
        state == "EXPIRED" && action != ReferenceMediaAction.REMOVE &&
            cleanupJobId != null && runCatching { java.util.UUID.fromString(cleanupJobId).toString() == cleanupJobId }.getOrDefault(false)

    /** A failed download remains an occupied reference and must never render as an empty slot. */
    fun availability(path: String?, loadFailed: Boolean): Availability = when {
        !hasPhotoReference(path) -> Availability.EMPTY
        loadFailed -> Availability.UNAVAILABLE
        else -> Availability.STORED
    }

    fun validObjectPath(ownerType: String, ownerCode: String, path: String): Boolean {
        val codes = when (ownerType) {
            REGION -> regionCodes
            CATEGORY -> categoryCodes
            else -> return false
        }
        if (ownerCode !in codes) return false
        val prefix = if (ownerType == REGION) "regions" else "categories"
        val leaf = path.removePrefix("$prefix/$ownerCode/")
        if (leaf == path) return false
        return leaf.matches(Regex("[a-z0-9][a-z0-9_-]{0,60}-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\\.(jpg|jpeg|png|webp)"))
    }

    enum class Availability { EMPTY, STORED, UNAVAILABLE }

    enum class Action { ADD, PREVIEW, REPLACE, REMOVE }

    fun visibleActions(path: String?): List<Action> = if (hasPhotoReference(path))
        listOf(Action.PREVIEW, Action.REPLACE, Action.REMOVE)
    else listOf(Action.ADD)

    /** Mutation actions are deliberately unavailable until the upload lifecycle arrives in 2.9.3. */
    fun actionEnabled(action: Action, path: String?, previewLoaded: Boolean, mutationBackendReady: Boolean = false): Boolean = when (action) {
        // Add/replace only open the local picker and preview. Saving remains separately gated.
        Action.ADD -> !hasPhotoReference(path)
        Action.PREVIEW -> hasPhotoReference(path) && previewLoaded
        Action.REPLACE -> hasPhotoReference(path)
        Action.REMOVE -> mutationBackendReady && hasPhotoReference(path)
    }
}
