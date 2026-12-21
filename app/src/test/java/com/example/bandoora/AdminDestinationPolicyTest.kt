package com.example.bandoora

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Test

class AdminDestinationPolicyTest {
    private fun row(id: String, name: String, region: String, category: String, status: String, updated: String) = RemoteDestinationDto(
        id = "00000000-0000-0000-0000-${id.padStart(12, '0')}", name = name, slug = name.lowercase(),
        shortDescription = null, fullDescription = null, regionCode = region, categoryCode = category,
        address = null, priceType = "FREE", priceInformation = null, facilities = emptyList(), operatingHours = null,
        operationalStatus = "UNKNOWN", publicationStatus = status, latitude = null, longitude = null,
        featuredOrder = null, createdAt = updated, updatedAt = updated,
        region = RemoteReferenceDto(region, if (region == "BDG") "Kota Bandung" else "Kota Cimahi"),
        category = RemoteReferenceDto(category, if (category == "NAT") "Alam" else "Sejarah")
    )

    private val rows = listOf(
        row("3", "Curug  Tilu", "BDG", "NAT", "PUBLISHED", "2026-01-03T00:00:00Z"),
        row("1", "Museum Kota", "CMI", "HIS", "DRAFT", "2026-01-01T00:00:00Z"),
        row("2", "Taman Alam", "BDG", "NAT", "HIDDEN", "2026-01-02T00:00:00Z"),
        row("4", "Arsip Lama", "CMI", "HIS", "ARCHIVED", "2025-12-31T00:00:00Z")
    )

    @Test fun searchNormalizesCaseAndWhitespaceAndCombinedFiltersUseAnd() {
        val result = AdminDestinationPolicy.filter(rows, AdminDestinationPolicy.Filters(
            query = " CURUG   TILU ", region = "BDG", category = "NAT", status = AdminDestinationPolicy.Status.PUBLISHED
        ))
        assertEquals(listOf("Curug  Tilu"), result.map { it.name })
        assertEquals(emptyList<RemoteDestinationDto>(), AdminDestinationPolicy.filter(rows,
            AdminDestinationPolicy.Filters(region = "CMI", category = "NAT")))
    }

    @Test fun allPublicationStatusesAreIndependentlyFilterable() {
        assertEquals(listOf("PUBLISHED"), statuses(AdminDestinationPolicy.Status.PUBLISHED))
        assertEquals(listOf("DRAFT"), statuses(AdminDestinationPolicy.Status.DRAFT))
        assertEquals(listOf("HIDDEN"), statuses(AdminDestinationPolicy.Status.HIDDEN))
        assertEquals(listOf("ARCHIVED"), statuses(AdminDestinationPolicy.Status.ARCHIVED))
        assertEquals(4, AdminDestinationPolicy.filter(rows, AdminDestinationPolicy.Filters()).size)
    }

    @Test fun sortingIsDeterministicForDatesAndNames() {
        assertEquals(listOf("3", "2", "1", "4"), AdminDestinationPolicy.filter(rows,
            AdminDestinationPolicy.Filters(sort = AdminDestinationPolicy.Sort.NEWEST)).map { it.id.takeLast(1) })
        assertEquals(listOf("4", "1", "2", "3"), AdminDestinationPolicy.filter(rows,
            AdminDestinationPolicy.Filters(sort = AdminDestinationPolicy.Sort.OLDEST)).map { it.id.takeLast(1) })
        assertEquals(listOf("Arsip Lama", "Curug  Tilu", "Museum Kota", "Taman Alam"), AdminDestinationPolicy.filter(rows,
            AdminDestinationPolicy.Filters(sort = AdminDestinationPolicy.Sort.NAME_ASC)).map { it.name })
        assertEquals(listOf("Taman Alam", "Museum Kota", "Curug  Tilu", "Arsip Lama"), AdminDestinationPolicy.filter(rows,
            AdminDestinationPolicy.Filters(sort = AdminDestinationPolicy.Sort.NAME_DESC)).map { it.name })
    }

    @Test fun dashboardStatusSelectionResetsThroughExplicitFilterMapping() {
        AdminDestinationPolicy.Status.values().forEach { status ->
            assertEquals(status, AdminDestinationPolicy.dashboardStatus(status))
            assertEquals(status, AdminDestinationPolicy.statusFromIntent(status.wire))
            val reset = AdminDestinationPolicy.dashboardFilters(status)
            assertEquals("", reset.query)
            assertEquals(null, reset.region)
            assertEquals(null, reset.category)
            assertEquals(status, reset.status)
            assertEquals(AdminDestinationPolicy.Sort.NEWEST, reset.sort)
        }
        assertEquals(AdminDestinationPolicy.Status.ALL, AdminDestinationPolicy.statusFromIntent("unknown"))
    }

    @Test fun dashboardIntentIsOneShotAndOrdinaryNavigationRestoresTheCurrentListState() {
        val prior = AdminDestinationPolicy.Filters(
            query = "taman", region = "BDG", category = "rekreasi",
            status = AdminDestinationPolicy.Status.DRAFT, sort = AdminDestinationPolicy.Sort.NAME_DESC
        )
        AdminDestinationPolicy.Status.values().forEach { selected ->
            val openedFromDashboard = AdminDestinationPolicy.initialFilters(true, selected.wire, prior)
            assertEquals("", openedFromDashboard.query)
            assertEquals(null, openedFromDashboard.region)
            assertEquals(null, openedFromDashboard.category)
            assertEquals(selected, openedFromDashboard.status)
            assertEquals(AdminDestinationPolicy.Sort.NEWEST, openedFromDashboard.sort)
            // After the one-shot intent extra is consumed, recreation restores the user state.
            assertEquals(prior, AdminDestinationPolicy.initialFilters(false, null, prior))
        }
        assertEquals(AdminDestinationPolicy.Filters(), AdminDestinationPolicy.initialFilters(true, null, prior))
    }

    @Test fun staleSpinnerCallbacksCannotOverrideTheCurrentDashboardSelection() {
        assertFalse(AdminDestinationPolicy.isCurrentSpinnerSelection(callbackPosition = 0, currentPosition = 1))
        assertTrue(AdminDestinationPolicy.isCurrentSpinnerSelection(callbackPosition = 2, currentPosition = 2))
    }

    @Test fun emptyResultsAndBackendErrorsAreDistinct() {
        assertEquals(AdminDestinationPolicy.Content.EMPTY, AdminDestinationPolicy.content(false, false, 0))
        assertEquals(AdminDestinationPolicy.Content.ERROR, AdminDestinationPolicy.content(false, true, 0))
        assertEquals(AdminDestinationPolicy.Content.LOADING, AdminDestinationPolicy.content(true, false, 4))
        assertEquals(AdminDestinationPolicy.Content.READY, AdminDestinationPolicy.content(false, false, 4))
    }

    @Test fun contextualPublicationActionsMatchOnlyApprovedTransitions() {
        assertEquals(listOf("PUBLISHED", "ARCHIVED"), AdminDestinationPolicy.actions("DRAFT").mapNotNull { it.target })
        assertEquals(listOf("HIDDEN", "ARCHIVED"), AdminDestinationPolicy.actions("PUBLISHED").mapNotNull { it.target })
        assertEquals(listOf("PUBLISHED", "ARCHIVED"), AdminDestinationPolicy.actions("HIDDEN").mapNotNull { it.target })
        assertEquals(listOf("DRAFT", null), AdminDestinationPolicy.actions("ARCHIVED").map { it.target })
        assertTrue(AdminDestinationPolicy.canTransition("ARCHIVED", "DRAFT"))
        assertFalse(AdminDestinationPolicy.canTransition("ARCHIVED", "PUBLISHED"))
        assertFalse(AdminDestinationPolicy.canTransition("DRAFT", "HIDDEN"))
        assertTrue(AdminDestinationPolicy.actions("ARCHIVED").any { it == AdminDestinationPolicy.PublicationAction.DELETE })
        assertFalse(AdminDestinationPolicy.actions("DRAFT").any { it == AdminDestinationPolicy.PublicationAction.DELETE })
    }

    @Test fun leavingPublishedAlwaysRemovesFeaturedOrderAndRepublishingDoesNotRestoreIt() {
        val leavingFeatured = Json.encodeToString(AdminDestinationStatusPayload("HIDDEN"))
        assertEquals(setOf("publication_status"), Json.parseToJsonElement(leavingFeatured).jsonObject.keys)
        assertEquals("HIDDEN", Json.parseToJsonElement(leavingFeatured).jsonObject["publication_status"]?.toString()?.trim('"'))
        val republished = Json.encodeToString(AdminDestinationStatusPayload("PUBLISHED"))
        assertEquals(setOf("publication_status"), Json.parseToJsonElement(republished).jsonObject.keys)
        assertFalse(republished.contains("featured_order"))
    }

    @Test fun statusReadbackSeparatesConfirmationRejectionConflictAndAmbiguity() {
        val original = rows.first { it.publicationStatus == "PUBLISHED" }.copy(featuredOrder = 3)
        val hidden = original.copy(publicationStatus = "HIDDEN", featuredOrder = null, updatedAt = "2026-01-04T00:00:00Z")
        assertEquals(AdminDestinationPolicy.MutationReadback.CONFIRMED,
            AdminDestinationPolicy.classifyStatusReadback(original, "HIDDEN", hidden, false))
        assertEquals(AdminDestinationPolicy.MutationReadback.REJECTED,
            AdminDestinationPolicy.classifyStatusReadback(original, "HIDDEN", original, true))
        assertEquals(AdminDestinationPolicy.MutationReadback.AMBIGUOUS,
            AdminDestinationPolicy.classifyStatusReadback(original, "HIDDEN", original, false))
        assertEquals(AdminDestinationPolicy.MutationReadback.CONFLICT,
            AdminDestinationPolicy.classifyStatusReadback(original, "HIDDEN", original.copy(name = "Berubah"), false))
        assertFalse(AdminDestinationPolicy.unchangedDestinationContent(original, original.copy(slug = "slug-baru")))
        assertFalse(AdminDestinationPolicy.unchangedDestinationContent(original, original.copy(createdAt = "lain")))
    }

    @Test fun permanentDeletionRequiresArchivedAndVerifiedEmptyMediaDependencies() {
        assertTrue(AdminDestinationPolicy.canPermanentlyDelete("ARCHIVED", true, 0, true, 0))
        assertFalse(AdminDestinationPolicy.canPermanentlyDelete("DRAFT", true, 0, true, 0))
        assertFalse(AdminDestinationPolicy.canPermanentlyDelete("ARCHIVED", true, 1, true, 0))
        assertFalse(AdminDestinationPolicy.canPermanentlyDelete("ARCHIVED", true, 0, true, 1))
        assertFalse(AdminDestinationPolicy.canPermanentlyDelete("ARCHIVED", false, 0, true, 0))
        assertFalse(AdminDestinationPolicy.canPermanentlyDelete("ARCHIVED", true, 0, false, 0))
        assertFalse(AdminDestinationPolicy.canPermanentlyDelete("ARCHIVED", true, null, true, 0))
    }

    private fun statuses(status: AdminDestinationPolicy.Status) = AdminDestinationPolicy.filter(rows,
        AdminDestinationPolicy.Filters(status = status)).map { it.publicationStatus }
}
