package com.example.bandoora

import java.util.Locale

/** Shared text matching for public destination search surfaces. */
object DestinationSearch {

    fun searchPublic(query: String, destinations: Iterable<Destination> = DestinationRepository.destinations): List<Destination> {
        val normalizedQuery = normalize(query)
        return destinations.filter { destination ->
            destination.statusPublikasi &&
                matchesNormalized(destination, normalizedQuery)
        }
    }

    fun matchesQuery(destination: Destination, query: String): Boolean {
        return matchesNormalized(destination, normalize(query))
    }

    private fun matchesNormalized(
        destination: Destination,
        normalizedQuery: String
    ): Boolean {
        if (normalizedQuery.isEmpty()) return true

        return sequenceOf(
            destination.nama,
            destination.wilayah,
            destination.kategori
        ).any { normalize(it).contains(normalizedQuery) }
    }

    private fun normalize(value: String): String {
        return value.trim()
            .replace(Regex("\\s+"), " ")
            .lowercase(Locale.ROOT)
    }
}
