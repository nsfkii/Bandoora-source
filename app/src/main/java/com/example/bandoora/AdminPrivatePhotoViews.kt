package com.example.bandoora

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.util.concurrent.Executor
import kotlinx.coroutines.runBlocking

/** Shared local/private image presentation. Remote photos are always loaded through authenticated Storage reads. */
object AdminPrivatePhotoViews {
    data class PhotoFrame(val frame: FrameLayout, val image: ImageView, val state: TextView)

    private data class Binding(val key: String, var loadState: StoredPhotoLoadState)

    fun createFrame(context: Context, description: String): PhotoFrame {
        val frame = FrameLayout(context).apply {
            background = context.getDrawable(R.drawable.bg_card)
            clipToOutline = true
            contentDescription = description
        }
        val image = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            contentDescription = description
            setImageResource(R.drawable.ic_photo_placeholder)
        }
        frame.addView(image, FrameLayout.LayoutParams(-1, -1))
        val state = TextView(context).apply {
            setTextColor(context.getColor(R.color.cocoa_dark))
            textSize = 11f
            setPadding(dp(context, 8), dp(context, 4), dp(context, 8), dp(context, 4))
            background = context.getDrawable(R.drawable.bg_category_icon)
            contentDescription = description
        }
        frame.addView(state, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.START).apply {
            leftMargin = dp(context, 8); bottomMargin = dp(context, 8)
        })
        return PhotoFrame(frame, image, state)
    }

    fun bindPrivateImage(
        image: ImageView,
        stateView: TextView,
        metadata: DestinationImageMetadata,
        repository: AdminDestinationMediaRepository,
        executor: Executor,
        readyLabel: String
    ) {
        val key = "${metadata.id}:${metadata.storageObjectPath}"
        val previous = image.tag as? Binding
        if (previous?.key == key) {
            stateView.text = stateLabel(previous.loadState, readyLabel)
            image.contentDescription = previous.loadState.accessibilityDescription(readyLabel)
            return
        }
        val binding = Binding(key, StoredPhotoLoadState.LOADING)
        image.tag = binding
        image.setImageResource(R.drawable.ic_photo_placeholder)
        image.scaleType = ImageView.ScaleType.CENTER_INSIDE
        stateView.text = stateLabel(binding.loadState, readyLabel)
        image.contentDescription = binding.loadState.accessibilityDescription(readyLabel)

        executor.execute {
            val bitmap = runCatching {
                runBlocking { repository.loadPrivateImage(metadata.storageObjectPath) }
                    ?.let(::decodeBounded)
            }.getOrNull()
            image.post {
                val current = image.tag as? Binding
                if (current?.key != key) {
                    bitmap?.recycle()
                    return@post
                }
                if (bitmap == null) {
                    current.loadState = StoredPhotoLoadState.FAILED
                    image.setImageResource(R.drawable.ic_photo_placeholder)
                    image.scaleType = ImageView.ScaleType.CENTER_INSIDE
                } else {
                    current.loadState = StoredPhotoLoadState.AVAILABLE
                    image.setImageBitmap(bitmap)
                    image.scaleType = ImageView.ScaleType.CENTER_CROP
                }
                stateView.text = stateLabel(current.loadState, readyLabel)
                image.contentDescription = current.loadState.accessibilityDescription(readyLabel)
            }
        }
    }

    fun showLocalImage(image: ImageView, stateView: TextView, render: () -> Unit, label: String = "Foto pilihan") {
        image.tag = null
        render()
        stateView.text = label
    }

    fun showEmpty(image: ImageView, stateView: TextView, label: String = "Slot belum diisi") {
        image.tag = null
        image.setImageResource(R.drawable.ic_photo_placeholder)
        image.scaleType = ImageView.ScaleType.CENTER_INSIDE
        image.contentDescription = label
        stateView.text = label
    }

    fun setSixteenByNine(view: View) = setRatio(view, 16f / 9f)
    fun setSquare(view: View) = setRatio(view, 1f)

    /** Detail presents at most one main image and three gallery images in slot order. */
    fun render(
        context: Context,
        container: LinearLayout,
        rows: List<DestinationImageMetadata>,
        repository: AdminDestinationMediaRepository,
        executor: Executor
    ) {
        container.removeAllViews()
        val ordered = AdminPhotoSlotPolicy.orderedUniqueImages(rows)
        container.visibility = if (ordered.isEmpty()) View.GONE else View.VISIBLE
        val main = AdminPhotoSlotPolicy.metadataAt(ordered, "MAIN", 0)
        if (main != null) {
            val slot = createFrame(context, "Foto utama tersimpan")
            container.addView(slot.frame, LinearLayout.LayoutParams(-1, dp(context, 180)))
            setSixteenByNine(slot.frame)
            bindPrivateImage(slot.image, slot.state, main, repository, executor, "Foto utama tersimpan")
        }

        val gallery = (1..WizardPhotoPolicy.MAX_GALLERY).associateWith { index ->
            AdminPhotoSlotPolicy.metadataAt(ordered, "GALLERY", index)
        }
        if (gallery.values.any { it != null }) {
            val strip = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            container.addView(strip, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(context, 10) })
            (1..WizardPhotoPolicy.MAX_GALLERY).forEach { slotNumber ->
                val metadata = gallery[slotNumber]
                val params = LinearLayout.LayoutParams(0, -2, 1f).apply {
                    marginStart = dp(context, 4)
                    marginEnd = dp(context, 4)
                }
                if (metadata == null) {
                    val spacer = View(context)
                    strip.addView(spacer, params)
                    setSquare(spacer)
                    spacer.visibility = View.INVISIBLE
                } else {
                    val slot = createFrame(context, "Foto galeri $slotNumber tersimpan")
                    strip.addView(slot.frame, params)
                    setSquare(slot.frame)
                    bindPrivateImage(slot.image, slot.state, metadata, repository, executor, "Galeri $slotNumber tersimpan")
                }
            }
        }
    }

    private fun stateLabel(state: StoredPhotoLoadState, readyLabel: String): String = when (state) {
        StoredPhotoLoadState.NOT_STARTED, StoredPhotoLoadState.LOADING -> "Memuat foto tersimpan…"
        StoredPhotoLoadState.AVAILABLE -> readyLabel
        StoredPhotoLoadState.FAILED -> "Foto tersimpan tidak dapat dimuat"
    }

    private fun decodeBounded(bytes: ByteArray): Bitmap? {
        if (bytes.isEmpty() || bytes.size > AdminDestinationMediaRepository.MAX_BYTES) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (maxOf(bounds.outWidth / sample, bounds.outHeight / sample) > 1000) sample *= 2
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
    }

    private fun setRatio(view: View, widthOverHeight: Float) {
        view.post {
            val width = view.width
            if (width <= 0) return@post
            val target = (width / widthOverHeight).toInt().coerceAtLeast(1)
            view.layoutParams?.let { params ->
                if (params.height != target) { params.height = target; view.layoutParams = params }
            }
        }
    }

    private fun dp(context: Context, value: Int) = (value * context.resources.displayMetrics.density).toInt()
}
