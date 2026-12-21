package com.example.bandoora

import java.util.Locale

/** Pure policy for the five-slot featured module. Input must be a complete, verified Admin read. */
object AdminFeaturedPolicy {
    const val MAX_FEATURED = 5

    enum class MoveDirection(val rpcValue: String) { UP("UP"), DOWN("DOWN") }
    data class MoveRequest(
        val destination: RemoteDestinationDto,
        val neighbor: RemoteDestinationDto,
        val direction: MoveDirection
    )

    data class Lists(
        val featured: List<RemoteDestinationDto>,
        val eligible: List<RemoteDestinationDto>,
        val canAdd: Boolean
    )

    fun lists(rows: List<RemoteDestinationDto>): Lists {
        val featured = rows.asSequence()
            .filter { it.publicationStatus == "PUBLISHED" && it.featuredOrder != null }
            .sortedWith(compareBy<RemoteDestinationDto> { it.featuredOrder }.thenBy { it.id })
            .toList()
        val eligible = rows.asSequence()
            .filter { it.publicationStatus == "PUBLISHED" && it.featuredOrder == null }
            .sortedWith(compareBy<RemoteDestinationDto> { it.name.trim().lowercase(Locale.ROOT) }.thenBy { it.id })
            .toList()
        return Lists(featured, eligible, featured.size < MAX_FEATURED)
    }

    fun search(rows: List<RemoteDestinationDto>, query: String): List<RemoteDestinationDto> {
        val normalized = normalize(query)
        if (normalized.isEmpty()) return rows
        return rows.filter { row ->
            listOf(row.name, row.region.name, row.category.name).any { normalize(it).contains(normalized) }
        }
    }

    fun emptySlotNumbers(rows: List<RemoteDestinationDto>): List<Int> {
        val occupied = rows.asSequence()
            .filter { it.publicationStatus == "PUBLISHED" }
            .mapNotNull { it.featuredOrder }
            .toSet()
        return (1..MAX_FEATURED).filterNot(occupied::contains)
    }

    fun moveRequest(
        orderedFeatured: List<RemoteDestinationDto>,
        destinationId: String,
        direction: MoveDirection
    ): MoveRequest? {
        val ordered = orderedFeatured
            .filter { it.publicationStatus == "PUBLISHED" && it.featuredOrder != null }
            .sortedWith(compareBy<RemoteDestinationDto> { it.featuredOrder }.thenBy { it.id })
        val index = ordered.indexOfFirst { it.id == destinationId }
        if (index < 0) return null
        val neighborIndex = if (direction == MoveDirection.UP) index - 1 else index + 1
        val neighbor = ordered.getOrNull(neighborIndex) ?: return null
        return MoveRequest(ordered[index], neighbor, direction)
    }

    fun appendOrder(rows: List<RemoteDestinationDto>): Int? {
        val current = rows.filter { it.publicationStatus == "PUBLISHED" && it.featuredOrder != null }
        if (current.size >= MAX_FEATURED) return null
        val occupied = current.mapNotNull { it.featuredOrder }.toSet()
        return (1..MAX_FEATURED).firstOrNull { it !in occupied }
    }

    /** Server-equivalent dense ranks for a complete ordered read, used for local policy parity tests. */
    fun compactedOrders(rows: List<RemoteDestinationDto>): Map<String, Int> = rows.asSequence()
        .filter { it.publicationStatus == "PUBLISHED" && it.featuredOrder != null }
        .sortedWith(compareBy<RemoteDestinationDto> { it.featuredOrder }.thenBy { it.id })
        .mapIndexed { index, row -> row.id to index + 1 }
        .toMap()

    /** Confirms a committed adjacent move after the server has also compacted sparse legacy ranks. */
    fun moveApplied(rows: List<RemoteDestinationDto>, request: MoveRequest): Boolean {
        val actual = rows.asSequence()
            .filter { it.publicationStatus == "PUBLISHED" && it.featuredOrder != null }
            .sortedWith(compareBy<RemoteDestinationDto> { it.featuredOrder }.thenBy { it.id })
            .toList()
        val destinationIndex = actual.indexOfFirst { it.id == request.destination.id }
        val neighborIndex = actual.indexOfFirst { it.id == request.neighbor.id }
        val originalDestinationOrder = request.destination.featuredOrder ?: return false
        val originalNeighborOrder = request.neighbor.featuredOrder ?: return false
        if (destinationIndex < 0 || neighborIndex < 0 ||
            kotlin.math.abs(destinationIndex - neighborIndex) != 1 ||
            originalDestinationOrder == originalNeighborOrder ||
            actual.mapNotNull { it.featuredOrder } != (1..actual.size).toList()) return false

        return when (request.direction) {
            MoveDirection.UP -> originalDestinationOrder > originalNeighborOrder && destinationIndex < neighborIndex
            MoveDirection.DOWN -> originalDestinationOrder < originalNeighborOrder && destinationIndex > neighborIndex
        }
    }

    fun desiredStateReached(row: RemoteDestinationDto?, featured: Boolean): Boolean =
        row != null && (row.featuredOrder != null) == featured

    private fun normalize(value: String): String = value.trim().lowercase(Locale.ROOT).replace(Regex("\\s+"), " ")
}
