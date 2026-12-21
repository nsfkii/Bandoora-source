package com.example.bandoora

import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class DestinationPhotoViewerActivity : AppCompatActivity() {
    companion object {
        const val EXTRA_DESTINATION_ID = "extra_public_photo_destination_id"
        const val EXTRA_SELECTED_INDEX = "extra_public_photo_selected_index"
        private const val STATE_INDEX = "public_photo_viewer_index"
    }

    private var destination: Destination? = null
    private var photos: List<PublicDestinationImageMetadata> = emptyList()
    private var selectedIndex = 0
    private var renderGeneration = 0
    private lateinit var image: ZoomablePhotoImageView
    private lateinit var fallback: TextView
    private lateinit var position: TextView
    private lateinit var previous: Button
    private lateinit var next: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val id = intent.getStringExtra(EXTRA_DESTINATION_ID)?.trim() ?: run { finish(); return }
        destination = DestinationRepository.findPublicById(id) ?: run { finish(); return }
        selectedIndex = savedInstanceState?.getInt(STATE_INDEX)
            ?: intent.getIntExtra(EXTRA_SELECTED_INDEX, 0)
        ResponsiveUi.configurePageTransitions(this)
        setContentView(R.layout.activity_destination_photo_viewer)
        image = findViewById(R.id.ivPhotoViewer)
        fallback = findViewById(R.id.tvPhotoViewerFallback)
        position = findViewById(R.id.tvPhotoViewerPosition)
        previous = findViewById(R.id.btnPhotoViewerPrevious)
        next = findViewById(R.id.btnPhotoViewerNext)
        findViewById<View>(R.id.btnPhotoViewerBack).setOnClickListener { finish() }
        previous.setOnClickListener { showAt(selectedIndex - 1) }
        next.setOnClickListener { showAt(selectedIndex + 1) }

        lifecycleScope.launch {
            val target = destination ?: return@launch
            val read = withContext(Dispatchers.IO) { PublicDestinationPhotoUi.photosFor(target) }
            if (isFinishing || DestinationRepository.findPublicById(target.id) == null) { finish(); return@launch }
            photos = (read as? PublicDestinationPhotoList.Available)?.photos.orEmpty()
            if (photos.isEmpty()) {
                fallback.text = if (read == PublicDestinationPhotoList.Unavailable) "Foto belum dapat dimuat." else "Foto belum tersedia."
                fallback.visibility = View.VISIBLE
                position.text = "0 / 0"
                previous.isEnabled = false
                next.isEnabled = false
                return@launch
            }
            selectedIndex = selectedIndex.coerceIn(0, photos.lastIndex)
            showAt(selectedIndex)
        }

        lifecycleScope.launch {
            DestinationRepository.state.collect {
                if (destination?.let { DestinationRepository.findPublicById(it.id) } == null &&
                    DestinationRepository.currentPublicSnapshot() != null
                ) finish()
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putInt(STATE_INDEX, selectedIndex)
        super.onSaveInstanceState(outState)
    }

    private fun showAt(index: Int) {
        val target = destination ?: return
        if (index !in photos.indices || DestinationRepository.findPublicById(target.id) == null) return
        selectedIndex = index
        val generation = ++renderGeneration
        val metadata = photos[index]
        image.resetZoom()
        image.setImageDrawable(null)
        fallback.text = "Memuat foto…"
        fallback.visibility = View.VISIBLE
        position.text = "${index + 1} / ${photos.size}"
        previous.isEnabled = index > 0
        next.isEnabled = index < photos.lastIndex
        lifecycleScope.launch {
            val bitmap = withContext(Dispatchers.IO) {
                PublicDestinationPhotoUi.loadBitmap(target, metadata, maxEdge = 2400)
            }
            if (generation != renderGeneration || isFinishing || DestinationRepository.findPublicById(target.id) == null) {
                bitmap?.recycle()
                if (DestinationRepository.findPublicById(target.id) == null) finish()
                return@launch
            }
            if (bitmap == null) {
                fallback.text = "Foto belum dapat dimuat."
                return@launch
            }
            image.setImageBitmap(bitmap)
            image.resetZoom()
            fallback.visibility = View.GONE
        }
    }
}
