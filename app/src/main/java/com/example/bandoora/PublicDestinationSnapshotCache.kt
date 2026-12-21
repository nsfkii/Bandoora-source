package com.example.bandoora

import kotlinx.serialization.json.Json
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Versioned app-private public snapshot. A synced temp file is atomically renamed on success. */
internal class PublicDestinationSnapshotCache(
    private val filesDir: File,
    private val json: Json = Json { ignoreUnknownKeys = true }
) {
    fun read(): PublicDestinationSnapshot? {
        val file = snapshotFile()
        if (!file.isFile) return null
        return try {
            val decoded = FileInputStream(file).use { input ->
                json.decodeFromString<PublicDestinationSnapshot>(input.readBytes().toString(Charsets.UTF_8))
            }
            if (DestinationMapper.isValidPublicSnapshot(decoded)) decoded
            else {
                file.delete()
                null
            }
        } catch (_: Exception) {
            file.delete()
            null
        }
    }

    fun write(snapshot: PublicDestinationSnapshot) {
        require(DestinationMapper.isValidPublicSnapshot(snapshot))
        val target = snapshotFile()
        val parent = checkNotNull(target.parentFile)
        check(parent.mkdirs() || parent.isDirectory)
        val temporary = File(parent, "${target.name}.tmp")
        try {
            FileOutputStream(temporary).use { output ->
                output.write(json.encodeToString(snapshot).toByteArray(Charsets.UTF_8))
                output.fd.sync()
            }
            Files.move(
                temporary.toPath(),
                target.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING
            )
        } finally {
            if (temporary.exists()) temporary.delete()
        }
    }

    private fun snapshotFile(): File = File(
        File(filesDir, "public-destination-cache"),
        "snapshot-v1.json"
    )
}
