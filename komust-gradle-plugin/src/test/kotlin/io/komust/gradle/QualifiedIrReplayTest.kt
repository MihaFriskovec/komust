package io.komust.gradle

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path

class QualifiedIrReplayTest {
    private val fixture = Path.of("../qualification/authored-catalog")

    @Test
    fun `the frozen matrix and product catalog have separate IR denominators`() {
        val records = Json.parseToJsonElement(Files.readString(fixture.resolve("frozen.json"))).jsonArray
        val edits = records.map { record ->
            val data = record.jsonObject
            fun field(name: String) = data.getValue(name).jsonPrimitive.content
            val key = field("key")
            val path = field("path")
            val source = Files.readString(fixture.resolve(path))
            val (original, replacement) = when (key) {
                "delegate" -> "1" to "0"
                "sequence" -> "2" to "1"
                else -> field("before") to field("after")
            }
            val start = source.indexOf(original)
            require(start >= 0) { "$key no longer has an exact source edit" }
            val edit = ReplayEdit(path, start, start + original.length, original, replacement, module = ":")
            FrozenEdit(key, source, edit, data["operator"]?.jsonPrimitive?.contentOrNull)
        }
        assertEquals(17, edits.size)
        assertEquals(8, edits.mapNotNull { it.operator }.toSet().size)
        val byDefault = edits.filter { qualifiedIrRoute(it.edit, it.source, "2.4.0", false).binding != null }
        val withOptIn = edits.filter { qualifiedIrRoute(it.edit, it.source, "2.4.0", true).binding != null }
        assertEquals(setOf("logic", "delegate", "sequence"), byDefault.map { it.key }.toSet())
        assertEquals(setOf("logic", "delegate", "sequence", "fallback"), withOptIn.map { it.key }.toSet())
        assertEquals(1, byDefault.mapNotNull { it.operator }.toSet().size)
        assertEquals(2, withOptIn.mapNotNull { it.operator }.toSet().size)
        assertTrue(edits.all { qualifiedIrRoute(it.edit, it.source, "2.5.0", true).binding == null })
    }

    @Test
    fun `an unqualified context falls back even when the operator text agrees`() {
        val path = "src/main/kotlin/bench/logic.kt"
        val source = Files.readString(fixture.resolve(path))
        val expression = "allowed() && record()"
        for (annotation in listOf("@file:JvmName(\"Factory\")", "@file:JvmMultifileClass")) {
            val shifted = "$annotation\n$source"
            val start = shifted.indexOf(expression)
            val edit = ReplayEdit(path, start, start + expression.length, expression, "allowed() || record()", module = ":")
            val route = qualifiedIrRoute(edit, shifted, "2.4.0", false)
            assertNull(route.binding)
            assertTrue(route.reason.contains("facade or multifile part"))
        }
    }

    private data class FrozenEdit(val key: String, val source: String, val edit: ReplayEdit, val operator: String?)
}
