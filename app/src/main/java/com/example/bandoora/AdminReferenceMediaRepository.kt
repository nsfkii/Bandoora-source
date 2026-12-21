package com.example.bandoora

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.postgrest.from
import io.github.jan.supabase.postgrest.query.Columns
import io.github.jan.supabase.storage.storage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.LinkedHashMap

sealed interface AdminReferenceMediaRead {
    data class Success(val regions: List<RemoteReferenceDto>, val categories: List<RemoteReferenceDto>) : AdminReferenceMediaRead
    data object Unavailable : AdminReferenceMediaRead
    data object NotConfigured : AdminReferenceMediaRead
}

/** Private, read-only Admin access to the existing reference tables and bucket. No disk cache. */
class AdminReferenceMediaRepository(
    private val clientProvider: () -> SupabaseClient? = SupabaseClientProvider::clientOrNull
) {
    companion object {
        const val BUCKET = "bandoora-reference-media"
        const val MAX_BYTES = 4 * 1024 * 1024
        private const val MAX_EDGE = 1200
        private const val CACHE_BYTES = 8 * 1024 * 1024
    }

    private val bitmapCache = object : LinkedHashMap<String, Bitmap>(8, 0.75f, true) {
        private var bytes = 0
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Bitmap>?): Boolean {
            var remove = false
            while (bytes > CACHE_BYTES && isNotEmpty()) {
                val first = entries.iterator().next()
                bytes -= first.value.byteCount
                remove(first.key)
                remove = true
            }
            return remove
        }
        fun putBounded(key: String, value: Bitmap) {
            remove(key)?.let { bytes -= it.byteCount }
            put(key, value)
            bytes += value.byteCount
            removeEldestEntry(null)
        }
        fun clearCache() { clear(); bytes = 0 }
    }

    suspend fun fetch(): AdminReferenceMediaRead {
        val client = clientProvider() ?: return AdminReferenceMediaRead.NotConfigured
        return try {
            val columns = Columns.raw("code,name,slug,display_order,image_storage_path,created_at,updated_at")
            val regions = client.from("regions").select(columns = columns).decodeList<RemoteReferenceDto>()
                .sortedBy { it.displayOrder }
            val categories = client.from("categories").select(columns = columns).decodeList<RemoteReferenceDto>()
                .sortedBy { it.displayOrder }
            if (!AdminReferenceMediaPolicy.validInventory(regions, categories)) AdminReferenceMediaRead.Unavailable
            else AdminReferenceMediaRead.Success(regions, categories)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            AdminReferenceMediaRead.Unavailable
        }
    }

    suspend fun load(ownerType: String, ownerCode: String, path: String): Bitmap? {
        if (!AdminReferenceMediaPolicy.validObjectPath(ownerType, ownerCode, path)) return null
        synchronized(bitmapCache) { bitmapCache[path]?.let { if (!it.isRecycled) return it } }
        val client = clientProvider() ?: return null
        val bytes = try {
            client.storage[BUCKET].downloadAuthenticated(path).takeIf { it.isNotEmpty() && it.size <= MAX_BYTES }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        } ?: return null
        val bitmap = withContext(Dispatchers.Default) {
            runCatching {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null
                var sample = 1
                while (bounds.outWidth / sample > MAX_EDGE || bounds.outHeight / sample > MAX_EDGE) sample *= 2
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply {
                    inSampleSize = sample
                    inPreferredConfig = Bitmap.Config.RGB_565
                })
            }.getOrNull()
        } ?: return null
        synchronized(bitmapCache) { bitmapCache.putBounded(path, bitmap) }
        return bitmap
    }

    fun clearPrivateCache() = synchronized(bitmapCache) { bitmapCache.clearCache() }
}
