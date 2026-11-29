package io.komust.scope

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText

/** A particular change to authored Kotlin, independent of how it is executed. */
@Serializable
data class AuthoredEdit(
    val id: String,
    val module: String,
    val sourceSet: String,
    val path: String,
    val declaration: String,
    val startOffset: Int,
    val endOffset: Int,
    val original: String,
    val replacement: String,
    val operator: String,
    val tier: String,
) {
    companion object {
        fun create(
            module: String,
            sourceSet: String,
            path: String,
            declaration: String,
            startOffset: Int,
            endOffset: Int,
            original: String,
            replacement: String,
            operator: String,
            tier: String,
        ): AuthoredEdit {
            val fields = listOf(
                module, sourceSet, path, declaration, startOffset.toString(), endOffset.toString(),
                original, replacement, operator,
            )
            val identity = fields.joinToString("") { "${it.length}:$it" }
            val id = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(identity.toByteArray()))
            return AuthoredEdit(id, module, sourceSet, path, declaration, startOffset, endOffset, original, replacement, operator, tier)
        }
    }
}

@Serializable
data class AuthoredCatalog(val version: Int, val edits: List<AuthoredEdit>) {
    companion object {
        private const val VERSION = 1
        private val json = Json { prettyPrint = true }

        fun read(path: Path): AuthoredCatalog = json.decodeFromString<AuthoredCatalog>(path.readText()).also {
            require(it.version == VERSION) { "Unsupported authored-edit catalog version ${it.version}" }
            require(it.edits.map(AuthoredEdit::id).toSet().size == it.edits.size) {
                "Duplicate identities in authored-edit catalog $path"
            }
        }

        fun write(path: Path, edits: List<AuthoredEdit>) {
            path.toAbsolutePath().parent.createDirectories()
            path.writeText(json.encodeToString(AuthoredCatalog(VERSION, edits)) + "\n")
        }
    }
}
