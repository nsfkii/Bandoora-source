package com.example.bandoora

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.postgrest.from
import io.github.jan.supabase.postgrest.query.Columns
import io.github.jan.supabase.postgrest.query.Order
import io.github.jan.supabase.storage.storage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.util.UUID

@Serializable
data class PublicDestinationImageMetadata(
    val id: String,
    @SerialName("destination_id") val destinationId: String,
    @SerialName("storage_object_path") val storageObjectPath: String,
    @SerialName("image_kind") val imageKind: String,
    val slot: Int
)

object PublicDestinationPhotoPolicy {
    fun eligibleDestination(destination: Destination?, allowed: Map<String, String>): Boolean {
        if (destination == null || destination.publicationStatus != "PUBLISHED" || !destination.statusPublikasi) return false
        val canonical = destination.id.toCanonicalUuid() ?: return false
        return canonical == destination.id && allowed[canonical] == destination.updatedAt
    }

    fun validMetadata(row: PublicDestinationImageMetadata, allowedDestinationIds: Set<String>): Boolean {
        val destinationId = row.destinationId.toCanonicalUuid() ?: return false
        if (destinationId !in allowedDestinationIds || row.id.toCanonicalUuid() == null) return false
        val validSlot = (row.imageKind == "MAIN" && row.slot == 0) ||
            (row.imageKind == "GALLERY" && row.slot in 1..3)
        if (!validSlot) return false
        val path = row.storageObjectPath
        val expression = Regex(
            "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}/[a-z0-9][a-z0-9_-]{0,60}-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\\.jpg"
        )
        return path.matches(expression) && path.substringBefore('/') == destinationId
    }

    fun ordered(rows: List<PublicDestinationImageMetadata>): List<PublicDestinationImageMetadata> = rows
        .distinctBy { it.imageKind to it.slot }
        .sortedWith(compareBy<PublicDestinationImageMetadata> { if (it.imageKind == "MAIN") 0 else 1 }.thenBy { it.slot })

    fun gallerySlots(rows: List<PublicDestinationImageMetadata>): List<PublicDestinationImageMetadata> =
        ordered(rows).filter { it.imageKind == "GALLERY" && it.slot in 1..3 }

    fun presentationState(read: PublicDestinationPhotoList): PublicPhotoPresentationState = when (read) {
        PublicDestinationPhotoList.NotPublic -> PublicPhotoPresentationState.NOT_PUBLIC
        PublicDestinationPhotoList.Unavailable -> PublicPhotoPresentationState.UNAVAILABLE
        is PublicDestinationPhotoList.Available -> if (read.photos.isEmpty()) PublicPhotoPresentationState.NO_PHOTO else PublicPhotoPresentationState.HAS_PHOTOS
    }

    fun hasUniqueSlots(rows: List<PublicDestinationImageMetadata>): Boolean =
        rows.map { it.imageKind to it.slot }.toSet().size == rows.size

    fun cacheKey(destinationId: String, objectPath: String): String = "$destinationId|$objectPath"

    fun mayApplyResult(
        requestedId: String,
        requestedUpdatedAt: String,
        current: Destination?
    ): Boolean = current?.id == requestedId && current.updatedAt == requestedUpdatedAt &&
        current.publicationStatus == "PUBLISHED" && current.statusPublikasi

    private fun String.toCanonicalUuid(): String? = runCatching {
        UUID.fromString(this).toString().takeIf { it.equals(this, ignoreCase = true) }?.lowercase()
    }.getOrNull()
}

enum class PublicPhotoPresentationState { HAS_PHOTOS, NO_PHOTO, UNAVAILABLE, NOT_PUBLIC }

sealed interface PublicPhotoMetadataRead {
    data class Success(val byDestination: Map<String, List<PublicDestinationImageMetadata>>) : PublicPhotoMetadataRead
    data object Unavailable : PublicPhotoMetadataRead
    data object InvalidResponse : PublicPhotoMetadataRead
}

sealed interface PublicDestinationPhotoList {
    data class Available(val photos: List<PublicDestinationImageMetadata>) : PublicDestinationPhotoList
    data object NotPublic : PublicDestinationPhotoList
    data object Unavailable : PublicDestinationPhotoList
}

/** Public-only reads. Results are allowlisted against the current PUBLISHED snapshot even for an Admin JWT. */
class PublicDestinationPhotoRepository(
    private val clientProvider: () -> SupabaseClient? = SupabaseClientProvider::clientOrNull
) {
    private val metadataMutex = Mutex()
    private var metadataFingerprint: String? = null
    private var failedFingerprint: String? = null
    private var failedAtMillis: Long = 0L
    private var metadataByDestination: Map<String, List<PublicDestinationImageMetadata>> = emptyMap()
    private val downloadMutex = Mutex()
    private val downloads = mutableMapOf<String, kotlinx.coroutines.Deferred<ByteArray?>>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val bytesCache = object : LruCache<String, ByteArray>(MAX_MEMORY_BYTES) {
        override fun sizeOf(key: String, value: ByteArray): Int = value.size
    }

    suspend fun photosFor(destination: Destination): PublicDestinationPhotoList {
        val snapshot = DestinationRepository.currentPublicSnapshot() ?: return PublicDestinationPhotoList.Unavailable
        val allowed = snapshot.destinations.associate { it.id to it.updatedAt }
        if (!PublicDestinationPhotoPolicy.eligibleDestination(destination, allowed)) return PublicDestinationPhotoList.NotPublic
        val ids = allowed.keys.sorted()
        if (ids.isEmpty()) return PublicDestinationPhotoList.Available(emptyList())
        val fingerprint = ids.joinToString("|") { "$it:${allowed[it]}" }
        return metadataMutex.withLock {
            if (metadataFingerprint != fingerprint) {
                if (failedFingerprint == fingerprint && System.currentTimeMillis() - failedAtMillis < METADATA_RETRY_MILLIS) {
                    return@withLock PublicDestinationPhotoList.Unavailable
                }
                when (val read = fetchMetadata(ids)) {
                    is PublicPhotoMetadataRead.Success -> {
                        metadataByDestination = read.byDestination
                        metadataFingerprint = fingerprint
                        failedFingerprint = null
                        val validKeys = read.byDestination.values.flatten().map {
                            PublicDestinationPhotoPolicy.cacheKey(it.destinationId, it.storageObjectPath)
                        }.toSet()
                        synchronized(bytesCache) {
                            bytesCache.snapshot().keys.filter { it !in validKeys }.forEach(bytesCache::remove)
                        }
                    }
                    PublicPhotoMetadataRead.Unavailable, PublicPhotoMetadataRead.InvalidResponse -> {
                        failedFingerprint = fingerprint
                        failedAtMillis = System.currentTimeMillis()
                        return@withLock PublicDestinationPhotoList.Unavailable
                    }
                }
            }
            if (!PublicDestinationPhotoPolicy.eligibleDestination(destination, allowed)) PublicDestinationPhotoList.NotPublic
            else PublicDestinationPhotoList.Available(metadataByDestination[destination.id].orEmpty())
        }
    }

    suspend fun loadBytes(destination: Destination, metadata: PublicDestinationImageMetadata): ByteArray? {
        val key = PublicDestinationPhotoPolicy.cacheKey(destination.id, metadata.storageObjectPath)
        if (!isCurrentPublic(destination) || metadata.destinationId != destination.id ||
            !PublicDestinationPhotoPolicy.validMetadata(metadata, setOf(destination.id))) return null
        val currentPhotos = photosFor(destination) as? PublicDestinationPhotoList.Available ?: return null
        if (currentPhotos.photos.none { it.id == metadata.id && it.storageObjectPath == metadata.storageObjectPath }) return null
        synchronized(bytesCache) { bytesCache.get(key) }?.let { return it }
        val deferred = downloadMutex.withLock {
            synchronized(bytesCache) { bytesCache.get(key) }?.let { return it }
            downloads[key] ?: scope.async { downloadExact(metadata.storageObjectPath) }.also { downloads[key] = it }
        }
        return try {
            deferred.await()?.also { bytes ->
                if (isCurrentPublic(destination)) synchronized(bytesCache) { bytesCache.put(key, bytes) }
            }
        } finally {
            if (deferred.isCompleted) downloadMutex.withLock { if (downloads[key] === deferred) downloads.remove(key) }
        }
    }

    suspend fun decodeForView(bytes: ByteArray, maxEdge: Int): Bitmap? = withContext(Dispatchers.Default) {
        if (bytes.isEmpty() || bytes.size > MAX_OBJECT_BYTES) return@withContext null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@withContext null
        var sample = 1
        while (maxOf(bounds.outWidth / sample, bounds.outHeight / sample) > maxEdge) sample *= 2
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
    }

    suspend fun invalidateNonPublic() {
        val allowed = DestinationRepository.currentPublicSnapshot()?.destinations?.map { it.id }?.toSet().orEmpty()
        metadataMutex.withLock {
            metadataByDestination = metadataByDestination.filterKeys { it in allowed }
            synchronized(bytesCache) {
                bytesCache.snapshot().keys.filter { key -> key.substringBefore('|') !in allowed }.forEach(bytesCache::remove)
            }
        }
    }

    suspend fun invalidateDestination(destinationId: String) {
        val canonical = runCatching { UUID.fromString(destinationId).toString() }.getOrNull() ?: return
        metadataMutex.withLock {
            metadataByDestination = metadataByDestination - canonical
            metadataFingerprint = null
            failedFingerprint = null
            downloadMutex.withLock {
                downloads.filterKeys { it.substringBefore('|') == canonical }.values.forEach { it.cancel() }
                downloads.keys.filter { it.substringBefore('|') == canonical }.forEach(downloads::remove)
            }
            synchronized(bytesCache) {
                bytesCache.snapshot().keys.filter { it.substringBefore('|') == canonical }.forEach(bytesCache::remove)
            }
        }
    }

    private suspend fun fetchMetadata(ids: List<String>): PublicPhotoMetadataRead {
        if (ids.isEmpty()) return PublicPhotoMetadataRead.Success(emptyMap())
        val client = clientProvider() ?: return PublicPhotoMetadataRead.Unavailable
        return try {
            val rows = client.from("destination_images").select(
                columns = Columns.raw("id,destination_id,storage_object_path,image_kind,slot")
            ) {
                filter { isIn("destination_id", ids) }
                order("slot", Order.ASCENDING)
            }.decodeList<PublicDestinationImageMetadata>()
            val allowed = ids.toSet()
            if (rows.size > ids.size * 4 || rows.any { !PublicDestinationPhotoPolicy.validMetadata(it, allowed) }) {
                return PublicPhotoMetadataRead.InvalidResponse
            }
            val grouped = rows.groupBy { it.destinationId }
            if (grouped.values.any { !PublicDestinationPhotoPolicy.hasUniqueSlots(it) }) return PublicPhotoMetadataRead.InvalidResponse
            PublicPhotoMetadataRead.Success(allowed.associateWith { id -> PublicDestinationPhotoPolicy.ordered(grouped[id].orEmpty()) })
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            PublicPhotoMetadataRead.Unavailable
        }
    }

    private suspend fun downloadExact(path: String): ByteArray? {
        val client = clientProvider() ?: return null
        return try {
            client.storage[BUCKET].downloadAuthenticated(path)
                .takeIf { it.isNotEmpty() && it.size.toLong() <= MAX_OBJECT_BYTES }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    private fun isCurrentPublic(destination: Destination): Boolean =
        PublicDestinationPhotoPolicy.mayApplyResult(
            destination.id, destination.updatedAt, DestinationRepository.findPublicById(destination.id)
        )

    companion object {
        const val MAX_OBJECT_BYTES = 4L * 1024 * 1024
        const val MAX_MEMORY_BYTES = 12 * 1024 * 1024
        const val BUCKET = "bandoora-destination-images"
        private const val METADATA_RETRY_MILLIS = 30_000L
    }
}

/** View binding uses per-view tokens so recycled or stale requests cannot paint another destination's photo. */
object PublicDestinationPhotoUi {
    private val repository = PublicDestinationPhotoRepository()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun invalidateDestination(destinationId: String) {
        scope.launch { repository.invalidateDestination(destinationId) }
    }

    fun setAspectRatio(view: android.view.View, widthOverHeight: Float) {
        view.post {
            val width = view.width
            if (width > 0) view.layoutParams?.let { params ->
                val height = (width / widthOverHeight).toInt().coerceAtLeast(1)
                if (params.height != height) { params.height = height; view.layoutParams = params }
            }
        }
    }

    fun bindCard(
        context: Context,
        frame: android.widget.FrameLayout,
        destination: Destination,
        fallbackView: android.view.View? = null,
        fallbackText: String = "FOTO WISATA"
    ) {
        val image = (frame.getTag(R.id.public_photo_image) as? android.widget.ImageView) ?: android.widget.ImageView(context).apply {
            scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
            contentDescription = "Foto ${destination.nama}"
        }.also {
            frame.addView(it, 0, android.widget.FrameLayout.LayoutParams(-1, -1))
            frame.setTag(R.id.public_photo_image, it)
        }
        val fallback = fallbackView ?: (frame.getTag(R.id.public_photo_fallback) as? android.view.View) ?: android.widget.TextView(context).apply {
            text = fallbackText
            gravity = android.view.Gravity.CENTER
            setTextColor(context.getColor(R.color.text_secondary))
            textSize = 10f
            contentDescription = "Foto ${destination.nama} belum tersedia"
        }.also {
            frame.addView(it, minOf(1, frame.childCount), android.widget.FrameLayout.LayoutParams(-1, -1))
            frame.setTag(R.id.public_photo_fallback, it)
        }
        bindMain(context, frame, destination, image, fallback)
    }

    fun bindMain(
        context: Context,
        frame: android.widget.FrameLayout,
        destination: Destination,
        image: android.widget.ImageView,
        fallback: android.view.View,
        maxEdge: Int = 900
    ) {
        val token = Any()
        image.tag = token
        image.setImageDrawable(null)
        image.visibility = android.view.View.VISIBLE
        fallback.visibility = android.view.View.VISIBLE
        val allowed = DestinationRepository.currentPublicSnapshot()?.destinations.orEmpty()
            .associate { it.id to it.updatedAt }
        if (!PublicDestinationPhotoPolicy.eligibleDestination(destination, allowed)) {
            setFallback(fallback, "Destinasi ini tidak tersedia untuk publik")
            return
        }
        scope.async {
            val photoRead = repository.photosFor(destination)
            if (photoRead !is PublicDestinationPhotoList.Available) {
                frame.post { if (image.tag === token) setFallback(fallback, "Foto belum dapat dimuat") }
                return@async
            }
            val main = photoRead.photos.firstOrNull { it.imageKind == "MAIN" && it.slot == 0 }
                ?: run {
                    frame.post { if (image.tag === token) setFallback(fallback, "Foto belum tersedia") }
                    return@async
                }
            bindLoadedPhoto(frame, image, fallback, destination, main, maxEdge, token)
        }
    }

    suspend fun photosFor(destination: Destination): PublicDestinationPhotoList = repository.photosFor(destination)

    suspend fun invalidateForCurrentPublicSnapshot() = repository.invalidateNonPublic()

    fun bindPhoto(
        frame: android.widget.FrameLayout,
        image: android.widget.ImageView,
        fallback: android.view.View,
        destination: Destination,
        metadata: PublicDestinationImageMetadata,
        maxEdge: Int = 900,
        fitCenter: Boolean = false
    ) {
        val token = Any()
        image.tag = token
        image.setImageDrawable(null)
        fallback.visibility = android.view.View.VISIBLE
        image.scaleType = if (fitCenter) android.widget.ImageView.ScaleType.FIT_CENTER else android.widget.ImageView.ScaleType.CENTER_CROP
        scope.async {
            val loaded = bindLoadedPhoto(frame, image, fallback, destination, metadata, maxEdge, token)
            if (!loaded) frame.post { if (image.tag === token) setFallback(fallback, "Foto belum dapat dimuat") }
        }
    }

    suspend fun loadBitmap(destination: Destination, metadata: PublicDestinationImageMetadata, maxEdge: Int): Bitmap? {
        val bytes = repository.loadBytes(destination, metadata) ?: return null
        return repository.decodeForView(bytes, maxEdge)
    }

    private suspend fun bindLoadedPhoto(
        frame: android.widget.FrameLayout,
        image: android.widget.ImageView,
        fallback: android.view.View,
        destination: Destination,
        metadata: PublicDestinationImageMetadata,
        maxEdge: Int,
        token: Any
    ): Boolean {
        val bytes = repository.loadBytes(destination, metadata) ?: return false
        val bitmap = repository.decodeForView(bytes, maxEdge) ?: return false
        frame.post {
            if (image.tag !== token || !PublicDestinationPhotoPolicy.mayApplyResult(
                    destination.id, destination.updatedAt, DestinationRepository.findPublicById(destination.id)
                )
            ) {
                bitmap.recycle()
                return@post
            }
            image.setImageBitmap(bitmap)
            fallback.visibility = android.view.View.GONE
        }
        return true
    }

    private fun setFallback(fallback: android.view.View, description: String) {
        fallback.visibility = android.view.View.VISIBLE
        fallback.contentDescription = description
        if (fallback is android.widget.TextView) {
            fallback.text = when (description) {
                "Foto belum tersedia" -> "FOTO WISATA"
                "Foto belum dapat dimuat" -> "FOTO BELUM DAPAT DIMUAT"
                else -> "FOTO TIDAK TERSEDIA"
            }
        }
    }

    fun clear(image: android.widget.ImageView, fallback: android.view.View) {
        image.tag = null
        image.setImageDrawable(null)
        fallback.visibility = android.view.View.VISIBLE
    }
}
