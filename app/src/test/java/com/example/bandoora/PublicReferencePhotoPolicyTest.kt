package com.example.bandoora

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PublicReferencePhotoPolicyTest {
    private val regionPath = "regions/kota-bandung/kota-bandung-01234567-89ab-cdef-0123-456789abcdef.jpg"
    private val categoryPath = "categories/alam/alam-11234567-89ab-cdef-0123-456789abcdef.webp"

    private fun snapshot(regionPath: String? = this.regionPath, categoryPath: String? = this.categoryPath, updatedAt: String = "2026-12-18T00:00:00Z") =
        PublicDestinationSnapshot(
            refreshedAtMillis = 1L,
            destinations = emptyList(),
            regions = listOf(RemoteReferenceDto("kota-bandung", "Kota Bandung", imageStoragePath = regionPath, updatedAt = updatedAt)),
            categories = listOf(RemoteReferenceDto("alam", "Alam", imageStoragePath = categoryPath, updatedAt = updatedAt))
        )

    @Test fun activeReferencePhotoRequiresExactCurrentOwnerPointer() {
        val current = snapshot()
        assertTrue(PublicReferencePhotoPolicy.activeReference(PublicReferencePhotoPolicy.REGION, "kota-bandung", regionPath, "2026-12-18T00:00:00Z", current))
        assertTrue(PublicReferencePhotoPolicy.activeReference(PublicReferencePhotoPolicy.CATEGORY, "alam", categoryPath, "2026-12-18T00:00:00Z", current))
        assertFalse(PublicReferencePhotoPolicy.activeReference(PublicReferencePhotoPolicy.REGION, "kabupaten-bandung", regionPath, "2026-12-18T00:00:00Z", current))
        assertFalse(PublicReferencePhotoPolicy.activeReference(PublicReferencePhotoPolicy.REGION, "kota-bandung", regionPath, "stale", current))
        assertFalse(PublicReferencePhotoPolicy.activeReference(PublicReferencePhotoPolicy.REGION, "kota-bandung", "regions/kota-bandung/old-01234567-89ab-cdef-0123-456789abcdef.jpg", "2026-12-18T00:00:00Z", current))
    }

    @Test fun onlyCanonicalOwnerCodesAndImmutableOwnerBoundPathsAreAccepted() {
        assertTrue(PublicReferencePhotoPolicy.validReference(PublicReferencePhotoPolicy.REGION, RemoteReferenceDto("kota-bandung", "Kota Bandung", imageStoragePath = regionPath)))
        assertTrue(PublicReferencePhotoPolicy.validReference(PublicReferencePhotoPolicy.CATEGORY, RemoteReferenceDto("alam", "Alam", imageStoragePath = categoryPath)))
        assertFalse(PublicReferencePhotoPolicy.validReference(PublicReferencePhotoPolicy.REGION, RemoteReferenceDto("alam", "Wrong owner", imageStoragePath = regionPath)))
        assertFalse(PublicReferencePhotoPolicy.validReference(PublicReferencePhotoPolicy.CATEGORY, RemoteReferenceDto("alam", "Wrong path", imageStoragePath = regionPath)))
        assertFalse(PublicReferencePhotoPolicy.validReference(PublicReferencePhotoPolicy.CATEGORY, RemoteReferenceDto("unknown", "Unknown", imageStoragePath = null)))
    }

    @Test fun absentPointersKeepFallbackEligibleAndNoSnapshotNeverAuthorizesAnImage() {
        val empty = snapshot(regionPath = null, categoryPath = null)
        assertTrue(PublicReferencePhotoPolicy.validReference(PublicReferencePhotoPolicy.REGION, empty.regions.single()))
        assertFalse(PublicReferencePhotoPolicy.activeReference(PublicReferencePhotoPolicy.REGION, "kota-bandung", regionPath, "2026-12-18T00:00:00Z", empty))
        assertFalse(PublicReferencePhotoPolicy.activeReference(PublicReferencePhotoPolicy.CATEGORY, "alam", categoryPath, "2026-12-18T00:00:00Z", null))
    }

    @Test fun cacheIdentitySeparatesOwnerKindAndObjectVersion() {
        val regionKey = PublicReferencePhotoPolicy.cacheKey(PublicReferencePhotoPolicy.REGION, "alam", categoryPath)
        val categoryKey = PublicReferencePhotoPolicy.cacheKey(PublicReferencePhotoPolicy.CATEGORY, "alam", categoryPath)
        assertFalse(regionKey == categoryKey)
        assertFalse(categoryKey == PublicReferencePhotoPolicy.cacheKey(PublicReferencePhotoPolicy.CATEGORY, "alam", "$categoryPath-v2"))
    }
}
