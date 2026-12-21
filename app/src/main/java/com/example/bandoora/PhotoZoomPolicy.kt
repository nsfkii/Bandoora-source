package com.example.bandoora

/** Pure limits and double-tap behavior for the destination fullscreen photo viewer. */
object PhotoZoomPolicy {
    const val MIN_SCALE = 1f
    const val MAX_SCALE = 4f
    const val DOUBLE_TAP_SCALE = 2.5f
    private const val RESET_THRESHOLD = 1.05f

    fun clampScale(scale: Float): Float =
        if (!scale.isFinite()) MIN_SCALE else scale.coerceIn(MIN_SCALE, MAX_SCALE)

    fun doubleTapTarget(currentScale: Float): Float =
        if (currentScale > RESET_THRESHOLD) MIN_SCALE else DOUBLE_TAP_SCALE
}
