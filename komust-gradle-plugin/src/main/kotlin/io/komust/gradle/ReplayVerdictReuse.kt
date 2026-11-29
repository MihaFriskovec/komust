package io.komust.gradle

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.MessageDigest
import java.util.HexFormat

internal data class ReusedReplayVerdict(
    val verdict: ReplayVerdict,
    val evidence: JsonObject,
    val evidenceId: String,
    val evidenceFile: Path,
)

/** The latest verified verdict per edit. Evidence remains addressable after a newer verdict is recorded. */
internal class ReplayVerdictReuse(private val directory: Path) {
    fun mayReuse(edit: String, snapshot: String): Boolean =
        safely { readIndex(edit)?.get("proof")?.jsonPrimitive?.contentOrNull?.substringBefore(':') } == snapshot

    fun lookup(edit: String, proof: String?): ReusedReplayVerdict? {
        if (proof == null) return null
        return safely {
            val index = readIndex(edit) ?: return@safely null
            if (index["proof"]?.jsonPrimitive?.contentOrNull != proof) return@safely null
            val id = checkNotNull(index["evidenceId"]?.jsonPrimitive?.contentOrNull)
            if (!id.matches(sha256Pattern)) return@safely null
            val file = directory.resolve("evidence/$id.json")
            val document = Files.readString(file)
            if (replaySha256(document) != id) return@safely null
            val original = Json.parseToJsonElement(document).jsonObject
            if (original["proof"]?.jsonPrimitive?.contentOrNull != proof ||
                original["edit"]?.jsonPrimitive?.contentOrNull != edit
            ) return@safely null
            val cached = checkNotNull(original["verdict"]).jsonObject
            val verdict = ReplayVerdict(
                status = ReplayStatus.valueOf(checkNotNull(cached["status"]?.jsonPrimitive?.contentOrNull)),
                reason = checkNotNull(cached["reason"]?.jsonPrimitive?.contentOrNull),
                taskPath = cached["taskPath"]?.jsonPrimitive?.contentOrNull,
                eventId = cached["eventId"]?.jsonPrimitive?.contentOrNull,
                evidenceStage = cached["evidenceStage"]?.jsonPrimitive?.contentOrNull?.let(ReplayStage::valueOf),
            )
            if (!verdict.isReusable()) return@safely null
            ReusedReplayVerdict(verdict, checkNotNull(original["evidence"]).jsonObject, id, file)
        }
    }

    fun record(edit: String, proof: String?, verdict: ReplayVerdict, evidence: JsonObject, complete: Boolean) {
        if (!edit.matches(sha256Pattern)) return
        safely {
            val index = directory.resolve("$edit.json")
            if (!complete || proof == null || !verdict.isReusable()) {
                Files.deleteIfExists(index)
                return@safely
            }
            val document = buildJsonObject {
                put("proof", proof)
                put("edit", edit)
                put("evidence", evidence)
                put("verdict", buildJsonObject {
                    put("status", verdict.status.name)
                    put("reason", verdict.reason)
                    put("taskPath", verdict.taskPath)
                    put("eventId", verdict.eventId)
                    put("evidenceStage", verdict.evidenceStage?.name)
                })
            }.toString()
            val id = replaySha256(document)
            writeCacheFile(directory.resolve("evidence/$id.json"), document)
            writeCacheFile(index, buildJsonObject {
                put("proof", proof)
                put("evidenceId", id)
            }.toString())
        }
    }

    private fun readIndex(edit: String): JsonObject? = safely {
        if (!edit.matches(sha256Pattern)) return@safely null
        Json.parseToJsonElement(Files.readString(directory.resolve("$edit.json"))).jsonObject
    }

    private fun <T> safely(operation: () -> T): T? = try {
        operation()
    } catch (_: IOException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    } catch (_: IllegalStateException) {
        null
    }
}

private val sha256Pattern = Regex("[0-9a-f]{64}")

private fun ReplayVerdict.isReusable(): Boolean = cutoff == null &&
    when (status) {
        ReplayStatus.KILLED -> !taskPath.isNullOrBlank() && !eventId.isNullOrBlank()
        ReplayStatus.SURVIVED, ReplayStatus.UNCOVERED -> true
        else -> false
    }

internal fun replaySha256(document: String): String = HexFormat.of().formatHex(
    MessageDigest.getInstance("SHA-256").digest(document.toByteArray(Charsets.UTF_8)),
)

private fun writeCacheFile(file: Path, content: String) {
    Files.createDirectories(file.parent)
    val temporary = Files.createTempFile(file.parent, "verdict-", ".tmp")
    try {
        Files.writeString(temporary, content)
        Files.move(temporary, file, ATOMIC_MOVE, REPLACE_EXISTING)
    } finally {
        Files.deleteIfExists(temporary)
    }
}
