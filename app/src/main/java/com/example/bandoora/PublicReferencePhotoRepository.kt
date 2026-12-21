package com.example.bandoora

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import io.github.jan.supabase.SupabaseClient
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

/** Public reference image rules. Active pointers come only from the validated public snapshot. */
object PublicReferencePhotoPolicy {
    const val REGION = "REGION"
    const val CATEGORY = "CATEGORY"

    fun validReference(ownerType: String, row: RemoteReferenceDto): Boolean =
        row.code in codes(ownerType) && row.name.isNotBlank() &&
            (row.imageStoragePath == null || AdminReferenceMediaPolicy.validObjectPath(ownerType, row.code, row.imageStoragePath))

    fun activeReference(
        ownerType: String,
        ownerCode: String,
        path: String?,
        updatedAt: String?,
        snapshot: PublicDestinationSnapshot?
    ): Boolean {
        if (snapshot == null || path.isNullOrBlank() || updatedAt.isNullOrBlank()) return false
        if (ownerCode !in codes(ownerType) || !AdminReferenceMediaPolicy.validObjectPath(ownerType, ownerCode, path)) return false
        val rows = if (ownerType == REGION) snapshot.regions else if (ownerType == CATEGORY) snapshot.categories else return false
        val row = rows.singleOrNull { it.code == ownerCode } ?: return false
        return row.imageStoragePath == path && row.updatedAt == updatedAt && validReference(ownerType, row)
    }

    fun cacheKey(ownerType: String, ownerCode: String, path: String): String = "$ownerType|$ownerCode|$path"

    private fun codes(ownerType: String): Set<String> = when (ownerType) {
        REGION -> AdminReferenceMediaPolicy.regionCodes
        CATEGORY -> AdminReferenceMediaPolicy.categoryCodes
        else -> emptySet()
    }
}

/** Public-only loader. It has a separate bounded memory cache from Admin reference media. */
class PublicReferencePhotoRepository(
    private val clientProvider: () -> SupabaseClient? = SupabaseClientProvider::clientOrNull
) {
    companion object {
        const val BUCKET = "bandoora-reference-media"
        const val MAX_OBJECT_BYTES = 4 * 1024 * 1024
        private const val CACHE_BYTES = 8 * 1024 * 1024
        private const val MAX_DECODE_EDGE = 1200
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()
    private val downloads = mutableMapOf<String, kotlinx.coroutines.Deferred<ByteArray?>>()
    private val cache = object : LruCache<String, Bitmap>(CACHE_BYTES) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    suspend fun load(ownerType: String, ownerCode: String, path: String, updatedAt: String): Bitmap? {
        if (!PublicReferencePhotoPolicy.activeReference(ownerType, ownerCode, path, updatedAt, DestinationRepository.currentPublicSnapshot())) return null
        val key = PublicReferencePhotoPolicy.cacheKey(ownerType, ownerCode, path)
        synchronized(cache) { cache.get(key)?.takeUnless { it.isRecycled } }?.let { return it }
        val request = lock.withLock {
            synchronized(cache) { cache.get(key)?.takeUnless { it.isRecycled } }?.let { return it }
            downloads[key] ?: scope.async { download(path) }.also { downloads[key] = it }
        }
        val bytes = try { request.await() } finally {
            if (request.isCompleted) lock.withLock { if (downloads[key] === request) downloads.remove(key) }
        } ?: return null
        if (!PublicReferencePhotoPolicy.activeReference(ownerType, ownerCode, path, updatedAt, DestinationRepository.currentPublicSnapshot())) return null
        val bitmap = decode(bytes) ?: return null
        if (!PublicReferencePhotoPolicy.activeReference(ownerType, ownerCode, path, updatedAt, DestinationRepository.currentPublicSnapshot())) {
            bitmap.recycle()
            return null
        }
        synchronized(cache) { cache.put(key, bitmap) }
        return bitmap
    }

    suspend fun invalidateForCurrentSnapshot() {
        val snapshot = DestinationRepository.currentPublicSnapshot()
        val active = buildSet {
            snapshot?.regions.orEmpty().filter { PublicReferencePhotoPolicy.validReference(PublicReferencePhotoPolicy.REGION, it) }
                .forEach { row -> row.imageStoragePath?.let { add(PublicReferencePhotoPolicy.cacheKey(PublicReferencePhotoPolicy.REGION, row.code, it)) } }
            snapshot?.categories.orEmpty().filter { PublicReferencePhotoPolicy.validReference(PublicReferencePhotoPolicy.CATEGORY, it) }
                .forEach { row -> row.imageStoragePath?.let { add(PublicReferencePhotoPolicy.cacheKey(PublicReferencePhotoPolicy.CATEGORY, row.code, it)) } }
        }
        lock.withLock {
            downloads.filterKeys { it !in active }.values.forEach { it.cancel() }
            downloads.keys.filter { it !in active }.forEach(downloads::remove)
            synchronized(cache) { cache.snapshot().keys.filter { it !in active }.forEach(cache::remove) }
        }
    }

    private suspend fun download(path: String): ByteArray? {
        val client = clientProvider() ?: return null
        return try {
            client.storage[BUCKET].downloadAuthenticated(path).takeIf { it.isNotEmpty() && it.size <= MAX_OBJECT_BYTES }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun decode(bytes: ByteArray): Bitmap? = withContext(Dispatchers.Default) {
        if (bytes.isEmpty() || bytes.size > MAX_OBJECT_BYTES) return@withContext null
        runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null
            var sample = 1
            while (maxOf(bounds.outWidth / sample, bounds.outHeight / sample) > MAX_DECODE_EDGE) sample *= 2
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.RGB_565
            })
        }.getOrNull()
    }
}

/** All public surfaces share this binder and the same current-snapshot/path check. */
object PublicReferencePhotoUi {
    private val repository = PublicReferencePhotoRepository()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun bind(
        context: Context,
        frame: FrameLayout,
        ownerType: String,
        ownerCode: String,
        fallback: View? = null,
        widthOverHeight: Float? = null
    ) {
        val image = (frame.getTag(R.id.public_photo_image) as? ImageView) ?: ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            contentDescription = "Foto referensi ${ownerCode.replace('-', ' ')}"
        }.also {
            frame.addView(it, 0, FrameLayout.LayoutParams(-1, -1))
            frame.setTag(R.id.public_photo_image, it)
        }
        val token = Any()
        image.tag = token
        image.visibility = View.GONE
        image.setImageDrawable(null)
        fallback?.visibility = View.VISIBLE
        if (widthOverHeight != null) setAspectRatio(frame, widthOverHeight)

        val rows = if (ownerType == PublicReferencePhotoPolicy.REGION) DestinationRepository.regions
        else DestinationRepository.categories
        val owner = rows.singleOrNull { it.code == ownerCode } ?: return
        val path = owner.imageStoragePath ?: return
        if (!PublicReferencePhotoPolicy.validReference(ownerType, owner)) return

        scope.launch {
            val bitmap = repository.load(ownerType, ownerCode, path, owner.updatedAt) ?: return@launch
            frame.post {
                if (image.tag !== token || !PublicReferencePhotoPolicy.activeReference(
                        ownerType, ownerCode, path, owner.updatedAt, DestinationRepository.currentPublicSnapshot()
                    )
                ) return@post
                image.setImageBitmap(bitmap)
                image.visibility = View.VISIBLE
                fallback?.visibility = View.GONE
            }
        }
    }

    fun invalidateForCurrentPublicSnapshot() {
        scope.launch { repository.invalidateForCurrentSnapshot() }
    }

    private fun setAspectRatio(view: View, widthOverHeight: Float) {
        view.post {
            if (view.width <= 0) return@post
            val desiredHeight = (view.width / widthOverHeight).toInt().coerceAtLeast(1)
            view.layoutParams?.let { params ->
                if (params.height != desiredHeight) {
                    params.height = desiredHeight
                    view.layoutParams = params
                }
            }
        }
    }
}
