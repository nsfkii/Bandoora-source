package com.example.bandoora

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocationFreshnessTest {
    @Test
    fun acceptsRecentMonotonicFix() {
        assertTrue(LocationFreshness.isFresh(1_000_000_000L, 61_000_000_000L))
    }

    @Test
    fun rejectsFixOlderThanTwoMinutes() {
        assertFalse(LocationFreshness.isFresh(1_000_000_000L, 121_000_000_001L))
    }

    @Test
    fun rejectsFutureTimestamp() {
        assertFalse(LocationFreshness.isFresh(2_000_000_000L, 1_000_000_000L))
    }

    @Test
    fun rejectsMissingTimestamp() {
        assertFalse(LocationFreshness.isFresh(0L, 1_000_000_000L))
    }
}
