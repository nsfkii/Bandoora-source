package com.example.bandoora

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.time.Instant

sealed interface DestinationDataState {
    data object Loading : DestinationDataState
    data class Ready(
        val snapshot: PublicDestinationSnapshot,
        val fromCache: Boolean,
        val refreshing: Boolean = false,
        val refreshProblem: DestinationRefreshProblem? = null,
        val offline: Boolean = false
    ) : DestinationDataState
    data class Unavailable(val reason: String, val offline: Boolean = false) : DestinationDataState
}

enum class DestinationRefreshProblem { OFFLINE, NOT_UPDATED }

object DestinationRefreshPolicy {
    fun shouldRefresh(
        ageMillis: Long?,
        freshnessMillis: Long,
        force: Boolean,
        hasPreviousFailure: Boolean,
        connectivityRetry: Boolean
    ): Boolean {
        if (force) return true
        val stale = ageMillis == null || ageMillis < 0L || ageMillis >= freshnessMillis
        if (connectivityRetry && hasPreviousFailure) return true
        return stale
    }
}

internal object DestinationRefreshFallback {
    fun failed(previous: PublicDestinationSnapshot?, reason: String, offline: Boolean = false): DestinationDataState =
        previous?.let {
            DestinationDataState.Ready(
                it,
                fromCache = true,
                refreshProblem = if (offline) DestinationRefreshProblem.OFFLINE else DestinationRefreshProblem.NOT_UPDATED,
                offline = offline
            )
        } ?: DestinationDataState.Unavailable(reason, offline)

    fun succeeded(snapshot: PublicDestinationSnapshot): DestinationDataState.Ready =
        DestinationDataState.Ready(snapshot, fromCache = false)
}

/** Single public-data source shared by all catalog, detail, favorite, nearby and map screens. */
object DestinationRepository {
    private val lock = Mutex()
    private val remote = RemoteDestinationRepository()
    private val refreshScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var cache: PublicDestinationSnapshotCache? = null
    private val mutableState = MutableStateFlow<DestinationDataState>(DestinationDataState.Loading)
    private var cacheLoaded = false
    @Volatile private var validatedInternet = false
    @Volatile private var connectivityRegistered = false
    @Volatile private var lastRefreshAttemptMillis = 0L
    val state: StateFlow<DestinationDataState> = mutableState.asStateFlow()

    val destinations: List<Destination>
        get() = (mutableState.value as? DestinationDataState.Ready)?.snapshot?.destinations.orEmpty()
    val regions: List<RemoteReferenceDto>
        get() = (mutableState.value as? DestinationDataState.Ready)?.snapshot?.regions.orEmpty()
    val categories: List<RemoteReferenceDto>
        get() = (mutableState.value as? DestinationDataState.Ready)?.snapshot?.categories.orEmpty()
    val lastSuccessfulRefreshMillis: Long?
        get() = (mutableState.value as? DestinationDataState.Ready)?.snapshot?.refreshedAtMillis

    fun currentPublicSnapshot(): PublicDestinationSnapshot? =
        (mutableState.value as? DestinationDataState.Ready)?.snapshot

    suspend fun initialize(context: Context) {
        ensureConnectivityMonitor(context)
        refreshIfStale(context)
    }

    fun enqueueRefresh(context: Context, force: Boolean = false): Job {
        ensureConnectivityMonitor(context)
        return refreshScope.launch { refreshIfStale(context.applicationContext, force) }
    }

    fun hasValidatedInternet(context: Context): Boolean = isValidatedInternetAvailable(context.applicationContext)

    suspend fun refreshIfStale(
        context: Context,
        force: Boolean = false,
        connectivityRetry: Boolean = false
    ) {
        ensureConnectivityMonitor(context)
        lock.withLock {
            if (!cacheLoaded) {
                val cached = withContext(Dispatchers.IO) { cacheFor(context).read() }
                if (cached != null && DestinationMapper.isValidPublicSnapshot(cached)) {
                    mutableState.value = DestinationDataState.Ready(
                        cached,
                        fromCache = true,
                        offline = !validatedInternet,
                        refreshProblem = if (!validatedInternet) DestinationRefreshProblem.OFFLINE else null
                    )
                }
                cacheLoaded = true
            }
            val current = (mutableState.value as? DestinationDataState.Ready)?.snapshot
            val age = current?.let { System.currentTimeMillis() - it.refreshedAtMillis }
            val currentReady = mutableState.value as? DestinationDataState.Ready
            val previousFailure = currentReady?.refreshProblem != null ||
                mutableState.value is DestinationDataState.Unavailable
            if (!force && !DestinationRefreshPolicy.shouldRefresh(
                    age, FRESHNESS_MILLIS, force = false,
                    hasPreviousFailure = previousFailure,
                    connectivityRetry = connectivityRetry
                )
            ) {
                if (!validatedInternet) setConnectivityState(offline = true)
                return
            }
            if (!force && !connectivityRetry && previousFailure &&
                System.currentTimeMillis() - lastRefreshAttemptMillis < RETRY_AFTER_FAILURE_MILLIS
            ) return
            if (!validatedInternet) {
                mutableState.value = if (current != null) {
                    DestinationDataState.Ready(
                        current, fromCache = true,
                        refreshProblem = DestinationRefreshProblem.OFFLINE,
                        offline = true
                    )
                } else DestinationDataState.Unavailable("NETWORK", offline = true)
                return
            }
            lastRefreshAttemptMillis = System.currentTimeMillis()
            if (current == null) mutableState.value = DestinationDataState.Loading
            else mutableState.value = DestinationDataState.Ready(
                current,
                fromCache = currentReady?.fromCache ?: true,
                refreshing = true,
                refreshProblem = currentReady?.refreshProblem,
                offline = false
            )

            val result = try {
                remote.fetchPublicSnapshot()
            } catch (cancelled: CancellationException) {
                mutableState.value = currentReady ?: DestinationDataState.Unavailable("CANCELLED")
                throw cancelled
            }
            val updated = result.snapshot
            if (updated != null && DestinationMapper.isValidPublicSnapshot(updated)) {
                runCatching { withContext(Dispatchers.IO) { cacheFor(context).write(updated) } }
                mutableState.value = DestinationRefreshFallback.succeeded(updated)
                runCatching { PublicDestinationPhotoUi.invalidateForCurrentPublicSnapshot() }
                PublicReferencePhotoUi.invalidateForCurrentPublicSnapshot()
            } else {
                val reason = if (result.notConfigured) "CONFIGURATION" else result.failure?.name ?: "UNAVAILABLE"
                val offline = !isValidatedInternetAvailable(context)
                validatedInternet = !offline
                mutableState.value = DestinationRefreshFallback.failed(current, reason, offline)
            }
        }
    }

    @Synchronized
    private fun ensureConnectivityMonitor(context: Context) {
        val appContext = context.applicationContext
        val currentAvailability = isValidatedInternetAvailable(appContext)
        if (connectivityRegistered) {
            if (currentAvailability != validatedInternet) updateConnectivity(currentAvailability, appContext)
            return
        }
        validatedInternet = currentAvailability
        val manager = appContext.getSystemService(ConnectivityManager::class.java) ?: return
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                val available = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                    capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                updateConnectivity(available, appContext)
            }

            override fun onLost(network: Network) {
                updateConnectivity(isValidatedInternetAvailable(appContext), appContext)
            }

            override fun onUnavailable() {
                updateConnectivity(false, appContext)
            }
        }
        runCatching {
            manager.registerDefaultNetworkCallback(callback)
            connectivityRegistered = true
        }
    }

    @Synchronized
    private fun updateConnectivity(available: Boolean, context: Context) {
        val wasAvailable = validatedInternet
        validatedInternet = available
        val state = mutableState.value
        if (!available) {
            when (state) {
                is DestinationDataState.Ready -> mutableState.value = state.copy(
                    refreshProblem = DestinationRefreshProblem.OFFLINE,
                    offline = true,
                    refreshing = false
                )
                is DestinationDataState.Unavailable -> mutableState.value = state.copy(offline = true)
                DestinationDataState.Loading -> Unit
            }
        } else {
            when (state) {
                is DestinationDataState.Ready -> if (state.offline) mutableState.value = state.copy(
                    refreshProblem = state.refreshProblem ?: DestinationRefreshProblem.NOT_UPDATED,
                    offline = false
                )
                is DestinationDataState.Unavailable -> if (state.offline) mutableState.value = state.copy(offline = false)
                DestinationDataState.Loading -> Unit
            }
            val ready = mutableState.value as? DestinationDataState.Ready
            val age = ready?.snapshot?.let { System.currentTimeMillis() - it.refreshedAtMillis }
            val stale = ready != null && DestinationRefreshPolicy.shouldRefresh(
                age, FRESHNESS_MILLIS, force = false,
                hasPreviousFailure = ready.refreshProblem != null,
                connectivityRetry = wasAvailable.not() && ready.refreshProblem != null
            )
            if (stale || (ready == null && state is DestinationDataState.Unavailable && state.offline)) {
                refreshScope.launch {
                    refreshIfStale(context.applicationContext, connectivityRetry = true)
                }
            }
        }
    }

    private fun setConnectivityState(offline: Boolean) {
        val state = mutableState.value
        if (state is DestinationDataState.Ready && state.offline != offline) {
            mutableState.value = state.copy(
                offline = offline,
                refreshProblem = if (offline) DestinationRefreshProblem.OFFLINE
                else state.refreshProblem ?: DestinationRefreshProblem.NOT_UPDATED
            )
        }
    }

    private fun isValidatedInternetAvailable(context: Context): Boolean = runCatching {
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return false
        val network = manager.activeNetwork ?: return false
        val capabilities = manager.getNetworkCapabilities(network) ?: return false
        capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }.getOrDefault(false)

    fun findPublicById(id: String?): Destination? {
        return DestinationIdentityPolicy.resolvePublic(id, destinations)
    }

    private fun cacheFor(context: Context): PublicDestinationSnapshotCache =
        cache ?: synchronized(this) {
            cache ?: PublicDestinationSnapshotCache(context.applicationContext.filesDir).also { cache = it }
        }

    fun latest(count: Int): List<Destination> = DestinationOrdering.latest(destinations, count)

    fun featured(): List<Destination> = DestinationOrdering.featured(destinations)

    const val FRESHNESS_MILLIS = 5 * 60 * 1000L
    private const val RETRY_AFTER_FAILURE_MILLIS = 30_000L
}

object DestinationIdentityPolicy {
    fun resolvePublic(id: String?, values: Iterable<Destination>): Destination? {
        val requested = id?.trim()?.takeIf(String::isNotEmpty) ?: return null
        val canonical = runCatching { java.util.UUID.fromString(requested).toString() }
            .getOrNull()?.takeIf { it.equals(requested, ignoreCase = true) } ?: return null
        return values.firstOrNull { it.id == canonical && it.publicationStatus == "PUBLISHED" && it.statusPublikasi }
    }
}

object DestinationOrdering {
    const val MAX_FEATURED_CAROUSEL = 5

    fun latest(values: Iterable<Destination>, count: Int): List<Destination> = values
        .sortedWith(compareByDescending<Destination> {
            runCatching { Instant.parse(it.createdAt).toEpochMilli() }.getOrDefault(Long.MIN_VALUE)
        }.thenBy { it.id })
        .take(count.coerceAtLeast(0))

    fun featured(values: Iterable<Destination>): List<Destination> = values
        .filter { it.statusPublikasi && it.publicationStatus == "PUBLISHED" && it.featuredOrder != null }
        .sortedWith(compareBy<Destination> { it.featuredOrder }.thenBy { it.id })

    fun featuredCarousel(values: Iterable<Destination>): List<Destination> =
        featured(values).take(MAX_FEATURED_CAROUSEL)
}
