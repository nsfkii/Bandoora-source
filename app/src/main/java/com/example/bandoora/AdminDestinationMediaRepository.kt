package com.example.bandoora

import android.content.Context
import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.postgrest.from
import io.github.jan.supabase.postgrest.query.Columns
import io.github.jan.supabase.postgrest.query.Order
import io.github.jan.supabase.postgrest.postgrest
import io.github.jan.supabase.postgrest.rpc
import io.github.jan.supabase.storage.storage
import io.github.jan.supabase.storage.UploadData
import io.github.jan.supabase.storage.StorageRestException
import io.ktor.http.ContentType
import io.ktor.utils.io.ByteReadChannel
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import java.io.File
import java.security.MessageDigest
import android.util.Log
import java.util.UUID

@Serializable
data class DestinationImageMetadata(
    val id: String,
    @SerialName("destination_id") val destinationId: String,
    @SerialName("storage_object_path") val storageObjectPath: String,
    @SerialName("image_kind") val imageKind: String,
    val slot: Int
)

data class AdminMediaSlot(val kind: String, val slot: Int, val photo: PreparedWizardPhoto) {
    val key: String get() = "$kind:$slot"
}

enum class MediaOperationState { PLANNED, UPLOADING, OBJECT_CONFIRMED, METADATA_WRITING, AMBIGUOUS, COMPLETE, ORPHAN_REQUIRES_REVIEW }

@Serializable
data class AdminMediaOperation(
    val ownerId: String,
    val destinationId: String,
    val kind: String,
    val slot: Int,
    val storageObjectPath: String,
    val localFilePath: String,
    val state: MediaOperationState,
    val operationId: String = "",
    val action: String = "ADD",
    val expectedMetadataId: String? = null,
    val expectedObjectPath: String? = null
)

object AdminDestinationMediaPolicy {
    fun validSlot(kind: String, slot: Int): Boolean = (kind == "MAIN" && slot == 0) || (kind == "GALLERY" && slot in 1..3)
    fun safeOutput(bytes: Long): Boolean = bytes in 1..(4L * 1024 * 1024)
    fun transitionIntoPublishedAllowed(currentStatus: String, targetStatus: String, verifiedMainPhoto: Boolean): Boolean =
        targetStatus != "PUBLISHED" || currentStatus == "PUBLISHED" || verifiedMainPhoto
    fun slotDecision(kind: String, slot: Int, existing: List<DestinationImageMetadata>, pending: List<AdminMediaOperation>): MediaSlotDecision = when {
        !validSlot(kind, slot) -> MediaSlotDecision.INVALID
        existing.any { it.imageKind == kind && it.slot == slot } -> MediaSlotDecision.OCCUPIED
        pending.any { it.kind == kind && it.slot == slot } -> MediaSlotDecision.RECOVERY_REQUIRED
        else -> MediaSlotDecision.AVAILABLE
    }
    fun operationBelongsTo(operation: AdminMediaOperation, ownerId: String, destinationId: String): Boolean =
        operation.ownerId.equals(ownerId, true) && operation.destinationId.equals(destinationId, true) &&
            runCatching { UUID.fromString(operation.ownerId) }.isSuccess && runCatching { UUID.fromString(operation.destinationId) }.isSuccess
    fun metadataMatches(row: DestinationImageMetadata, ownerId: String, destinationId: String, kind: String, slot: Int, path: String): Boolean =
        row.destinationId == destinationId && row.imageKind == kind && row.slot == slot && row.storageObjectPath == path &&
            path.substringBefore('/') == destinationId && runCatching { UUID.fromString(row.id) }.isSuccess &&
            runCatching { UUID.fromString(ownerId) }.isSuccess && validSlot(kind, slot)
}
enum class MediaSlotDecision { AVAILABLE, OCCUPIED, RECOVERY_REQUIRED, INVALID }

sealed interface AdminMediaWriteResult {
    data class Confirmed(val metadata: List<DestinationImageMetadata>, val cleanupPending: Boolean = false) : AdminMediaWriteResult
    data class Partial(val completed: List<DestinationImageMetadata>, val failedSlot: String, val ambiguous: Boolean) : AdminMediaWriteResult
    data class Conflict(val completed: List<DestinationImageMetadata>, val slot: String) : AdminMediaWriteResult
    data class Rejected(val completed: List<DestinationImageMetadata>, val slot: String, val status: Int, val code: String) : AdminMediaWriteResult
    data object Denied : AdminMediaWriteResult
}

sealed interface CleanupWorkerOutcome {
    data class Accepted(val claimed: Int, val completed: Int, val deferred: Int) : CleanupWorkerOutcome
    data object Failed : CleanupWorkerOutcome
}
data class AdminMediaCleanupJob(val jobId: String, val state: String, val attempts: Int, val errorCode: String?)

object AdminMediaCleanupPolicy {
    const val MAX_BATCH_SIZE = 5
    private val retryableStates = setOf("PENDING", "RETRY", "FAILED_REVIEW")

    fun pending(jobs: List<AdminMediaCleanupJob>): List<AdminMediaCleanupJob> =
        jobs.filter { it.state != "COMPLETE" }

    fun retryBatch(jobs: List<AdminMediaCleanupJob>): List<AdminMediaCleanupJob> =
        pending(jobs).filter { it.state in retryableStates }.take(MAX_BATCH_SIZE)
}

private enum class ExactObjectState { MATCH, ABSENT, MISMATCH, UNKNOWN }

/** Private media lifecycle operations use only the deployed transactional RPC write boundary. */
class AdminDestinationMediaRepository(
    private val clientProvider: () -> SupabaseClient? = SupabaseClientProvider::clientOrNull,
    private val journal: AdminMediaRecoveryJournal? = null
) {
    companion object {
        const val BUCKET = "bandoora-destination-images"
        const val MAX_BYTES = 4L * 1024 * 1024
        fun objectPath(destinationId: String, slug: String, operationId: String): String {
            val id = UUID.fromString(destinationId).toString()
            val op = UUID.fromString(operationId).toString()
            val prefix = slug.replace(Regex("-[0-9a-f]{32}$"), "").take(61).trimEnd('-', '_')
            require(prefix.matches(Regex("[a-z0-9][a-z0-9_-]{0,60}")))
            return "$id/$prefix-$op.jpg"
        }
    }

    suspend fun fetchMetadata(destinationId: String): List<DestinationImageMetadata>? {
        val id = runCatching { UUID.fromString(destinationId).toString() }.getOrNull() ?: return null
        val client = clientProvider() ?: return null
        return runCatching {
            client.from("destination_images").select(columns = Columns.raw("id,destination_id,storage_object_path,image_kind,slot")) {
                filter { eq("destination_id", id) }
                order("slot", Order.ASCENDING)
            }.decodeList<DestinationImageMetadata>().takeIf { rows ->
                rows.size <= 4 && rows.map { it.slot }.distinct().size == rows.size && rows.all { validMetadata(it, id) }
            }
        }.getOrNull()
    }

    /** Read only the registered MAIN:0 metadata for a bounded Admin destination-card batch. */
    suspend fun fetchMainMetadata(destinationIds: List<String>): Map<String, DestinationImageMetadata>? {
        if (destinationIds.isEmpty()) return emptyMap()
        if (destinationIds.size > 100) return null
        val ids = destinationIds.map { runCatching { UUID.fromString(it).toString() }.getOrNull() ?: return null }
            .distinct()
        val client = clientProvider() ?: return null
        return runCatching {
            val rows = client.from("destination_images").select(
                columns = Columns.raw("id,destination_id,storage_object_path,image_kind,slot")
            ) {
                filter { isIn("destination_id", ids) }
                order("slot", Order.ASCENDING)
            }.decodeList<DestinationImageMetadata>()
            val allowed = ids.toSet()
            if (rows.size > ids.size * 4 || rows.any { it.destinationId !in allowed || !validMetadata(it, it.destinationId) }) {
                return@runCatching null
            }
            val grouped = rows.groupBy { it.destinationId }
            if (grouped.values.any { group -> group.size > 4 || group.map { it.slot }.distinct().size != group.size }) {
                return@runCatching null
            }
            grouped.mapNotNull { (destinationId, images) ->
                images.singleOrNull { it.imageKind == "MAIN" && it.slot == 0 }?.let { destinationId to it }
            }.toMap()
        }.getOrNull()
    }

    /** Main-photo eligibility for a transition into PUBLISHED; does not alter grandfathered rows. */
    suspend fun hasVerifiedMainPhoto(destinationId: String): Boolean {
        val row = fetchMetadata(destinationId)?.singleOrNull { it.imageKind == "MAIN" && it.slot == 0 } ?: return false
        val bytes = loadPrivateImage(row.storageObjectPath) ?: return false
        return bytes.size >= 4 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte()
    }

    suspend fun loadPrivateImage(path: String): ByteArray? {
        if (!validObjectPath(path)) return null
        val client = clientProvider() ?: return null
        return runCatching { client.storage[BUCKET].downloadAuthenticated(path).takeIf { it.isNotEmpty() && it.size <= MAX_BYTES } }.getOrNull()
    }

    suspend fun removePersisted(
        ownerId: String, destinationId: String, metadata: DestinationImageMetadata,
        verifyAdmin: suspend () -> Boolean
    ): AdminMediaWriteResult {
        val owner = runCatching { UUID.fromString(ownerId).toString() }.getOrNull() ?: return AdminMediaWriteResult.Denied
        val destination = runCatching { UUID.fromString(destinationId).toString() }.getOrNull() ?: return AdminMediaWriteResult.Denied
        if (!validMetadata(metadata, destination) || !verifyAdmin()) return AdminMediaWriteResult.Denied
        val old = journal?.pending(owner, destination)?.singleOrNull {
            it.action == "REMOVE" && it.kind == metadata.imageKind && it.slot == metadata.slot && it.expectedMetadataId == metadata.id
        }
        val opId = old?.operationId?.takeIf(String::isNotBlank) ?: UUID.randomUUID().toString()
        val op = old ?: AdminMediaOperation(owner, destination, metadata.imageKind, metadata.slot,
            metadata.storageObjectPath, "", MediaOperationState.PLANNED, opId, "REMOVE", metadata.id, metadata.storageObjectPath)
        journal?.put(op)
        val client = clientProvider() ?: return AdminMediaWriteResult.Partial(emptyList(), metadata.key(), true)
        val result = try {
            rpc(client, "remove_destination_image", buildJsonObject {
                put("p_operation_id", opId); put("p_destination_id", destination); put("p_image_kind", metadata.imageKind)
                put("p_slot", metadata.slot); put("p_expected_metadata_id", metadata.id); put("p_expected_object_path", metadata.storageObjectPath)
            })
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            operationState(client, opId) ?: return AdminMediaWriteResult.Partial(emptyList(), metadata.key(), true)
        }
        return when (result.string("state")) {
            "COMMITTED" -> {
                val rows = fetchMetadata(destination) ?: return AdminMediaWriteResult.Partial(emptyList(), metadata.key(), true)
                if (rows.any { it.id == metadata.id || it.storageObjectPath == metadata.storageObjectPath })
                    AdminMediaWriteResult.Partial(emptyList(), metadata.key(), true)
                else { journal?.complete(owner, destination, metadata.storageObjectPath); AdminMediaWriteResult.Confirmed(emptyList()) }
            }
            "PUBLISHED_MAIN_PROTECTED", "CONFLICT" -> AdminMediaWriteResult.Conflict(emptyList(), metadata.key())
            "MISSING" -> AdminMediaWriteResult.Conflict(emptyList(), metadata.key())
            else -> AdminMediaWriteResult.Partial(emptyList(), metadata.key(), true)
        }
    }

    suspend fun deleteArchivedWithMedia(
        ownerId: String, destinationId: String, updatedAt: String, name: String, operationId: String
    ): String {
        val client = clientProvider() ?: return "UNAVAILABLE"
        if (runCatching { UUID.fromString(ownerId) }.isFailure || runCatching { UUID.fromString(destinationId) }.isFailure ||
            runCatching { UUID.fromString(operationId) }.isFailure || name.isBlank() || runCatching { java.time.Instant.parse(updatedAt) }.isFailure) return "INVALID"
        return try {
            rpc(client, "delete_archived_destination_with_media", buildJsonObject {
                put("p_operation_id", operationId); put("p_destination_id", destinationId)
                put("p_expected_updated_at", updatedAt); put("p_expected_name", name)
            }).string("state") ?: "AMBIGUOUS"
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            operationState(client, operationId)?.string("state") ?: "AMBIGUOUS"
        }
    }

    suspend fun cleanupStatus(destinationId: String): JsonObject? {
        val id = runCatching { UUID.fromString(destinationId).toString() }.getOrNull() ?: return null
        val client = clientProvider() ?: return null
        return runCatching { rpc(client, "destination_media_cleanup_status", buildJsonObject { put("p_destination_id", id) }) }.getOrNull()
    }

    suspend fun cleanupJobs(destinationId: String): List<AdminMediaCleanupJob>? {
        val result = cleanupStatus(destinationId) ?: return null
        return runCatching { result["jobs"]!!.jsonArray.map { element ->
            val row = element.jsonObject
            AdminMediaCleanupJob(
                row["job_id"]?.jsonPrimitive?.contentOrNull ?: error("job_id"),
                row["state"]?.jsonPrimitive?.contentOrNull ?: error("state"),
                row["attempts"]?.jsonPrimitive?.intOrNull ?: 0,
                row["last_error_code"]?.jsonPrimitive?.contentOrNull
            )
        } }.getOrNull()
    }

    suspend fun retryCleanup(jobId: String): String {
        val id = runCatching { UUID.fromString(jobId).toString() }.getOrNull() ?: return "INVALID"
        val client = clientProvider() ?: return "UNAVAILABLE"
        return runCatching { rpc(client, "retry_destination_media_cleanup", buildJsonObject { put("p_job_id", id) }).string("state") ?: "AMBIGUOUS" }
            .getOrElse { if (it is CancellationException) throw it else "AMBIGUOUS" }
    }

    /** Invokes the deployed JWT-protected worker; zero processed jobs never means physical deletion. */
    suspend fun invokeCleanupWorker(batchSize: Int = 5): CleanupWorkerOutcome = withContext(Dispatchers.IO) {
        if (batchSize !in 1..10) return@withContext CleanupWorkerOutcome.Failed
        val client = clientProvider() ?: return@withContext CleanupWorkerOutcome.Failed
        val token = runCatching { client.auth.currentSessionOrNull()?.accessToken }.getOrNull()?.takeIf(String::isNotBlank)
            ?: return@withContext CleanupWorkerOutcome.Failed
        val settings = SupabaseConfiguration.validate(BuildConfig.SUPABASE_URL, BuildConfig.SUPABASE_PUBLISHABLE_KEY)
            ?: return@withContext CleanupWorkerOutcome.Failed
        var connection: HttpURLConnection? = null
        try {
            connection = (URL("${settings.projectUrl}/functions/v1/media-cleanup").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"; connectTimeout = 10_000; readTimeout = 15_000; doOutput = true
                setRequestProperty("apikey", settings.publishableKey)
                setRequestProperty("Authorization", "Bearer $token")
                setRequestProperty("Content-Type", "application/json")
            }
            connection.outputStream.use { it.write("{\"batchSize\":$batchSize}".toByteArray(Charsets.UTF_8)) }
            val status = connection.responseCode
            if (status !in 200..299) return@withContext CleanupWorkerOutcome.Failed
            val body = connection.inputStream.bufferedReader().use { it.readText() }
            val json = Json.parseToJsonElement(body).jsonObject
            CleanupWorkerOutcome.Accepted(json["claimed"]?.jsonPrimitive?.intOrNull ?: return@withContext CleanupWorkerOutcome.Failed,
                json["completed"]?.jsonPrimitive?.intOrNull ?: return@withContext CleanupWorkerOutcome.Failed,
                json["deferred"]?.jsonPrimitive?.intOrNull ?: return@withContext CleanupWorkerOutcome.Failed)
        } catch (_: Exception) { CleanupWorkerOutcome.Failed } finally { connection?.disconnect() }
    }

    private suspend fun reserve(client: SupabaseClient, operation: AdminMediaOperation): String? {
        val args = buildJsonObject {
            put("p_operation_id", operation.operationId); put("p_destination_id", operation.destinationId)
            put("p_action", operation.action); put("p_image_kind", operation.kind); put("p_slot", operation.slot)
            put("p_expected_metadata_id", operation.expectedMetadataId?.let(::JsonPrimitive) ?: JsonNull)
            put("p_expected_object_path", operation.expectedObjectPath?.let(::JsonPrimitive) ?: JsonNull)
            put("p_new_object_path", operation.storageObjectPath)
        }
        return try { rpc(client, "begin_destination_image_operation", args).string("state") }
        catch (e: Exception) { if (e is CancellationException) throw e else operationState(client, operation.operationId)?.string("state") }
    }

    private suspend fun operationState(client: SupabaseClient, operationId: String): JsonObject? =
        runCatching { rpc(client, "get_destination_media_operation", buildJsonObject { put("p_operation_id", operationId) }) }.getOrNull()

    private suspend fun rpc(client: SupabaseClient, name: String, args: JsonObject): JsonObject =
        client.postgrest.rpc(name, args).decodeAs<JsonObject>()

    private fun JsonObject.string(key: String): String? = this[key]?.jsonPrimitive?.contentOrNull

    private fun DestinationImageMetadata.key() = "$imageKind:$slot"

    suspend fun uploadPending(
        ownerId: String,
        destinationId: String,
        slug: String,
        slots: List<AdminMediaSlot>,
        existing: List<DestinationImageMetadata>,
        verifyAdmin: suspend () -> Boolean,
        initialCompleted: Int = 0,
        totalCount: Int = slots.size,
        onProgress: (completed: Int, total: Int) -> Unit = { _, _ -> }
    ): AdminMediaWriteResult {
        val owner = runCatching { UUID.fromString(ownerId).toString() }.getOrNull() ?: return AdminMediaWriteResult.Denied
        val destination = runCatching { UUID.fromString(destinationId).toString() }.getOrNull() ?: return AdminMediaWriteResult.Denied
        if (slots.isEmpty()) return AdminMediaWriteResult.Confirmed(emptyList())
        if (slots.map { it.key }.distinct().size != slots.size || slots.any {
                !AdminDestinationMediaPolicy.validSlot(it.kind, it.slot) || !AdminDestinationMediaPolicy.safeOutput(it.photo.byteCount) ||
                    !it.photo.file.isFile || it.photo.file.length() != it.photo.byteCount
            }) return AdminMediaWriteResult.Denied
        val client = clientProvider() ?: return AdminMediaWriteResult.Partial(emptyList(), slots.first().key, true)
        val completed = mutableListOf<DestinationImageMetadata>()
        for (slot in slots.sortedWith(compareBy<AdminMediaSlot> { if (it.kind == "MAIN") 0 else 1 }.thenBy { it.slot })) {
            if (!verifyAdmin()) return AdminMediaWriteResult.Partial(completed, "authorization", true)
            val old = existing.singleOrNull { it.imageKind == slot.kind && it.slot == slot.slot }
            val action = if (old == null) "ADD" else "REPLACE"
            val recoverable = journal?.pending(owner, destination)?.singleOrNull { it.kind == slot.kind && it.slot == slot.slot && it.localFilePath == slot.photo.filePath }
            if (recoverable != null && recoverable.operationId.isBlank())
                return AdminMediaWriteResult.Partial(completed, "legacy_operation", true)
            val operationId = recoverable?.operationId?.takeIf(String::isNotBlank) ?: UUID.randomUUID().toString()
            val path = recoverable?.storageObjectPath ?: objectPath(destination, slug, operationId)
            var operation = recoverable ?: AdminMediaOperation(owner, destination, slot.kind, slot.slot, path, slot.photo.filePath,
                MediaOperationState.PLANNED, operationId, action, old?.id, old?.storageObjectPath)
            if (operation.action != action || operation.expectedMetadataId != old?.id || operation.expectedObjectPath != old?.storageObjectPath) {
                return AdminMediaWriteResult.Conflict(completed, slot.key)
            }
            journal?.put(operation)
            val source = runCatching { slot.photo.file.readBytes() }.getOrElse { return AdminMediaWriteResult.Partial(completed, slot.key, false) }
            if (source.size.toLong() != slot.photo.byteCount || source.size.toLong() > MAX_BYTES) return AdminMediaWriteResult.Denied
            if (BuildConfig.DEBUG && action == "REPLACE" && slot.key == "GALLERY:1") {
                Log.i("BandooraPhoto", "event=pre_upload slot=${slot.key} action=$action bytes=${source.size} sha256=${sha256(source)}")
            }
            val reserved = reserve(client, operation)
            if (reserved == null) { journal?.put(operation.copy(state = MediaOperationState.AMBIGUOUS)); return AdminMediaWriteResult.Partial(completed, slot.key, true) }
            if (reserved != "UPLOADING") return AdminMediaWriteResult.Conflict(completed, slot.key)
            val objectState = exactObjectState(client, path, source, slot.key, action, "before_upload")
            if (objectState == ExactObjectState.ABSENT) {
                if (operation.state != MediaOperationState.PLANNED) return AdminMediaWriteResult.Partial(completed, slot.key, true)
                operation = operation.copy(state = MediaOperationState.UPLOADING); journal?.put(operation)
                try {
                    client.storage[BUCKET].upload(path, UploadData(ByteReadChannel(source), source.size.toLong()), options = {
                        upsert = false; contentType = ContentType.Image.JPEG
                    })
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    val after = exactObjectState(client, path, source, slot.key, action, "after_upload_error")
                    if (after != ExactObjectState.MATCH) {
                        journal?.put(operation.copy(state = MediaOperationState.AMBIGUOUS))
                        return AdminMediaWriteResult.Partial(completed, slot.key, true)
                    }
                }
            } else if (objectState != ExactObjectState.MATCH) {
                journal?.put(operation.copy(state = MediaOperationState.AMBIGUOUS))
                return AdminMediaWriteResult.Partial(completed, slot.key, true)
            }
            if (exactObjectState(client, path, source, slot.key, action, "before_finalize") != ExactObjectState.MATCH || !verifyAdmin()) {
                journal?.put(operation.copy(state = MediaOperationState.AMBIGUOUS))
                return AdminMediaWriteResult.Partial(completed, slot.key, true)
            }
            operation = operation.copy(state = MediaOperationState.OBJECT_CONFIRMED); journal?.put(operation)
            val state = try { rpc(client, "finish_destination_image_operation", buildJsonObject { put("p_operation_id", operationId) }).string("state") }
            catch (e: Exception) { if (e is CancellationException) throw e else operationState(client, operationId)?.string("state") }
            if (state != "COMMITTED") {
                val current = fetchMetadata(destination)
                val linked = current?.singleOrNull { it.imageKind == slot.kind && it.slot == slot.slot && it.storageObjectPath == path }
                if (linked == null) {
                    journal?.put(operation.copy(state = MediaOperationState.AMBIGUOUS))
                    return AdminMediaWriteResult.Partial(completed, slot.key, true)
                }
            }
            val rows = fetchMetadata(destination) ?: return AdminMediaWriteResult.Partial(completed, slot.key, true)
            val confirmed = rows.singleOrNull { it.imageKind == slot.kind && it.slot == slot.slot && it.storageObjectPath == path }
                ?: return AdminMediaWriteResult.Partial(completed, slot.key, true)
            completed += confirmed
            journal?.complete(owner, destination, path)
            onProgress(initialCompleted + completed.size, totalCount)
        }
        return AdminMediaWriteResult.Confirmed(completed)
    }

    /** Reconciles the same reserved operation id and immutable object path; it never invents a retry identity. */
    suspend fun reconcilePending(
        ownerId: String,
        destinationId: String,
        operations: List<AdminMediaOperation>,
        verifyAdmin: suspend () -> Boolean,
        totalCount: Int = operations.size,
        onProgress: (completed: Int, total: Int) -> Unit = { _, _ -> }
    ): AdminMediaWriteResult {
        val owner = runCatching { UUID.fromString(ownerId).toString() }.getOrNull() ?: return AdminMediaWriteResult.Denied
        val destination = runCatching { UUID.fromString(destinationId).toString() }.getOrNull() ?: return AdminMediaWriteResult.Denied
        val client = clientProvider() ?: return AdminMediaWriteResult.Partial(emptyList(), "readback", true)
        val completed = mutableListOf<DestinationImageMetadata>()
        for (op in operations) {
            if (!AdminDestinationMediaPolicy.operationBelongsTo(op, owner, destination) || !validObjectPath(op.storageObjectPath) ||
                op.storageObjectPath.substringBefore('/') != destination ||
                !AdminDestinationMediaPolicy.validSlot(op.kind, op.slot)
            ) return AdminMediaWriteResult.Denied
            if (!verifyAdmin()) return AdminMediaWriteResult.Partial(completed, "authorization", true)
            if (op.operationId.isBlank()) return AdminMediaWriteResult.Partial(completed, "legacy_operation", true)
            if (op.action == "REMOVE") {
                val metadataId = op.expectedMetadataId ?: return AdminMediaWriteResult.Partial(completed, "remove_identity", true)
                val rows = fetchMetadata(destination) ?: return AdminMediaWriteResult.Partial(completed, "metadata_readback", true)
                val current = rows.singleOrNull { it.id == metadataId && it.storageObjectPath == op.expectedObjectPath }
                if (current != null) {
                    when (val removal = removePersisted(owner, destination, current, verifyAdmin)) {
                        is AdminMediaWriteResult.Confirmed -> completed += current
                        is AdminMediaWriteResult.Partial -> return removal.copy(completed = completed + removal.completed)
                        is AdminMediaWriteResult.Conflict -> return removal.copy(completed = completed + removal.completed)
                        is AdminMediaWriteResult.Rejected -> return removal.copy(completed = completed + removal.completed)
                        AdminMediaWriteResult.Denied -> return AdminMediaWriteResult.Denied
                    }
                } else {
                    if (operationState(client, op.operationId)?.string("state") != "COMMITTED")
                        return AdminMediaWriteResult.Partial(completed, "remove_readback", true)
                    journal?.complete(owner, destination, op.storageObjectPath)
                    completed += DestinationImageMetadata(metadataId, destination, op.storageObjectPath, op.kind, op.slot)
                }
                onProgress(completed.size, totalCount)
                continue
            }
            val source = File(op.localFilePath).takeIf { it.isFile }?.let { runCatching { it.readBytes() }.getOrNull() }
                ?: return AdminMediaWriteResult.Partial(completed, "local_file", true)
            if (source.size.toLong() > MAX_BYTES) return AdminMediaWriteResult.Denied
            val status = operationState(client, op.operationId)?.string("state")
                ?: return AdminMediaWriteResult.Partial(completed, "operation_readback", true)
            val rows = fetchMetadata(destination) ?: return AdminMediaWriteResult.Partial(completed, "metadata_readback", true)
            val linked = rows.singleOrNull { it.slot == op.slot && it.storageObjectPath == op.storageObjectPath && it.imageKind == op.kind }
            if (linked == null && status == "UPLOADING") {
                if (exactObjectState(client, op.storageObjectPath, source, "${op.kind}:${op.slot}", op.action, "reconcile") != ExactObjectState.MATCH || !verifyAdmin())
                    return AdminMediaWriteResult.Partial(completed, "${op.kind}:${op.slot}", true)
                val finish = try { rpc(client, "finish_destination_image_operation", buildJsonObject { put("p_operation_id", op.operationId) }).string("state") }
                    catch (e: Exception) { if (e is CancellationException) throw e else operationState(client, op.operationId)?.string("state") }
                if (finish != "COMMITTED") return AdminMediaWriteResult.Partial(completed, "${op.kind}:${op.slot}", true)
            }
            val verifiedRows = fetchMetadata(destination) ?: return AdminMediaWriteResult.Partial(completed, "metadata_readback", true)
            val verified = verifiedRows.singleOrNull { it.slot == op.slot && it.storageObjectPath == op.storageObjectPath && it.imageKind == op.kind }
                ?: return AdminMediaWriteResult.Partial(completed, "metadata_link", true)
            completed += verified
            journal?.complete(owner, destination, op.storageObjectPath)
            onProgress(completed.size, totalCount)
        }
        return AdminMediaWriteResult.Confirmed(completed)
    }

    private suspend fun exactObjectState(client: SupabaseClient, path: String, bytes: ByteArray, slot: String, action: String, stage: String): ExactObjectState = try {
        val stored = client.storage[BUCKET].downloadAuthenticated(path)
        val sourceHash = sha256(bytes)
        val storedHash = sha256(stored)
        val result = if (stored.size > MAX_BYTES) ExactObjectState.MISMATCH else if (storedHash == sourceHash) ExactObjectState.MATCH else ExactObjectState.MISMATCH
        if (BuildConfig.DEBUG && action == "REPLACE" && slot == "GALLERY:1") {
            Log.i("BandooraPhoto", "event=object_readback stage=$stage slot=$slot action=$action bytes=${stored.size} source_sha256=$sourceHash downloaded_sha256=$storedHash outcome=$result")
        }
        result
    } catch (cancelled: CancellationException) { throw cancelled } catch (error: StorageRestException) {
        if (BuildConfig.DEBUG && action == "REPLACE" && slot == "GALLERY:1")
            Log.i("BandooraPhoto", "event=object_readback stage=$stage slot=$slot action=$action outcome=storage_error status=${error.statusCode} code=${safeStorageCode(error.code)}")
        if (error.statusCode in setOf(400, 404) && error.code.equals("NoSuchKey", ignoreCase = true)) ExactObjectState.ABSENT else ExactObjectState.UNKNOWN
    } catch (error: Exception) {
        if (BuildConfig.DEBUG && action == "REPLACE" && slot == "GALLERY:1")
            Log.i("BandooraPhoto", "event=object_readback stage=$stage slot=$slot action=$action outcome=exception type=${error.javaClass.simpleName}")
        ExactObjectState.UNKNOWN
    }

    private fun isDefinitiveStructuredRejection(error: StorageRestException): Boolean =
        error.statusCode in 400..499 && error.statusCode !in setOf(408, 429) && safeStorageCode(error.code).isNotBlank()
    private fun safeStorageCode(value: String?): String = value?.takeIf { it.matches(Regex("[A-Za-z][A-Za-z0-9_]{0,63}")) } ?: "UNKNOWN"

    private fun validMetadata(row: DestinationImageMetadata, destination: String): Boolean =
        runCatching { UUID.fromString(row.id) }.isSuccess && row.destinationId == destination &&
            AdminDestinationMediaPolicy.validSlot(row.imageKind, row.slot) &&
            validObjectPath(row.storageObjectPath) && row.storageObjectPath.substringBefore('/') == destination
    private fun validSlot(slot: AdminMediaSlot): Boolean = (slot.kind == "MAIN" && slot.slot == 0) || (slot.kind == "GALLERY" && slot.slot in 1..3)
    private fun validObjectPath(path: String): Boolean = path.matches(Regex(
        "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}/[a-z0-9][a-z0-9_-]{0,60}-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\\.jpg"
    ))
    private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}

/** App-private, non-secret journal retained until the exact path is linked or reviewed by an operator. */
class AdminMediaRecoveryJournal(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("admin_media_recovery_v1", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }
    @Serializable private data class Stored(val items: List<AdminMediaOperation> = emptyList())
    @Synchronized fun put(operation: AdminMediaOperation) {
        val next = read().items.filterNot { it.storageObjectPath == operation.storageObjectPath } + operation
        check(prefs.edit().putString("operations", json.encodeToString(Stored(next))).commit())
    }
    @Synchronized fun complete(owner: String, destination: String, path: String) {
        val next = read().items.filterNot { it.ownerId == owner && it.destinationId == destination && it.storageObjectPath == path }
        check(prefs.edit().putString("operations", json.encodeToString(Stored(next))).commit())
    }
    @Synchronized fun pending(owner: String, destination: String): List<AdminMediaOperation> =
        read().items.filter { it.ownerId == owner && it.destinationId == destination }
    @Synchronized fun pendingForOwner(owner: String): List<AdminMediaOperation> = read().items.filter { it.ownerId == owner }
    @Synchronized private fun read(): Stored = runCatching { json.decodeFromString<Stored>(prefs.getString("operations", null).orEmpty()) }.getOrDefault(Stored())
}
