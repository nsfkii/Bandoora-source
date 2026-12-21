package com.example.bandoora

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.postgrest.from
import io.github.jan.supabase.postgrest.postgrest
import io.github.jan.supabase.postgrest.query.Columns
import io.github.jan.supabase.postgrest.rpc
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

enum class FavoriteCloudSyncResult { SYNCED, PARTIAL, UNAVAILABLE, UNAUTHORIZED, NOT_CONFIGURED }

@Serializable
private data class CloudFavoriteRow(@SerialName("destination_id") val destinationId: String)

@Serializable
private data class CloudFavoriteWrite(
    @SerialName("user_id") val userId: String,
    @SerialName("destination_id") val destinationId: String
)

/** USER-only additive sync. Local data is authoritative for pending additions/removals and is never cleared on error. */
class FavoriteCloudSyncRepository(
    private val clientProvider: () -> SupabaseClient? = SupabaseClientProvider::clientOrNull
) {
    private val syncMutex = Mutex()

    suspend fun sync(context: Context, identity: VerifiedIdentity): FavoriteCloudSyncResult = syncMutex.withLock {
        val appContext = context.applicationContext
        if (!FavoriteCloudSyncPolicy.isVerifiedUser(
                UserSession.getUserId(appContext).orEmpty(), identity.id, identity.role
            ) || !UserSession.isUser(appContext)
        ) return FavoriteCloudSyncResult.UNAUTHORIZED
        val client = clientProvider() ?: return FavoriteCloudSyncResult.NOT_CONFIGURED
        var hadFailure = false

        processPendingRemovals(appContext, identity.id, client) { hadFailure = true }

        val firstRead = runCatching { readVisibleFavorites(client, identity.id) }.getOrElse {
            if (it is CancellationException) throw it
            return FavoriteCloudSyncResult.UNAVAILABLE
        }
        val firstCloudIds = firstRead.mapTo(mutableSetOf()) { it.destinationId }
        val uploadCandidates = FavoriteRepository.cloudUploadCandidates(appContext, identity.id)
        for (destinationId in uploadCandidates - firstCloudIds) {
            try {
                client.from("favorites").upsert(CloudFavoriteWrite(identity.id, destinationId)) {
                    onConflict = "user_id,destination_id"
                    ignoreDuplicates = true
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Keep local state and pending intent; a later online/foreground sync can retry safely.
                hadFailure = true
            }
        }

        // A removal may be recorded while an earlier upsert is in flight. Process the latest durable
        // removal set before readback, so the local view does not resurrect an intentional removal.
        processPendingRemovals(appContext, identity.id, client) { hadFailure = true }

        val readback = runCatching { readVisibleFavorites(client, identity.id) }.getOrElse {
            if (it is CancellationException) throw it
            return FavoriteCloudSyncResult.UNAVAILABLE
        }
        val readbackIds = readback.mapTo(mutableSetOf()) { it.destinationId }
        FavoriteRepository.mergeVisibleCloudFavorites(appContext, identity.id, readbackIds)
        val migrationReadbackComplete = FavoriteRepository.acknowledgeCloudReadback(appContext, identity.id, readbackIds)
        val pendingUploads = FavoriteRepository.cloudUploadCandidates(appContext, identity.id)
        val pendingRemovals = FavoriteRepository.pendingCloudRemovals(appContext, identity.id)
        return if (!hadFailure && migrationReadbackComplete && pendingUploads.isEmpty() && pendingRemovals.isEmpty()) {
            FavoriteCloudSyncResult.SYNCED
        } else {
            FavoriteCloudSyncResult.PARTIAL
        }
    }

    private suspend fun processPendingRemovals(
        context: Context,
        userId: String,
        client: SupabaseClient,
        onFailure: () -> Unit
    ) {
        FavoriteRepository.pendingCloudRemovals(context, userId).forEach { destinationId ->
            try {
                // false means the row is already absent. Both true and false are terminal acknowledgements.
                client.postgrest.rpc("delete_own_favorite", buildJsonObject {
                    put("p_destination_id", destinationId)
                }).decodeAs<Boolean>()
                FavoriteRepository.resolveCloudRemoval(context, userId, destinationId)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                onFailure()
            }
        }
    }

    private suspend fun readVisibleFavorites(client: SupabaseClient, userId: String): List<CloudFavoriteRow> =
        client.from("favorites").select(columns = Columns.list("destination_id")) {
            filter { eq("user_id", userId) }
        }.decodeList()
}

/** Foreground, favorite-action, and validated-network callbacks all share the repository's serialized sync path. */
object FavoriteCloudSyncCoordinator {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val repository = FavoriteCloudSyncRepository()
    @Volatile private var queuedJob: Job? = null
    private var rerunRequested = false
    @Volatile private var networkCallback: ConnectivityManager.NetworkCallback? = null

    fun initialize(context: Context) {
        val appContext = context.applicationContext
        if (networkCallback != null) return
        synchronized(this) {
            if (networkCallback != null) return
            val manager = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
            val callback = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    if (manager.getNetworkCapabilities(network)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true) {
                        enqueue(appContext)
                    }
                }

                override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                    if (capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) enqueue(appContext)
                }
            }
            runCatching { manager.registerDefaultNetworkCallback(callback) }
                .onSuccess { networkCallback = callback }
        }
    }

    fun enqueue(context: Context) {
        val appContext = context.applicationContext
        if (!UserSession.isUser(appContext)) return
        synchronized(this) {
            if (queuedJob?.isActive == true) {
                rerunRequested = true
                return
            }
            queuedJob = scope.launch {
                while (true) {
                    try { syncCurrentUser(appContext) }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { /* Durable local outbox will be retried on next trigger. */ }
                    val runAgain = synchronized(this@FavoriteCloudSyncCoordinator) {
                        if (rerunRequested) {
                            rerunRequested = false
                            true
                        } else {
                            queuedJob = null
                            false
                        }
                    }
                    if (!runAgain) break
                }
            }
        }
    }

    suspend fun syncCurrentUser(context: Context): FavoriteCloudSyncResult {
        if (!UserSession.isUser(context.applicationContext)) return FavoriteCloudSyncResult.UNAUTHORIZED
        val identity = try {
            AuthRepository.restoreSession()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        } ?: return FavoriteCloudSyncResult.UNAVAILABLE
        if (identity.role != "USER") return FavoriteCloudSyncResult.UNAUTHORIZED
        return repository.sync(context.applicationContext, identity)
    }

    /** Called only from the affirmative action on the Guest-to-USER merge confirmation dialog. */
    suspend fun mergeGuestFavoritesAfterConfirmation(context: Context, verifiedIdentity: VerifiedIdentity): FavoriteCloudSyncResult {
        val appContext = context.applicationContext
        val identity = verifiedIdentity
        if (identity.role != "USER" || UserSession.getUserId(appContext) != identity.id) return FavoriteCloudSyncResult.UNAUTHORIZED

        val guestIds = FavoriteRepository.guestFavoritesForConfirmedUser(appContext, identity)
        val userIds = FavoriteRepository.getFavorites(appContext, identity.id)
        val plan = FavoriteCloudSyncPolicy.planGuestMerge(
            localOwnerId = identity.id,
            verifiedAuthUserId = identity.id,
            verifiedRole = identity.role,
            guestIds = guestIds,
            userLocalIds = userIds,
            visibleCloudIds = emptySet(), // Upsert's unique-key conflict handling prevents server duplicates.
            userConfirmed = true
        )
        if (!plan.authorized || !plan.confirmed) return FavoriteCloudSyncResult.UNAUTHORIZED
        if (!FavoriteRepository.addConfirmedGuestMerge(appContext, identity, plan.uploadIds)) return FavoriteCloudSyncResult.UNAUTHORIZED
        return repository.sync(appContext, identity)
    }
}
