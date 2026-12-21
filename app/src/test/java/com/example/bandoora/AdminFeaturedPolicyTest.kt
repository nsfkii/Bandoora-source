package com.example.bandoora

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AdminFeaturedPolicyTest {
    private fun destination(id: Int, name: String, status: String, order: Int? = null) = RemoteDestinationDto(
        id = "00000000-0000-0000-0000-${id.toString().padStart(12, '0')}",
        name = name, slug = "slug-$id", shortDescription = null, fullDescription = null,
        regionCode = "kota-bandung", categoryCode = "rekreasi", address = null, priceType = "FREE",
        priceInformation = null, facilities = emptyList(), operatingHours = null, operationalStatus = "UNKNOWN",
        publicationStatus = status, latitude = null, longitude = null, featuredOrder = order,
        createdAt = "2026-12-17T00:00:00Z", updatedAt = "2026-12-17T00:00:00Z",
        region = RemoteReferenceDto("kota-bandung", "Kota Bandung"),
        category = RemoteReferenceDto("rekreasi", "Rekreasi")
    )

    @Test fun onlyPublishedRowsCanBeListedAsFeaturedOrEligible() {
        val result = AdminFeaturedPolicy.lists(listOf(
            destination(1, "Draft", "DRAFT", 1), destination(2, "Hidden", "HIDDEN"),
            destination(3, "Archived", "ARCHIVED"), destination(4, "Published", "PUBLISHED")
        ))
        assertTrue(result.featured.isEmpty())
        assertEquals(listOf("Published"), result.eligible.map { it.name })
    }

    @Test fun featuredOrderAndEligibleNamesAreDeterministic() {
        val rows = listOf(
            destination(3, "Zeta", "PUBLISHED"), destination(2, "Beta", "PUBLISHED", 2),
            destination(1, "Alpha", "PUBLISHED", 1), destination(4, "Aster", "PUBLISHED")
        )
        val lists = AdminFeaturedPolicy.lists(rows)
        assertEquals(listOf("Alpha", "Beta"), lists.featured.map { it.name })
        assertEquals(listOf("Aster", "Zeta"), lists.eligible.map { it.name })
        assertTrue(lists.canAdd)
    }

    @Test fun appendFillsTheLowestFreeSlotAfterSparseRemovalAndPreservesDestination() {
        val rows = listOf(destination(1, "A", "PUBLISHED", 1), destination(2, "B", "PUBLISHED", 3))
        assertEquals(2, AdminFeaturedPolicy.appendOrder(rows))
        val atCapacity = (1..5).map { destination(it, "D$it", "PUBLISHED", it) }
        assertNull(AdminFeaturedPolicy.appendOrder(atCapacity))
        val unfeatured = rows.first().copy(featuredOrder = null)
        assertTrue(AdminFeaturedPolicy.desiredStateReached(unfeatured, false))
        assertEquals(rows.first().id, unfeatured.id)
        assertEquals("PUBLISHED", unfeatured.publicationStatus)
    }

    @Test fun desiredMembershipReadbackHandlesAmbiguousReplay() {
        val row = destination(9, "Published", "PUBLISHED", 1)
        assertTrue(AdminFeaturedPolicy.desiredStateReached(row, true))
        assertFalse(AdminFeaturedPolicy.desiredStateReached(row, false))
        assertFalse(AdminFeaturedPolicy.desiredStateReached(null, true))
    }

    @Test fun capacitySupportsZeroThroughFiveAndShowsRemainingSlots() {
        for (count in 0..5) {
            val rows = (1..count).map { destination(it, "Dest $it", "PUBLISHED", it) }
            val lists = AdminFeaturedPolicy.lists(rows)
            assertEquals(count, lists.featured.size)
            assertEquals(count < 5, lists.canAdd)
            assertEquals((count + 1..5).toList(), AdminFeaturedPolicy.emptySlotNumbers(rows))
        }
        assertEquals(emptyList<Int>(), AdminFeaturedPolicy.emptySlotNumbers((1..5).map { destination(it, "D$it", "PUBLISHED", it) }))
    }

    @Test fun fifthDestinationAppendsAndSixthIsRejected() {
        val fourAndCandidate = (1..4).map { destination(it, "D$it", "PUBLISHED", it) } + destination(5, "D5", "PUBLISHED")
        assertEquals(5, AdminFeaturedPolicy.appendOrder(fourAndCandidate))
        val atCapacity = fourAndCandidate.map { if (it.id.endsWith("000000000005")) it.copy(featuredOrder = 5) else it }
        assertNull(AdminFeaturedPolicy.appendOrder(atCapacity + destination(6, "D6", "PUBLISHED")))
    }

    @Test fun searchMatchesNormalizedNameRegionAndCategory() {
        val rows = listOf(
            destination(1, "Kawah Putih", "PUBLISHED", 1),
            destination(2, "Orchid", "PUBLISHED"),
            destination(3, "Draft", "DRAFT")
        )
        assertEquals(listOf("Kawah Putih"), AdminFeaturedPolicy.search(rows, "  KAWAH   putih ").map { it.name })
        assertEquals(listOf("Kawah Putih", "Orchid", "Draft"), AdminFeaturedPolicy.search(rows, "Kota Bandung").map { it.name })
        assertEquals(listOf("Kawah Putih", "Orchid", "Draft"), AdminFeaturedPolicy.search(rows, "rekreasi").map { it.name })
    }

    @Test fun moveControlsChooseAdjacentRowsAcrossOrderGapsAndRespectEdges() {
        val first = destination(1, "First", "PUBLISHED", 1)
        val second = destination(2, "Second", "PUBLISHED", 4)
        val third = destination(3, "Third", "PUBLISHED", 9)
        val notFeatured = destination(4, "Eligible", "PUBLISHED")
        val rows = listOf(third, notFeatured, first, second)

        assertNull(AdminFeaturedPolicy.moveRequest(rows, first.id, AdminFeaturedPolicy.MoveDirection.UP))
        assertNull(AdminFeaturedPolicy.moveRequest(rows, third.id, AdminFeaturedPolicy.MoveDirection.DOWN))
        val movingThirdUp = AdminFeaturedPolicy.moveRequest(rows, third.id, AdminFeaturedPolicy.MoveDirection.UP)
        assertEquals("Second", movingThirdUp?.neighbor?.name)
        assertEquals(9, movingThirdUp?.destination?.featuredOrder)
        assertEquals(4, movingThirdUp?.neighbor?.featuredOrder)
        assertEquals(AdminFeaturedPolicy.MoveDirection.UP, movingThirdUp?.direction)

        val movingFirstDown = AdminFeaturedPolicy.moveRequest(rows, first.id, AdminFeaturedPolicy.MoveDirection.DOWN)
        assertEquals("Second", movingFirstDown?.neighbor?.name)
        assertNull(AdminFeaturedPolicy.moveRequest(rows, notFeatured.id, AdminFeaturedPolicy.MoveDirection.UP))
    }

    @Test fun compactionPreservesRelativeOrderAfterFirstMiddleAndLastRemoval() {
        val original = (1..5).map { destination(it, "D$it", "PUBLISHED", it) }
        for (removedId in listOf(original.first().id, original[2].id, original.last().id)) {
            val remaining = original.filterNot { it.id == removedId }
            val expected = remaining.mapIndexed { index, row -> row.id to index + 1 }.toMap()
            assertEquals(expected, AdminFeaturedPolicy.compactedOrders(remaining))
        }
    }

    @Test fun removingOnlyFeaturedItemLeavesNoRanksAndNextAddStartsAtOne() {
        val only = destination(1, "Only", "PUBLISHED", 4)
        val removed = only.copy(featuredOrder = null)
        assertTrue(AdminFeaturedPolicy.compactedOrders(listOf(removed)).isEmpty())
        assertEquals(1, AdminFeaturedPolicy.appendOrder(listOf(removed)))
    }

    @Test fun moveReadbackAcceptsDenseCompactionOfSparseLegacyRanks() {
        val first = destination(1, "First", "PUBLISHED", 1)
        val moving = destination(2, "Moving", "PUBLISHED", 4)
        val neighbor = destination(3, "Neighbor", "PUBLISHED", 3)
        val last = destination(4, "Last", "PUBLISHED", 6)
        val before = listOf(first, moving, neighbor, last)
        val request = AdminFeaturedPolicy.moveRequest(before, moving.id, AdminFeaturedPolicy.MoveDirection.UP)!!
        val after = listOf(
            first.copy(featuredOrder = 1), moving.copy(featuredOrder = 2),
            neighbor.copy(featuredOrder = 3), last.copy(featuredOrder = 4)
        )
        assertTrue(AdminFeaturedPolicy.moveApplied(after, request))
        assertFalse(AdminFeaturedPolicy.moveApplied(before, request))

        val movingDown = AdminFeaturedPolicy.moveRequest(before, neighbor.id, AdminFeaturedPolicy.MoveDirection.DOWN)!!
        val afterDown = listOf(
            first.copy(featuredOrder = 1), moving.copy(featuredOrder = 2),
            neighbor.copy(featuredOrder = 3), last.copy(featuredOrder = 4)
        )
        assertTrue(AdminFeaturedPolicy.moveApplied(afterDown, movingDown))
        assertFalse(AdminFeaturedPolicy.moveApplied(before, movingDown))
    }
}
