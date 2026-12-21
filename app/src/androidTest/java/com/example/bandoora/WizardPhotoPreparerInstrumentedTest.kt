package com.example.bandoora

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class WizardPhotoPreparerInstrumentedTest {
    @Test fun syntheticPngBecomesBoundedMetadataFreeJpegWithoutChangingSource() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val source = File(context.cacheDir, "photo-picker-compression-test.png")
        val bitmap = Bitmap.createBitmap(2400, 1200, Bitmap.Config.ARGB_8888)
        try {
            Canvas(bitmap).apply {
                drawColor(Color.TRANSPARENT)
                for (x in 0 until 2400 step 40) {
                    val paint = android.graphics.Paint().apply { color = Color.rgb(x % 255, (x * 3) % 255, (x * 7) % 255) }
                    drawRect(x.toFloat(), 0f, (x + 40).toFloat(), 1200f, paint)
                }
            }
            source.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally { bitmap.recycle() }

        val originalBytes = source.length()
        val prepared = WizardPhotoPreparer(context.contentResolver, context.cacheDir).prepare(Uri.fromFile(source))
        try {
            assertTrue(source.exists())
            assertEquals(originalBytes, source.length())
            assertTrue(WizardPhotoPolicy.outputIsSafe(prepared.byteCount))
            assertTrue(prepared.width <= WizardPhotoPolicy.MAX_EDGE)
            assertTrue(prepared.height <= WizardPhotoPolicy.MAX_EDGE)
            assertEquals(2.0, prepared.width.toDouble() / prepared.height, 0.04)
            android.util.Log.i("BandooraPhotoTest", "synthetic_png_bytes=$originalBytes output=JPEG width=${prepared.width} height=${prepared.height} bytes=${prepared.byteCount} source_unchanged=${source.length() == originalBytes}")
            prepared.file.inputStream().use { input ->
                assertEquals(0xff, input.read())
                assertEquals(0xd8, input.read())
            }
        } finally {
            WizardPhotoPolicy.cleanup(WizardPhotoSelection(main = prepared))
            source.delete()
        }
    }
}
