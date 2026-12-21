package com.example.bandoora

import org.junit.Assert.assertEquals
import org.junit.Test

class DestinationRetryPolicyTest {
    @Test fun retryRequiresValidatedConnectivityAndIgnoresDuplicateTaps() {
        assertEquals(DestinationRetryPolicy.Start.NO_VALIDATED_CONNECTION, DestinationRetryPolicy.start(false, false))
        assertEquals(DestinationRetryPolicy.Start.IGNORE_DUPLICATE, DestinationRetryPolicy.start(true, true))
        assertEquals(DestinationRetryPolicy.Start.START, DestinationRetryPolicy.start(false, true))
    }

    @Test fun onlyCompletedSuccessfulRemoteRefreshClearsRetryState() {
        val snapshot = PublicDestinationSnapshot(refreshedAtMillis = 1L, destinations = emptyList(), regions = emptyList(), categories = emptyList())
        assertEquals(DestinationRetryPolicy.Result.SUCCESS, DestinationRetryPolicy.result(DestinationRefreshFallback.succeeded(snapshot)))
        assertEquals(DestinationRetryPolicy.Result.NEEDS_RETRY, DestinationRetryPolicy.result(DestinationRefreshFallback.failed(snapshot, "NETWORK")))
        assertEquals(DestinationRetryPolicy.Result.NEEDS_RETRY, DestinationRetryPolicy.result(DestinationDataState.Unavailable("NETWORK")))
        assertEquals(DestinationRetryPolicy.Result.NEEDS_RETRY, DestinationRetryPolicy.result(DestinationDataState.Ready(snapshot, true, refreshing = true)))
    }
}
