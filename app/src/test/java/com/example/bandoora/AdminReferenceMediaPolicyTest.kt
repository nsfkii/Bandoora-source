package com.example.bandoora

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdminReferenceMediaPolicyTest {
    @Test fun exactAbsenceUsesTheWorkingDestinationStorageContract() {
        assertTrue(AdminReferenceMediaPolicy.isExactObjectAbsent(400, "NoSuchKey"))
        assertTrue(AdminReferenceMediaPolicy.isExactObjectAbsent(404, "NoSuchKey"))
        assertFalse(AdminReferenceMediaPolicy.isExactObjectAbsent(403, "NoSuchKey"))
        assertFalse(AdminReferenceMediaPolicy.isExactObjectAbsent(404, "AccessDenied"))
        assertFalse(AdminReferenceMediaPolicy.isExactObjectAbsent(400, null))
    }

    @Test fun expiredReservationRequiresAValidCleanupJobAndUploadAction() {
        val job = "12345678-1234-1234-1234-123456789abc"
        assertTrue(AdminReferenceMediaPolicy.isExpiredReservation("EXPIRED", job, ReferenceMediaAction.ADD))
        assertTrue(AdminReferenceMediaPolicy.isExpiredReservation("EXPIRED", job, ReferenceMediaAction.REPLACE))
        assertFalse(AdminReferenceMediaPolicy.isExpiredReservation("UPLOADING", job, ReferenceMediaAction.ADD))
        assertFalse(AdminReferenceMediaPolicy.isExpiredReservation("EXPIRED", null, ReferenceMediaAction.ADD))
        assertFalse(AdminReferenceMediaPolicy.isExpiredReservation("EXPIRED", "invalid", ReferenceMediaAction.ADD))
        assertFalse(AdminReferenceMediaPolicy.isExpiredReservation("EXPIRED", job, ReferenceMediaAction.REMOVE))
    }
    private fun region(code: String, path: String? = null, order: Int = 0) =
        RemoteReferenceDto(code, code, displayOrder = order, imageStoragePath = path)

    private fun category(code: String, path: String? = null, order: Int = 0) =
        RemoteReferenceDto(code, code, displayOrder = order, imageStoragePath = path)

    @Test fun acceptsOnlyTheExistingStableOwnerInventory() {
        val regions = AdminReferenceMediaPolicy.regionCodes.map(::region)
        val categories = AdminReferenceMediaPolicy.categoryCodes.map(::category)
        assertTrue(AdminReferenceMediaPolicy.validInventory(regions, categories))
        assertFalse(AdminReferenceMediaPolicy.validInventory(regions.drop(1), categories))
        assertFalse(AdminReferenceMediaPolicy.validInventory(regions, categories + categories.first()))
        assertFalse(AdminReferenceMediaPolicy.validInventory(regions + region("unknown"), categories))
    }

    @Test fun completionSummaryCountsReferencePointersNotDownloadResults() {
        val regions = AdminReferenceMediaPolicy.regionCodes.mapIndexed { index, code -> region(code, if (index < 2) "path-$index" else null) }
        val categories = AdminReferenceMediaPolicy.categoryCodes.mapIndexed { index, code -> category(code, if (index == 0) "path" else null) }
        assertEquals(AdminReferenceMediaPolicy.Summary(3, 2, 1), AdminReferenceMediaPolicy.summary(regions, categories))
    }

    @Test fun unavailableDownloadDoesNotBecomeAnEmptySlot() {
        assertEquals(AdminReferenceMediaPolicy.Availability.EMPTY, AdminReferenceMediaPolicy.availability(null, true))
        assertEquals(AdminReferenceMediaPolicy.Availability.UNAVAILABLE, AdminReferenceMediaPolicy.availability("stored/path.jpg", true))
        assertEquals(AdminReferenceMediaPolicy.Availability.STORED, AdminReferenceMediaPolicy.availability("stored/path.jpg", false))
    }

    @Test fun asynchronousOwnerRefreshCannotStackTheSamePhotoConfirmation() {
        val staged = "/private/staging/reference-add.jpg"
        assertFalse(AdminReferenceMediaPolicy.shouldShowPhotoConfirmation(staged, staged, true, false))
        assertFalse(AdminReferenceMediaPolicy.shouldShowPhotoConfirmation(staged, staged, true, true))
        assertTrue(AdminReferenceMediaPolicy.shouldShowPhotoConfirmation(staged, null, false, false))
        assertTrue(AdminReferenceMediaPolicy.shouldShowPhotoConfirmation(staged, "/private/staging/other.jpg", true, false))
        assertFalse(AdminReferenceMediaPolicy.shouldShowPhotoConfirmation("", null, false, false))
    }

    @Test fun referencePathMustBeBoundToExactOwnerAndVersionedLeaf() {
        val region = "regions/kota-bandung/kota-bandung-12345678-1234-1234-1234-123456789abc.jpg"
        val category = "categories/alam/alam-12345678-1234-1234-1234-123456789abc.webp"
        assertTrue(AdminReferenceMediaPolicy.validObjectPath(AdminReferenceMediaPolicy.REGION, "kota-bandung", region))
        assertTrue(AdminReferenceMediaPolicy.validObjectPath(AdminReferenceMediaPolicy.CATEGORY, "alam", category))
        assertFalse(AdminReferenceMediaPolicy.validObjectPath(AdminReferenceMediaPolicy.REGION, "alam", category))
        assertFalse(AdminReferenceMediaPolicy.validObjectPath(AdminReferenceMediaPolicy.REGION, "kota-bandung", "regions/kota-bandung/../secret.jpg"))
    }

    @Test fun previewNeedsLoadedImageAndPickerIsAvailableWithoutRemoteSave() {
        assertFalse(AdminReferenceMediaPolicy.actionEnabled(AdminReferenceMediaPolicy.Action.PREVIEW, "p.jpg", false))
        assertTrue(AdminReferenceMediaPolicy.actionEnabled(AdminReferenceMediaPolicy.Action.PREVIEW, "p.jpg", true))
        assertTrue(AdminReferenceMediaPolicy.actionEnabled(AdminReferenceMediaPolicy.Action.ADD, null, false))
        assertTrue(AdminReferenceMediaPolicy.actionEnabled(AdminReferenceMediaPolicy.Action.REPLACE, "p.jpg", true))
        assertFalse(AdminReferenceMediaPolicy.actionEnabled(AdminReferenceMediaPolicy.Action.REMOVE, "p.jpg", true))
        assertTrue(AdminReferenceMediaPolicy.actionEnabled(AdminReferenceMediaPolicy.Action.ADD, null, false, mutationBackendReady = true))
        assertTrue(AdminReferenceMediaPolicy.actionEnabled(AdminReferenceMediaPolicy.Action.REPLACE, "p.jpg", true, mutationBackendReady = true))
        assertTrue(AdminReferenceMediaPolicy.actionEnabled(AdminReferenceMediaPolicy.Action.REMOVE, "p.jpg", true, mutationBackendReady = true))
    }

    @Test fun slotActionsAreContextualAndNeverShowEmptyActionsForStoredPhotos() {
        assertEquals(listOf(AdminReferenceMediaPolicy.Action.ADD), AdminReferenceMediaPolicy.visibleActions(null))
        assertEquals(listOf(AdminReferenceMediaPolicy.Action.ADD), AdminReferenceMediaPolicy.visibleActions("  "))
        assertEquals(
            listOf(AdminReferenceMediaPolicy.Action.PREVIEW, AdminReferenceMediaPolicy.Action.REPLACE, AdminReferenceMediaPolicy.Action.REMOVE),
            AdminReferenceMediaPolicy.visibleActions("regions/kota-bandung/kota-bandung-12345678-1234-1234-1234-123456789abc.jpg")
        )
    }

    @Test fun immutableUploadPathBindsOwnerSlugAndOperationIdentity() {
        val operation = "12345678-1234-1234-1234-123456789abc"
        assertEquals(
            "regions/kota-bandung/kota-bandung-12345678-1234-1234-1234-123456789abc.jpg",
            AdminReferenceMediaPolicy.expectedObjectPath("REGION", "kota-bandung", "kota-bandung", operation)
        )
        assertEquals(null, AdminReferenceMediaPolicy.expectedObjectPath("REGION", "alam", "alam", operation))
        assertEquals(null, AdminReferenceMediaPolicy.expectedObjectPath("CATEGORY", "alam", "../alam", operation))
        assertEquals(null, AdminReferenceMediaPolicy.expectedObjectPath("CATEGORY", "alam", "alam", "not-a-uuid"))
    }

    @Test fun reservationMustMatchTheExactOwnerActionAndExpectedPointer() {
        val expectedId = "12345678-1234-1234-1234-123456789abc"
        assertTrue(AdminReferenceMediaPolicy.registeredOperationMatches(
            expectedId, "REGION", "kota-bandung", "REPLACE", "regions/kota-bandung/old.jpg",
            expectedId.uppercase(), "REGION", "kota-bandung", "REPLACE", "regions/kota-bandung/old.jpg"
        ))
        assertFalse(AdminReferenceMediaPolicy.registeredOperationMatches(
            expectedId, "REGION", "kota-bandung", "REPLACE", "regions/kota-bandung/old.jpg",
            expectedId, "REGION", "kota-bandung", "ADD", null
        ))
        assertFalse(AdminReferenceMediaPolicy.registeredOperationMatches(
            expectedId, "REGION", "kota-bandung", "REPLACE", "regions/kota-bandung/old.jpg",
            null, "REGION", "kota-bandung", "REPLACE", "regions/kota-bandung/old.jpg"
        ))
    }

    @Test fun registeredUploadMustMatchServerVersionedPathExactly() {
        val id = "12345678-1234-1234-1234-123456789abc"
        val path = "categories/alam/alam-$id.jpg"
        assertTrue(AdminReferenceMediaPolicy.reservedPathMatches("CATEGORY", "alam", "alam", id, path))
        assertFalse(AdminReferenceMediaPolicy.reservedPathMatches("CATEGORY", "alam", "alam", id, "categories/alam/other-$id.jpg"))
    }

    @Test fun cleanupWorkerRequiresUnambiguousRetryReadback() {
        assertTrue(AdminReferenceMediaPolicy.cleanupWorkerMayRunAfterRetries(listOf("PENDING")))
        assertTrue(AdminReferenceMediaPolicy.cleanupWorkerMayRunAfterRetries(listOf("PENDING", "COMPLETE")))
        assertFalse(AdminReferenceMediaPolicy.cleanupWorkerMayRunAfterRetries(emptyList()))
        assertFalse(AdminReferenceMediaPolicy.cleanupWorkerMayRunAfterRetries(listOf("COMPLETE")))
        assertFalse(AdminReferenceMediaPolicy.cleanupWorkerMayRunAfterRetries(listOf("PENDING", "AMBIGUOUS")))
        assertFalse(AdminReferenceMediaPolicy.cleanupWorkerMayRunAfterRetries(listOf("BLOCKED_REFERENCE")))
    }
}
