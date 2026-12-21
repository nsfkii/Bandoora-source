package com.example.bandoora

import android.content.Context
import android.graphics.BitmapFactory
import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.postgrest.from
import io.github.jan.supabase.postgrest.postgrest
import io.github.jan.supabase.postgrest.query.Columns
import io.github.jan.supabase.postgrest.rpc
import io.github.jan.supabase.storage.StorageRestException
import io.github.jan.supabase.storage.UploadData
import io.github.jan.supabase.storage.storage
import io.ktor.http.ContentType
import io.ktor.utils.io.ByteReadChannel
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File
import java.security.MessageDigest
import java.util.UUID

enum class ReferenceMediaAction { ADD, REPLACE, REMOVE }
enum class ReferenceMediaOperationStage { PREPARED, RESERVED, UPLOAD_STARTED, OBJECT_VERIFIED, AMBIGUOUS }

@Serializable
data class PendingReferenceMediaOperation(
    val actorId: String,
    val ownerType: String,
    val ownerCode: String,
    val action: ReferenceMediaAction,
    val operationId: String,
    val expectedOldPath: String? = null,
    val objectPath: String? = null,
    val stagedFilePath: String? = null,
    val stage: ReferenceMediaOperationStage = ReferenceMediaOperationStage.PREPARED
)

sealed interface ReferenceMediaMutationResult {
    data class Confirmed(val objectPath: String?, val cleanupJobId: String? = null) : ReferenceMediaMutationResult
    data class Conflict(val messageCode: String) : ReferenceMediaMutationResult
    data class Rejected(val messageCode: String) : ReferenceMediaMutationResult
    data class Ambiguous(val operationId: String, val messageCode: String) : ReferenceMediaMutationResult
    data object Denied : ReferenceMediaMutationResult
}

data class ReferenceMediaCleanupJob(val jobId: String, val state: String, val attempts: Int, val errorCode: String?)
data class ReferenceMediaCleanupStatus(val jobs: List<ReferenceMediaCleanupJob>) {
    val pendingCount: Int get() = jobs.count { it.state != "COMPLETE" }
}

/** Durable actor-scoped journal; stores operation identities and staging paths, never credentials or bytes. */
class ReferenceMediaOperationJournal(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("reference_media_operations_v1", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }
    @Volatile private var unreadable = false

    @Synchronized fun available(): Boolean { readAll(); return !unreadable }

    @Synchronized fun list(actorId: String? = null): List<PendingReferenceMediaOperation> =
        readAll().filter { actorId == null || it.actorId == actorId }

    @Synchronized fun put(operation: PendingReferenceMediaOperation) {
        val next = readAll().filterNot { it.operationId == operation.operationId } + operation
        check(!unreadable) { "Reference media operation journal is unreadable" }
        check(prefs.edit().putString(KEY, json.encodeToString(next)).commit())
    }

    @Synchronized fun remove(operationId: String) {
        val current = readAll()
        check(!unreadable) { "Reference media operation journal is unreadable" }
        check(prefs.edit().putString(KEY, json.encodeToString(current.filterNot { it.operationId == operationId })).commit())
    }

    fun forOwner(actorId: String, ownerType: String, ownerCode: String): PendingReferenceMediaOperation? =
        list(actorId).singleOrNull { it.ownerType == ownerType && it.ownerCode == ownerCode }

    private fun readAll(): List<PendingReferenceMediaOperation> {
        if (unreadable) return emptyList()
        return try { json.decodeFromString<List<PendingReferenceMediaOperation>>(prefs.getString(KEY, "[]") ?: "[]") }
        catch (_: Exception) { unreadable = true; emptyList() }
    }

    companion object { private const val KEY = "operations" }
}

/** Android client for the prepared Phase 2.9.1 transactional RPC contract. */
class AdminReferenceMediaLifecycleRepository(
    context: Context,
    private val clientProvider: () -> SupabaseClient? = SupabaseClientProvider::clientOrNull,
    private val journal: ReferenceMediaOperationJournal = ReferenceMediaOperationJournal(context)
) {
    private val operationStagingDir = File(context.applicationContext.filesDir, "reference-media-staging")
    companion object {
        const val BUCKET = "bandoora-reference-media"
        const val MAX_BYTES = WizardPhotoPolicy.MAX_OUTPUT_BYTES
    }

    fun pending(actorId: String? = null) = journal.list(actorId)
    fun journalAvailable() = journal.available()

    suspend fun savePhoto(
        actorId: String, ownerType: String, owner: RemoteReferenceDto, action: ReferenceMediaAction,
        photo: PreparedWizardPhoto, verifyAdmin: suspend () -> Boolean
    ): ReferenceMediaMutationResult {
        if (!journal.available()) return ReferenceMediaMutationResult.Rejected("LOCAL_JOURNAL_UNAVAILABLE")
        if (action == ReferenceMediaAction.REMOVE || !validActorOwner(actorId, ownerType, owner.code) || !verifyAdmin())
            return ReferenceMediaMutationResult.Denied
        if (!preparedFileIsValid(photo)) return ReferenceMediaMutationResult.Rejected("FOTO_LOKAL_TIDAK_VALID")
        val oldPath = owner.imageStoragePath?.takeIf(String::isNotBlank)
        if ((action == ReferenceMediaAction.ADD && oldPath != null) || (action == ReferenceMediaAction.REPLACE && oldPath == null))
            return ReferenceMediaMutationResult.Conflict("SLOT_BERUBAH")
        if (journal.forOwner(actorId, ownerType, owner.code) != null)
            return ReferenceMediaMutationResult.Conflict("REKONSILIASI_DIPERLUKAN")
        val operationId = UUID.randomUUID().toString()
        val stagedFile = File(operationStagingDir, "$operationId.jpg")
        val staged = try {
            check(operationStagingDir.isDirectory || operationStagingDir.mkdirs())
            photo.file.copyTo(stagedFile, overwrite = false)
            PreparedWizardPhoto(stagedFile.absolutePath, photo.width, photo.height, photo.byteCount).also {
                check(preparedFileIsValid(it) && sha256(it.file.readBytes()) == sha256(photo.file.readBytes()))
            }
        } catch (_: Exception) {
            stagedFile.delete()
            return ReferenceMediaMutationResult.Rejected("FOTO_TAHAPAN_TIDAK_VALID")
        }
        val op = PendingReferenceMediaOperation(actorId, ownerType, owner.code, action, operationId,
            expectedOldPath = oldPath, stagedFilePath = staged.filePath)
        // Preserve the durable copy if journal persistence is ambiguous.
        journal.put(op)
        return uploadAndFinish(op, owner.slug, staged, verifyAdmin)
    }

    suspend fun removePhoto(
        actorId: String, ownerType: String, owner: RemoteReferenceDto, verifyAdmin: suspend () -> Boolean
    ): ReferenceMediaMutationResult {
        if (!journal.available()) return ReferenceMediaMutationResult.Rejected("LOCAL_JOURNAL_UNAVAILABLE")
        val oldPath = owner.imageStoragePath?.takeIf(String::isNotBlank) ?: return ReferenceMediaMutationResult.Conflict("FOTO_TIDAK_ADA")
        if (!validActorOwner(actorId, ownerType, owner.code) || !AdminReferenceMediaPolicy.validObjectPath(ownerType, owner.code, oldPath) || !verifyAdmin())
            return ReferenceMediaMutationResult.Denied
        if (journal.forOwner(actorId, ownerType, owner.code) != null)
            return ReferenceMediaMutationResult.Conflict("REKONSILIASI_DIPERLUKAN")
        val op = PendingReferenceMediaOperation(actorId, ownerType, owner.code, ReferenceMediaAction.REMOVE,
            UUID.randomUUID().toString(), expectedOldPath = oldPath)
        journal.put(op)
        return removeExisting(op, verifyAdmin)
    }

    /** Explicit retry reconciles the same persisted operation and never invents another ID/path. */
    suspend fun reconcile(
        operationId: String, currentOwner: RemoteReferenceDto, actorId: String, verifyAdmin: suspend () -> Boolean
    ): ReferenceMediaMutationResult {
        if (!journal.available()) return ReferenceMediaMutationResult.Rejected("LOCAL_JOURNAL_UNAVAILABLE")
        val op = journal.list(actorId).singleOrNull { it.operationId == operationId }
            ?: return ReferenceMediaMutationResult.Denied
        if (op.ownerCode != currentOwner.code || !validActorOwner(actorId, op.ownerType, op.ownerCode) || !verifyAdmin())
            return ReferenceMediaMutationResult.Denied
        val client = clientProvider() ?: return ambiguous(op, "KONEKSI_TIDAK_TERSEDIA")
        val server = try { getOperation(client, op.operationId) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { return ambiguous(op, "STATUS_OPERASI_TIDAK_PASTI") }
        if (server.string("state") == "NOT_FOUND") {
            // The request may have failed before reservation. Reuse the same stable operation ID
            // only when no immutable path was ever recorded locally; never invent a retry identity.
            if (op.action == ReferenceMediaAction.REMOVE) return removeExisting(op, verifyAdmin)
            if (op.objectPath != null) return ambiguous(op, "RESERVASI_TIDAK_PASTI")
            val file = op.stagedFilePath?.let(::File)?.takeIf { it.isFile }
                ?: return ambiguous(op, "FOTO_TAHAPAN_TIDAK_TERSEDIA")
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            val prepared = PreparedWizardPhoto(file.absolutePath, bounds.outWidth, bounds.outHeight, file.length())
            return uploadAndFinish(op, currentOwner.slug, prepared, verifyAdmin)
        }
        if (!serverIdentityMatches(server, op)) return ambiguous(op, "IDENTITAS_OPERASI_TIDAK_COCOK")
        when (server.string("state")) {
            "COMMITTED" -> return confirmCommitted(op, server.string("object_path"), server.string("cleanup_job_id"))
            "EXPIRED" -> {
                if (!AdminReferenceMediaPolicy.isExpiredReservation(server.string("state"), server.string("cleanup_job_id"), op.action))
                    return ambiguous(op, "KEDALUWARSA_TIDAK_TERVERIFIKASI")
                clearTerminal(op)
                return ReferenceMediaMutationResult.Rejected("OPERASI_KEDALUWARSA")
            }
            "CONFLICTED", "CONFLICT" -> {
                clearTerminal(op)
                return ReferenceMediaMutationResult.Conflict("DATA_DIUBAH_ADMIN_LAIN")
            }
            "UPLOADING" -> {
                if (op.action == ReferenceMediaAction.REMOVE) return ambiguous(op, "STATUS_REMOVE_TIDAK_PASTI")
                val file = op.stagedFilePath?.let(::File)?.takeIf { it.isFile }
                    ?: return ambiguous(op, "FOTO_TAHAPAN_TIDAK_TERSEDIA")
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(file.absolutePath, bounds)
                val prepared = PreparedWizardPhoto(file.absolutePath, bounds.outWidth, bounds.outHeight, file.length())
                return uploadAndFinish(op, currentOwner.slug, prepared, verifyAdmin, server.string("object_path"))
            }
            else -> return ambiguous(op, "OPERASI_MEMERLUKAN_PENINJAUAN")
        }
    }

    suspend fun cleanupStatus(ownerType: String, ownerCode: String): ReferenceMediaCleanupStatus? {
        val valid = if (ownerType == AdminReferenceMediaPolicy.REGION) ownerCode in AdminReferenceMediaPolicy.regionCodes
            else ownerType == AdminReferenceMediaPolicy.CATEGORY && ownerCode in AdminReferenceMediaPolicy.categoryCodes
        if (!valid) return null
        val client = clientProvider() ?: return null
        return try {
            val result = rpc(client, "reference_media_cleanup_status", buildJsonObject {
                put("p_owner_type", ownerType); put("p_owner_code", ownerCode)
            })
            val jobs = result["jobs"]?.jsonArray?.map { item ->
                val row = item.jsonObject
                ReferenceMediaCleanupJob(row.string("job_id") ?: error("job_id"), row.string("state") ?: error("state"),
                    row["attempts"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 0, row.string("last_error_code"))
            } ?: error("jobs")
            ReferenceMediaCleanupStatus(jobs)
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { null }
    }

    suspend fun retryCleanup(jobId: String): String {
        if (runCatching { UUID.fromString(jobId) }.isFailure) return "INVALID"
        val client = clientProvider() ?: return "UNAVAILABLE"
        return try { rpc(client, "retry_reference_media_cleanup", buildJsonObject { put("p_job_id", jobId) }).string("state") ?: "AMBIGUOUS" }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { "AMBIGUOUS" }
    }

    suspend fun invokeCleanupWorker(batchSize: Int = 5): CleanupWorkerOutcome =
        AdminDestinationMediaRepository(clientProvider).invokeCleanupWorker(batchSize)

    private suspend fun uploadAndFinish(
        original: PendingReferenceMediaOperation, slug: String, photo: PreparedWizardPhoto,
        verifyAdmin: suspend () -> Boolean, reservedPath: String? = null
    ): ReferenceMediaMutationResult {
        if (!verifyAdmin() || !preparedFileIsValid(photo)) return ReferenceMediaMutationResult.Denied
        val client = clientProvider() ?: return ambiguous(original, "KONEKSI_TIDAK_TERSEDIA")
        val source = try { photo.file.readBytes() } catch (_: Exception) { return ReferenceMediaMutationResult.Rejected("FOTO_TAHAPAN_TIDAK_DAPAT_DIBACA") }
        val bytesOk = source.size.toLong() == photo.byteCount && source.size in 1..MAX_BYTES && isJpeg(source)
        if (!bytesOk) return ReferenceMediaMutationResult.Rejected("FOTO_TAHAPAN_TIDAK_VALID")
        var op = original
        val path: String
        if (reservedPath == null && op.objectPath == null) {
            val response = try {
                rpc(client, "begin_reference_media_operation", buildJsonObject {
                    put("p_operation_id", op.operationId); put("p_owner_type", op.ownerType)
                    put("p_owner_code", op.ownerCode); put("p_action", op.action.name)
                    put("p_expected_old_path", op.expectedOldPath?.let(::JsonPrimitive) ?: JsonNull)
                })
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                val readback = try { getOperation(client, op.operationId) } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { return ambiguous(op, "RESERVASI_TIDAK_PASTI") }
                if (!serverIdentityMatches(readback, op) || readback.string("state") != "UPLOADING") return ambiguous(op, "RESERVASI_TIDAK_PASTI")
                readback
            }
            val state = response.string("state") ?: return ambiguous(op, "RESPONS_RESERVASI_TIDAK_VALID")
            if (state != "UPLOADING") {
                if (state == "CONFLICTED" || state == "CONFLICT") {
                    clearTerminal(op)
                    return ReferenceMediaMutationResult.Conflict("DATA_DIUBAH_ADMIN_LAIN")
                }
                return ambiguous(op, "STATUS_RESERVASI_TIDAK_PASTI")
            }
            val responsePath = response.string("object_path") ?: return ambiguous(op, "PATH_TIDAK_DIKEMBALIKAN")
            val expected = AdminReferenceMediaPolicy.expectedObjectPath(op.ownerType, op.ownerCode, slug, op.operationId)
            if (expected == null || !AdminReferenceMediaPolicy.reservedPathMatches(
                    op.ownerType, op.ownerCode, slug, op.operationId, responsePath))
                return ambiguous(op, "PATH_TIDAK_COCOK")
            // A successful RPC response alone is not proof that this exact operation and
            // immutable path were registered. Confirm the persisted identity before upload.
            val registered = try { getOperation(client, op.operationId) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { return ambiguous(op, "RESERVASI_TIDAK_PASTI") }
            if (!serverIdentityMatches(registered, op) || registered.string("state") != "UPLOADING" ||
                registered.string("object_path") != expected) return ambiguous(op, "RESERVASI_TIDAK_COCOK")
            path = expected
            op = op.copy(objectPath = path, stage = ReferenceMediaOperationStage.RESERVED)
            journal.put(op)
        } else {
            path = reservedPath ?: op.objectPath ?: return ambiguous(op, "PATH_OPERASI_HILANG")
            val readback = try { getOperation(client, op.operationId) } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { return ambiguous(op, "STATUS_OPERASI_TIDAK_PASTI") }
            val expectedPath = AdminReferenceMediaPolicy.expectedObjectPath(op.ownerType, op.ownerCode, slug, op.operationId)
            if (!serverIdentityMatches(readback, op) || readback.string("state") != "UPLOADING" || readback.string("object_path") != path ||
                expectedPath == null || path != expectedPath || !AdminReferenceMediaPolicy.validObjectPath(op.ownerType, op.ownerCode, path))
                return ambiguous(op, "STATUS_OPERASI_TIDAK_PASTI")
            if (op.objectPath == null) { op = op.copy(objectPath = path, stage = ReferenceMediaOperationStage.RESERVED); journal.put(op) }
        }

        diagnostic(op, "reservation", "VERIFIED")
        when (exactObject(client, path, source, op, "before_upload")) {
            ExactObject.MATCH -> Unit
            ExactObject.ABSENT -> {
                op = op.copy(stage = ReferenceMediaOperationStage.UPLOAD_STARTED); journal.put(op)
                try {
                    client.storage[BUCKET].upload(path, UploadData(ByteReadChannel(source), source.size.toLong()), options = {
                        upsert = false; contentType = ContentType.Image.JPEG
                    })
                    diagnostic(op, "upload", "RETURNED_SUCCESS")
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (error: Exception) {
                    diagnostic(op, "upload", "ERROR", error)
                    return if (exactObject(client, path, source, op, "upload_error_readback") == ExactObject.MATCH) {
                        ambiguous(op, "UPLOAD_TERVERIFIKASI_LANJUTKAN_REKONSILIASI")
                    } else ambiguous(op, "UPLOAD_TIDAK_PASTI")
                }
            }
            ExactObject.MISMATCH -> return ambiguous(op, "OBJEK_PATH_SUDAH_TERISI")
            ExactObject.UNKNOWN -> return ambiguous(op, "VERIFIKASI_OBJEK_TIDAK_PASTI")
        }
        if (exactObject(client, path, source, op, "after_upload") != ExactObject.MATCH || !verifyAdmin()) return ambiguous(op, "OBJEK_BELUM_TERVERIFIKASI")
        op = op.copy(stage = ReferenceMediaOperationStage.OBJECT_VERIFIED); journal.put(op)
        val finish = try {
            rpc(client, "finish_reference_media_operation", buildJsonObject { put("p_operation_id", op.operationId) })
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) {
            val readback = try { getOperation(client, op.operationId) } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { return ambiguous(op, "PENYELESAIAN_TIDAK_PASTI") }
            if (!serverIdentityMatches(readback, op)) return ambiguous(op, "PENYELESAIAN_TIDAK_PASTI")
            readback
        }
        return when (finish.string("state")) {
            "COMMITTED" -> confirmCommitted(op, finish.string("object_path"), finish.string("cleanup_job_id"))
            "CONFLICT", "CONFLICTED", "EXPIRED" -> {
                clearTerminal(op)
                ReferenceMediaMutationResult.Conflict("FOTO_TIDAK_DISIMPAN_DATA_BERUBAH")
            }
            else -> ambiguous(op, "FOTO_BELUM_DIKOMIT")
        }
    }

    private suspend fun removeExisting(op: PendingReferenceMediaOperation, verifyAdmin: suspend () -> Boolean): ReferenceMediaMutationResult {
        val client = clientProvider() ?: return ambiguous(op, "KONEKSI_TIDAK_TERSEDIA")
        if (!verifyAdmin()) return ReferenceMediaMutationResult.Denied
        val old = op.expectedOldPath ?: return ReferenceMediaMutationResult.Denied
        val result = try {
            rpc(client, "remove_reference_media", buildJsonObject {
                put("p_operation_id", op.operationId); put("p_owner_type", op.ownerType)
                put("p_owner_code", op.ownerCode); put("p_expected_old_path", old)
            })
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) {
            val readback = try { getOperation(client, op.operationId) } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { return ambiguous(op, "REMOVE_TIDAK_PASTI") }
            if (!serverIdentityMatches(readback, op)) return ambiguous(op, "REMOVE_TIDAK_PASTI")
            readback
        }
        return when (result.string("state")) {
            "COMMITTED" -> confirmCommitted(op, null, result.string("cleanup_job_id"))
            "CONFLICT", "CONFLICTED" -> { journal.remove(op.operationId); ReferenceMediaMutationResult.Conflict("FOTO_TELAH_DIUBAH_ADMIN_LAIN") }
            else -> ambiguous(op, "REMOVE_BELUM_DIKONFIRMASI")
        }
    }

    private suspend fun confirmCommitted(op: PendingReferenceMediaOperation, returnedPath: String?, cleanupJobId: String?): ReferenceMediaMutationResult {
        val client = clientProvider() ?: return ambiguous(op, "READBACK_TIDAK_TERSEDIA")
        val columns = Columns.raw("code,image_storage_path")
        val rows = try {
            when (op.ownerType) {
                AdminReferenceMediaPolicy.REGION -> client.from("regions").select(columns = columns) { filter { eq("code", op.ownerCode) } }.decodeList<ReferenceOwnerPath>()
                else -> client.from("categories").select(columns = columns) { filter { eq("code", op.ownerCode) } }.decodeList<ReferenceOwnerPath>()
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { return ambiguous(op, "READBACK_TIDAK_PASTI") }
        val expected = if (op.action == ReferenceMediaAction.REMOVE) null else op.objectPath
        if (rows.singleOrNull()?.imageStoragePath != expected || returnedPath != null && returnedPath != expected)
            return ambiguous(op, "READBACK_TIDAK_COCOK")
        journal.remove(op.operationId)
        op.stagedFilePath?.let { File(it).delete() }
        return ReferenceMediaMutationResult.Confirmed(expected, cleanupJobId)
    }

    private suspend fun exactObject(client: SupabaseClient, path: String, source: ByteArray, op: PendingReferenceMediaOperation, stage: String): ExactObject = try {
        val stored = client.storage[BUCKET].downloadAuthenticated(path)
        val result = if (stored.size !in 1..MAX_BYTES) ExactObject.MISMATCH
            else if (sha256(stored) == sha256(source)) ExactObject.MATCH else ExactObject.MISMATCH
        diagnostic(op, stage, result.name)
        result
    } catch (cancelled: CancellationException) { throw cancelled }
    catch (error: StorageRestException) {
        val result = if (AdminReferenceMediaPolicy.isExactObjectAbsent(error.statusCode, error.code)) ExactObject.ABSENT else ExactObject.UNKNOWN
        diagnostic(op, stage, result.name, error)
        result
    } catch (error: Exception) { diagnostic(op, stage, "UNKNOWN", error); ExactObject.UNKNOWN }

    private fun diagnostic(op: PendingReferenceMediaOperation, stage: String, outcome: String, error: Exception? = null) {
        if (!BuildConfig.DEBUG) return
        val storage = error as? StorageRestException
        val code = storage?.code?.takeIf { it in setOf("NoSuchKey", "AccessDenied", "Unauthorized", "InvalidJWT", "not_found", "Duplicate", "ResourceAlreadyExists") } ?: "other"
        android.util.Log.i("BandooraReferenceMedia", "operation=${op.operationId} stage=$stage outcome=$outcome status=${storage?.statusCode ?: 0} code=$code type=${error?.javaClass?.simpleName ?: "none"}")
    }

    private suspend fun getOperation(client: SupabaseClient, id: String) =
        rpc(client, "get_reference_media_operation", buildJsonObject { put("p_operation_id", id) })

    private suspend fun rpc(client: SupabaseClient, name: String, args: JsonObject): JsonObject =
        client.postgrest.rpc(name, args).decodeAs<JsonObject>()

    private fun serverIdentityMatches(row: JsonObject, op: PendingReferenceMediaOperation): Boolean =
        AdminReferenceMediaPolicy.registeredOperationMatches(op.operationId, op.ownerType, op.ownerCode,
            op.action.name, op.expectedOldPath, row.string("operation_id"), row.string("owner_type"),
            row.string("owner_code"), row.string("action"), row.string("expected_old_path")) &&
            (if (op.objectPath == null) true else row.string("object_path") == op.objectPath)

    private fun JsonObject.string(key: String): String? = this[key]?.takeUnless { it is JsonNull }?.jsonPrimitive?.contentOrNull
    private fun ambiguous(op: PendingReferenceMediaOperation, code: String): ReferenceMediaMutationResult.Ambiguous {
        diagnostic(op, "journal_${op.stage.name}", code)
        journal.put(op.copy(stage = ReferenceMediaOperationStage.AMBIGUOUS))
        return ReferenceMediaMutationResult.Ambiguous(op.operationId, code)
    }

    private fun clearTerminal(op: PendingReferenceMediaOperation) {
        journal.remove(op.operationId)
        op.stagedFilePath?.let { File(it).delete() }
    }

    private fun validActorOwner(actor: String, type: String, code: String): Boolean =
        runCatching { UUID.fromString(actor) }.isSuccess && when (type) {
            AdminReferenceMediaPolicy.REGION -> code in AdminReferenceMediaPolicy.regionCodes
            AdminReferenceMediaPolicy.CATEGORY -> code in AdminReferenceMediaPolicy.categoryCodes
            else -> false
        }

    private fun preparedFileIsValid(photo: PreparedWizardPhoto): Boolean = runCatching {
        photo.file.isFile && photo.file.length() == photo.byteCount && photo.byteCount in 1..MAX_BYTES.toLong() &&
            photo.width in 1..WizardPhotoPolicy.MAX_EDGE && photo.height in 1..WizardPhotoPolicy.MAX_EDGE &&
            photo.file.inputStream().use { it.readNBytes(2).contentEquals(byteArrayOf(0xff.toByte(), 0xd8.toByte())) }
    }.getOrDefault(false)

    private fun isJpeg(bytes: ByteArray) = bytes.size >= 3 && bytes[0] == 0xff.toByte() && bytes[1] == 0xd8.toByte() && bytes[2] == 0xff.toByte()
    private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    private enum class ExactObject { MATCH, ABSENT, MISMATCH, UNKNOWN }
    @Serializable private data class ReferenceOwnerPath(val code: String, @kotlinx.serialization.SerialName("image_storage_path") val imageStoragePath: String?)
}
