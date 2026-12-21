package com.example.bandoora

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.media.ExifInterface
import android.net.Uri
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.UUID
import kotlin.math.max
import kotlin.math.roundToInt

data class PreparedWizardPhoto(val filePath: String, val width: Int, val height: Int, val byteCount: Long) {
    val file: File get() = File(filePath)
}

internal object WizardPhotoFingerprint {
    fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256")
        .digest(bytes).joinToString("") { "%02x".format(it) }
}

data class WizardPhotoSelection(
    val main: PreparedWizardPhoto? = null,
    val gallery: List<PreparedWizardPhoto?> = listOf(null, null, null),
    val removals: Set<String> = emptySet()
) {
    init { require(gallery.size == WizardPhotoPolicy.MAX_GALLERY) }
    val hasPendingPhotos: Boolean get() = main != null || gallery.any { it != null }
    val hasPendingChanges: Boolean get() = hasPendingPhotos || removals.isNotEmpty()
    fun isRemoved(kind: String, slot: Int): Boolean = "$kind:$slot" in removals
    fun toggleRemoval(kind: String, slot: Int): WizardPhotoSelection {
        val key = "$kind:$slot"
        return copy(removals = if (key in removals) removals - key else removals + key)
    }
    fun replaceMain(photo: PreparedWizardPhoto?) = copy(main = photo, removals = removals - "MAIN:0")
    fun replaceGallery(index: Int, photo: PreparedWizardPhoto?): WizardPhotoSelection {
        require(index in 0..2)
        return copy(gallery = gallery.toMutableList().also { it[index] = photo }, removals = removals - "GALLERY:${index + 1}")
    }
}

enum class StoredPhotoLoadState { NOT_STARTED, LOADING, AVAILABLE, FAILED }

internal fun StoredPhotoLoadState.accessibilityDescription(readyLabel: String): String = when (this) {
    StoredPhotoLoadState.NOT_STARTED, StoredPhotoLoadState.LOADING -> "Memuat $readyLabel"
    StoredPhotoLoadState.AVAILABLE -> readyLabel
    StoredPhotoLoadState.FAILED -> "Foto tersimpan tidak dapat dimuat"
}

enum class AdminPhotoSlotState { EMPTY, LOADING_PERSISTED, PERSISTED, PENDING_LOCAL, PREPARING, LOAD_FAILED }

/** Pure slot-state and ordering rules shared by the wizard, preview, and Admin detail. */
object AdminPhotoSlotPolicy {
    fun state(
        hasPersistedMetadata: Boolean,
        hasPendingLocal: Boolean,
        preparing: Boolean,
        storedLoadState: StoredPhotoLoadState = StoredPhotoLoadState.NOT_STARTED
    ): AdminPhotoSlotState = when {
        hasPersistedMetadata && storedLoadState == StoredPhotoLoadState.FAILED -> AdminPhotoSlotState.LOAD_FAILED
        hasPersistedMetadata && storedLoadState == StoredPhotoLoadState.AVAILABLE -> AdminPhotoSlotState.PERSISTED
        hasPersistedMetadata -> AdminPhotoSlotState.LOADING_PERSISTED
        preparing -> AdminPhotoSlotState.PREPARING
        hasPendingLocal -> AdminPhotoSlotState.PENDING_LOCAL
        else -> AdminPhotoSlotState.EMPTY
    }

    fun orderedUniqueImages(rows: List<DestinationImageMetadata>): List<DestinationImageMetadata> =
        rows.asSequence()
            .filter { (it.imageKind == "MAIN" && it.slot == 0) || (it.imageKind == "GALLERY" && it.slot in 1..WizardPhotoPolicy.MAX_GALLERY) }
            .distinctBy { it.imageKind to it.slot }
            .sortedWith(compareBy<DestinationImageMetadata> { if (it.imageKind == "MAIN") 0 else 1 }.thenBy { it.slot })
            .toList()

    fun metadataAt(rows: List<DestinationImageMetadata>, kind: String, slot: Int): DestinationImageMetadata? =
        orderedUniqueImages(rows).firstOrNull { it.imageKind == kind && it.slot == slot }
}

object WizardPhotoPolicy {
    const val MAX_GALLERY = 3
    const val MAX_EDGE = 1600
    const val MAX_OUTPUT_BYTES = 4 * 1024 * 1024
    const val TARGET_BYTES = 500 * 1024

    fun maySaveWithoutUpload(selection: WizardPhotoSelection): Boolean = !selection.hasPendingPhotos

    fun dimensions(width: Int, height: Int, maxEdge: Int = MAX_EDGE): Pair<Int, Int> {
        require(width > 0 && height > 0 && maxEdge > 0)
        val scale = minOf(1.0, maxEdge.toDouble() / max(width, height))
        return (width * scale).roundToInt().coerceAtLeast(1) to (height * scale).roundToInt().coerceAtLeast(1)
    }

    fun outputIsSafe(bytes: Long): Boolean = bytes in 1..MAX_OUTPUT_BYTES.toLong()

    fun cleanup(selection: WizardPhotoSelection) {
        (listOfNotNull(selection.main) + selection.gallery.filterNotNull()).map { it.file }.distinct().forEach { it.delete() }
    }
}

/** Prevents picker results from being decoded while the Activity revalidates Admin access on resume. */
object WizardPhotoDispatchPolicy {
    fun canPrepareNow(
        resultPresent: Boolean,
        targetPresent: Boolean,
        adminVerified: Boolean,
        authorizationRequestInFlight: Boolean,
        pickerReturnNeedsVerification: Boolean
    ): Boolean = resultPresent && targetPresent && adminVerified &&
        !authorizationRequestInFlight && !pickerReturnNeedsVerification
}

/** Decodes only bounded samples, applies EXIF orientation, and writes metadata-free JPEG staging files. */
class WizardPhotoPreparer(private val resolver: ContentResolver, private val cacheDir: File) {
    fun prepare(uri: Uri): PreparedWizardPhoto {
        val mime = resolver.getType(uri)?.lowercase() ?: if (uri.scheme == "file") when (uri.lastPathSegment?.substringAfterLast('.', "")?.lowercase()) {
            "jpg", "jpeg" -> "image/jpeg"
            "png" -> "image/png"
            "webp" -> "image/webp"
            else -> null
        } else null
        require(mime in setOf("image/jpeg", "image/png", "image/webp")) { "unsupported_image" }
        val orientation = resolver.openInputStream(uri)?.use { ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL) }
            ?: throw IllegalArgumentException("unreadable_image")
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        val boundsInput = resolver.openInputStream(uri) ?: throw IllegalArgumentException("unreadable_image")
        boundsInput.use { BitmapFactory.decodeStream(it, null, bounds) }
        require(bounds.outWidth > 0 && bounds.outHeight > 0) { "corrupt_image" }
        var sample = 1
        while (max(bounds.outWidth / sample, bounds.outHeight / sample) > WizardPhotoPolicy.MAX_EDGE) sample *= 2
        val options = BitmapFactory.Options().apply { inSampleSize = sample; inPreferredConfig = Bitmap.Config.ARGB_8888 }
        val decoded = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
            ?: throw IllegalArgumentException("unreadable_image")
        val oriented = orient(decoded, orientation)
        val dims = WizardPhotoPolicy.dimensions(oriented.width, oriented.height)
        val bitmap = if (dims.first != oriented.width || dims.second != oriented.height) {
            Bitmap.createScaledBitmap(oriented, dims.first, dims.second, true).also { if (it !== oriented) oriented.recycle() }
        } else oriented
        val folder = File(cacheDir, STAGING_DIR).apply { mkdirs() }
        var quality = 80
        var scale = 1.0
        var attempts = 0
        var result: File? = null
        var currentFile: File? = null
        try {
            while (attempts < 24 && scale >= 0.1) {
                val w = (bitmap.width * scale).roundToInt().coerceAtLeast(1)
                val h = (bitmap.height * scale).roundToInt().coerceAtLeast(1)
                val working = if (w != bitmap.width || h != bitmap.height) Bitmap.createScaledBitmap(bitmap, w, h, true) else bitmap
                val file = File(folder, "${UUID.randomUUID()}.jpg")
                currentFile = file
                try {
                    FileOutputStream(file).use { out ->
                        if (working.hasAlpha()) {
                            val opaque = Bitmap.createBitmap(working.width, working.height, Bitmap.Config.ARGB_8888)
                            try {
                                Canvas(opaque).apply { drawColor(android.graphics.Color.WHITE); drawBitmap(working, 0f, 0f, Paint(Paint.FILTER_BITMAP_FLAG)) }
                                check(opaque.compress(Bitmap.CompressFormat.JPEG, quality, out)) { "compression_failed" }
                            } finally { opaque.recycle() }
                        } else check(working.compress(Bitmap.CompressFormat.JPEG, quality, out)) { "compression_failed" }
                    }
                } finally {
                    if (working !== bitmap) working.recycle()
                }
                val bytes = file.length()
                if (WizardPhotoPolicy.outputIsSafe(bytes)) {
                    result?.delete()
                    result = file
                    currentFile = null
                    if (bytes <= WizardPhotoPolicy.TARGET_BYTES) break
                } else {
                    file.delete()
                    currentFile = null
                }
                if (quality > 55) quality -= 5 else scale *= 0.85
                attempts++
            }
            val output = result ?: throw IllegalArgumentException("compression_failed")
            require(WizardPhotoPolicy.outputIsSafe(output.length())) { "output_too_large" }
            val verify = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(output.absolutePath, verify)
            require(verify.outWidth in 1..WizardPhotoPolicy.MAX_EDGE && verify.outHeight in 1..WizardPhotoPolicy.MAX_EDGE) { "invalid_output" }
            return PreparedWizardPhoto(output.absolutePath, verify.outWidth, verify.outHeight, output.length())
        } catch (error: Throwable) {
            currentFile?.delete()
            result?.delete()
            throw error
        } finally {
            bitmap.recycle()
        }
    }

    companion object {
        const val STAGING_DIR = "bandoora-photo-staging"
        fun cleanStale(cacheDir: File, maxAgeMs: Long = 24 * 60 * 60 * 1000L, now: Long = System.currentTimeMillis()) {
            File(cacheDir, STAGING_DIR).apply {
                listFiles()?.filter { now - it.lastModified() > maxAgeMs }?.forEach { it.delete() }
                if (listFiles().isNullOrEmpty()) delete()
            }
        }
    }

    private fun orient(bitmap: Bitmap, orientation: Int): Bitmap {
        val matrix = Matrix().apply {
            when (orientation) {
                ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> setScale(-1f, 1f)
                ExifInterface.ORIENTATION_ROTATE_180 -> setRotate(180f)
                ExifInterface.ORIENTATION_FLIP_VERTICAL -> { setRotate(180f); postScale(-1f, 1f) }
                ExifInterface.ORIENTATION_TRANSPOSE -> { setRotate(90f); postScale(-1f, 1f) }
                ExifInterface.ORIENTATION_ROTATE_90 -> setRotate(90f)
                ExifInterface.ORIENTATION_TRANSVERSE -> { setRotate(-90f); postScale(-1f, 1f) }
                ExifInterface.ORIENTATION_ROTATE_270 -> setRotate(-90f)
                else -> return bitmap
            }
        }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true).also { if (it !== bitmap) bitmap.recycle() }
    }
}
