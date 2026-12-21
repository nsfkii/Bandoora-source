package com.example.bandoora

import org.junit.Assert.assertEquals
import org.junit.Test

class PhotoZoomPolicyTest {
    @Test fun scaleIsClampedToFitAndMaximumZoom() {
        assertEquals(1f, PhotoZoomPolicy.clampScale(0.25f))
        assertEquals(2.25f, PhotoZoomPolicy.clampScale(2.25f))
        assertEquals(4f, PhotoZoomPolicy.clampScale(9f))
        assertEquals(1f, PhotoZoomPolicy.clampScale(Float.NaN))
    }

    @Test fun doubleTapTogglesBetweenFitAndReadableZoom() {
        assertEquals(2.5f, PhotoZoomPolicy.doubleTapTarget(1f))
        assertEquals(1f, PhotoZoomPolicy.doubleTapTarget(2.5f))
    }
}
