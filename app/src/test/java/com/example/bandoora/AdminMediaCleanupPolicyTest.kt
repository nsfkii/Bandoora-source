package com.example.bandoora

import org.junit.Assert.assertEquals
import org.junit.Test

class AdminMediaCleanupPolicyTest {
    @Test fun countsEveryUnfinishedStateButHidesCompletedJobs() {
        val jobs = listOf(
            job("PENDING"), job("PROCESSING"), job("RETRY"), job("FAILED_REVIEW"),
            job("BLOCKED_REFERENCE"), job("COMPLETE")
        )
        assertEquals(5, AdminMediaCleanupPolicy.pending(jobs).size)
    }

    @Test fun retryBatchIncludesOnlyRetryableStatesAndIsBounded() {
        val jobs = (1..8).map { job(if (it == 2) "PROCESSING" else "PENDING", it.toString()) }
        assertEquals(listOf("1", "3", "4", "5", "6"), AdminMediaCleanupPolicy.retryBatch(jobs).map { it.jobId })
    }

    private fun job(state: String, id: String = state) = AdminMediaCleanupJob(id, state, 0, null)
}
