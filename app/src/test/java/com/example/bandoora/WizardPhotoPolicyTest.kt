package com.example.bandoora

import java.io.File
import org.junit.Assert.*
import org.junit.Test
import kotlin.io.path.createTempDirectory

class WizardPhotoPolicyTest {
    @Test fun sha256FingerprintIsStableAndMatchesKnownValue() {
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", WizardPhotoFingerprint.sha256("abc".toByteArray()))
    }

    @Test fun supportsOneMainAndExactlyThreeReplaceableGallerySlots() {
        var selection = WizardPhotoSelection()
        assertEquals(3, selection.gallery.size)
        assertFalse(selection.hasPendingPhotos)
        assertTrue(WizardPhotoPolicy.maySaveWithoutUpload(selection))
        val main = photo("main.jpg")
        val gallery = (0..2).map { photo("gallery$it.jpg") }
        selection = selection.replaceMain(main)
        gallery.forEachIndexed { index, image -> selection = selection.replaceGallery(index, image) }
        assertTrue(selection.hasPendingPhotos)
        assertFalse(WizardPhotoPolicy.maySaveWithoutUpload(selection))
        assertEquals("replacement.jpg", selection.replaceGallery(1, photo("replacement.jpg")).gallery[1]?.file?.name)
        assertNull(selection.replaceGallery(2, null).gallery[2])
        assertNull(selection.replaceMain(null).main)
    }

    @Test fun imageDimensionsKeepAspectRatioAndNeverUpscale() {
        assertEquals(1600 to 800, WizardPhotoPolicy.dimensions(4000, 2000))
        assertEquals(600 to 1600, WizardPhotoPolicy.dimensions(900, 2400))
        assertEquals(640 to 480, WizardPhotoPolicy.dimensions(640, 480))
        assertEquals(1 to 1, WizardPhotoPolicy.dimensions(1, 1))
    }

    @Test fun compressionOutputMustBeNonemptyAndBelowBucketLimit() {
        assertFalse(WizardPhotoPolicy.outputIsSafe(0))
        assertTrue(WizardPhotoPolicy.outputIsSafe(1))
        assertTrue(WizardPhotoPolicy.outputIsSafe(500L * 1024))
        assertTrue(WizardPhotoPolicy.outputIsSafe(4L * 1024 * 1024))
        assertFalse(WizardPhotoPolicy.outputIsSafe(4L * 1024 * 1024 + 1))
    }

    @Test fun cleanupRemovesOnlySelectedPrivateTemporaryFiles() {
        val dir = createTempDirectory("bandoora-photo-test-").toFile()
        val selected = File(dir, "selected.jpg").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val unrelated = File(dir, "unrelated.txt").apply { writeText("keep") }
        WizardPhotoPolicy.cleanup(WizardPhotoSelection(main = PreparedWizardPhoto(selected.path, 1, 1, 3)))
        assertFalse(selected.exists())
        assertTrue(unrelated.exists())
        dir.deleteRecursively()
    }

    @Test fun selectionSurvivesRetainedWizardSnapshotAndStaleFilesCanBePurged() {
        val dir = createTempDirectory("bandoora-photo-stale-").toFile()
        val staging = File(dir, WizardPhotoPreparer.STAGING_DIR).apply { mkdirs() }
        val stale = File(staging, "stale.jpg").apply { writeBytes(byteArrayOf(1)); setLastModified(100L) }
        val fresh = File(staging, "fresh.jpg").apply { writeBytes(byteArrayOf(2)); setLastModified(950L) }
        val selection = WizardPhotoSelection(main = PreparedWizardPhoto(fresh.path, 1, 1, 1))
        val snapshot = AdminDraftFormLifecycle.snapshot(null, AdminDestinationDraft(), 2, null, DraftSubmissionState.IDLE, false, selection)
        assertEquals(selection, snapshot.photos)
        assertFalse(WizardPhotoPolicy.maySaveWithoutUpload(snapshot.photos))
        WizardPhotoPreparer.cleanStale(dir, maxAgeMs = 100, now = 1000L)
        assertFalse(stale.exists())
        assertTrue(fresh.exists())
        dir.deleteRecursively()
    }

    @Test fun pickerResultWaitsForAdminReverificationAfterResume() {
        assertFalse(WizardPhotoDispatchPolicy.canPrepareNow(true, true, true, false, true))
        assertFalse(WizardPhotoDispatchPolicy.canPrepareNow(true, true, false, false, false))
        assertFalse(WizardPhotoDispatchPolicy.canPrepareNow(true, true, true, true, false))
        assertTrue(WizardPhotoDispatchPolicy.canPrepareNow(true, true, true, false, false))
    }

    @Test fun persistedSlotChangesStayStagedAndCanBeUndoneBeforeSave() {
        var selection = WizardPhotoSelection()
        assertFalse(selection.hasPendingChanges)
        selection = selection.toggleRemoval("GALLERY", 2)
        assertTrue(selection.hasPendingChanges)
        assertTrue(selection.isRemoved("GALLERY", 2))
        selection = selection.toggleRemoval("GALLERY", 2)
        assertFalse(selection.hasPendingChanges)
        val replacement = photo("replacement.jpg")
        selection = selection.toggleRemoval("MAIN", 0)
        selection = selection.replaceMain(replacement)
        assertTrue(selection.hasPendingPhotos)
        assertFalse(selection.isRemoved("MAIN", 0)) // selecting a replacement wins over a staged removal
        val snapshot = AdminDraftFormLifecycle.snapshot(null, AdminDestinationDraft(), 2, null, DraftSubmissionState.IDLE, false, selection)
        assertEquals(selection, snapshot.photos)
    }

    @Test fun cancelledOrUnroutedPickerResultNeverStartsPreparation() {
        assertFalse(WizardPhotoDispatchPolicy.canPrepareNow(false, true, true, false, false))
        assertFalse(WizardPhotoDispatchPolicy.canPrepareNow(true, false, true, false, false))
    }

    private fun photo(name: String) = PreparedWizardPhoto(File(System.getProperty("java.io.tmpdir"), name).path, 2, 2, 1)
}
