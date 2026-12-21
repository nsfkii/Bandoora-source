package com.example.bandoora

import java.util.Locale
import java.time.Instant

/** Pure list policy; the caller must provide the complete verified Admin dataset. */
object AdminDestinationPolicy {
    enum class Status(val wire: String, val label: String) {
        ALL("", "Semua status"), PUBLISHED("PUBLISHED", "Dipublikasikan"),
        DRAFT("DRAFT", "Draft"), HIDDEN("HIDDEN", "Disembunyikan"), ARCHIVED("ARCHIVED", "Diarsipkan")
    }
    enum class Sort(val label: String) { NEWEST("Terbaru"), OLDEST("Terlama"), NAME_ASC("Nama A–Z"), NAME_DESC("Nama Z–A") }
    data class Filters(val query: String = "", val region: String? = null, val category: String? = null,
                       val status: Status = Status.ALL, val sort: Sort = Sort.NEWEST)
    enum class Content { LOADING, READY, EMPTY, ERROR }

    enum class PublicationAction(val target: String?, val label: String, val explanation: String) {
        PUBLISH("PUBLISHED", "Publikasikan", "Wisata akan terlihat di aplikasi publik setelah data diperbarui. Pastikan foto utama sudah siap untuk pengunjung."),
        HIDE("HIDDEN", "Sembunyikan", "Wisata tidak lagi tampil pada permukaan publik. Urutan unggulan akan dihapus."),
        SHOW("PUBLISHED", "Tampilkan kembali", "Wisata akan kembali terlihat di aplikasi publik. Keanggotaan unggulan tidak dipulihkan."),
        ARCHIVE("ARCHIVED", "Arsipkan", "Wisata disembunyikan dan dapat dipulihkan ke Draft. Urutan unggulan akan dihapus."),
        RESTORE_DRAFT("DRAFT", "Pulihkan ke Draft", "Wisata kembali menjadi Draft dan tidak tampil di aplikasi publik."),
        DELETE(null, "Hapus permanen", "Penghapusan tidak dapat dibatalkan dan akan menghapus favorit yang merujuk ke wisata ini.")
    }

    fun actions(status: String): List<PublicationAction> = when (status) {
        "DRAFT" -> listOf(PublicationAction.PUBLISH, PublicationAction.ARCHIVE)
        "PUBLISHED" -> listOf(PublicationAction.HIDE, PublicationAction.ARCHIVE)
        "HIDDEN" -> listOf(PublicationAction.SHOW, PublicationAction.ARCHIVE)
        "ARCHIVED" -> listOf(PublicationAction.RESTORE_DRAFT, PublicationAction.DELETE)
        else -> emptyList()
    }

    fun canTransition(from: String, to: String): Boolean = actions(from).any { it.target == to }

    fun unchangedDestinationContent(a: RemoteDestinationDto, b: RemoteDestinationDto): Boolean =
        a.id == b.id && a.name == b.name && a.slug == b.slug &&
            a.shortDescription == b.shortDescription && a.fullDescription == b.fullDescription &&
            a.regionCode == b.regionCode && a.categoryCode == b.categoryCode && a.address == b.address &&
            a.priceType == b.priceType && a.priceInformation == b.priceInformation && a.facilities == b.facilities &&
            a.operatingHours == b.operatingHours && a.operationalStatus == b.operationalStatus &&
            a.latitude == b.latitude && a.longitude == b.longitude && a.createdAt == b.createdAt &&
            a.region == b.region && a.category == b.category

    enum class MutationReadback { CONFIRMED, REJECTED, CONFLICT, AMBIGUOUS }

    fun classifyStatusReadback(
        original: RemoteDestinationDto,
        targetStatus: String,
        latest: RemoteDestinationDto?,
        definitiveRejection: Boolean
    ): MutationReadback {
        if (latest == null) return MutationReadback.CONFLICT
        return when {
            latest.publicationStatus == targetStatus && latest.featuredOrder == null &&
                unchangedDestinationContent(original, latest) -> MutationReadback.CONFIRMED
            latest.updatedAt == original.updatedAt && latest.publicationStatus == original.publicationStatus &&
                latest.featuredOrder == original.featuredOrder && unchangedDestinationContent(original, latest) ->
                if (definitiveRejection) MutationReadback.REJECTED else MutationReadback.AMBIGUOUS
            else -> MutationReadback.CONFLICT
        }
    }

    fun canPermanentlyDelete(status: String, metadataCheckComplete: Boolean, imageMetadataCount: Int?, storageCheckComplete: Boolean, objectCount: Int?): Boolean =
        status == "ARCHIVED" && metadataCheckComplete && imageMetadataCount == 0 && storageCheckComplete && objectCount == 0

    fun filter(rows: List<RemoteDestinationDto>, filters: Filters): List<RemoteDestinationDto> {
        val query = normalize(filters.query)
        val selected = rows.filter { row ->
            (query.isEmpty() || listOf(row.name, row.region.name, row.category.name).any { normalize(it).contains(query) }) &&
                (filters.region == null || row.regionCode == filters.region) &&
                (filters.category == null || row.categoryCode == filters.category) &&
                (filters.status == Status.ALL || row.publicationStatus == filters.status.wire)
        }
        val byName = compareBy<RemoteDestinationDto>({ normalize(it.name) }, { it.id })
        return when (filters.sort) {
            Sort.NAME_ASC -> selected.sortedWith(byName)
            Sort.NAME_DESC -> selected.sortedWith(byName.reversed())
            Sort.NEWEST -> selected.sortedWith(compareByDescending<RemoteDestinationDto> { it.updatedAt.toEpochMillis() }.thenBy { it.id })
            Sort.OLDEST -> selected.sortedWith(compareBy<RemoteDestinationDto> { it.updatedAt.toEpochMillis() }.thenBy { it.id })
        }
    }

    fun statusFromIntent(value: String?): Status = Status.values().firstOrNull { it.wire == value } ?: Status.ALL
    fun dashboardStatus(value: Status): Status = value
    fun dashboardFilters(value: Status): Filters = Filters(status = dashboardStatus(value))
    fun initialFilters(dashboardReset: Boolean, dashboardStatusWire: String?, restored: Filters?): Filters =
        if (dashboardReset) dashboardFilters(statusFromIntent(dashboardStatusWire)) else restored ?: Filters()
    fun isCurrentSpinnerSelection(callbackPosition: Int, currentPosition: Int): Boolean = callbackPosition == currentPosition
    fun content(loading: Boolean, failed: Boolean, count: Int): Content = when {
        loading -> Content.LOADING
        failed -> Content.ERROR
        count == 0 -> Content.EMPTY
        else -> Content.READY
    }
    fun statusLabel(value: String): String = when (value) {
        "PUBLISHED" -> "Dipublikasikan"; "DRAFT" -> "Draft"; "HIDDEN" -> "Disembunyikan"; "ARCHIVED" -> "Diarsipkan"; else -> value
    }
    fun operationalLabel(value: String): String = when (value) {
        "OPEN" -> "Buka"; "TEMPORARILY_CLOSED" -> "Tutup sementara"; else -> "Status belum diketahui"
    }
    fun normalize(value: String): String = value.trim().lowercase(Locale.ROOT).replace(Regex("\\s+"), " ")
    private fun String.toEpochMillis(): Long = runCatching { Instant.parse(this).toEpochMilli() }.getOrDefault(Long.MIN_VALUE)
}
