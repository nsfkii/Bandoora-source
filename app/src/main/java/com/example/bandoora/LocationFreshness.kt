package com.example.bandoora

/** Monotonic-clock freshness policy for one-shot Android location fixes. */
object LocationFreshness {
    const val MAX_FIX_AGE_NANOS = 120_000_000_000L

    fun ageNanos(fixElapsedRealtimeNanos: Long, nowElapsedRealtimeNanos: Long): Long? {
        if (fixElapsedRealtimeNanos <= 0L || nowElapsedRealtimeNanos < fixElapsedRealtimeNanos) {
            return null
        }
        return nowElapsedRealtimeNanos - fixElapsedRealtimeNanos
    }

    fun isFresh(fixElapsedRealtimeNanos: Long, nowElapsedRealtimeNanos: Long): Boolean =
        ageNanos(fixElapsedRealtimeNanos, nowElapsedRealtimeNanos)
            ?.let { it <= MAX_FIX_AGE_NANOS } == true
}
