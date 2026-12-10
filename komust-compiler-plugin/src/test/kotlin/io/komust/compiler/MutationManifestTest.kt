package io.komust.compiler

import io.komust.runtime.MutantRegistry
import java.io.File
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/**
 * The **mutation manifest** the plugin writes when the `manifest` SubpluginOption
 * is set (#38) — the engine's slice of the input contract (ADR-0005). Asserted
 * on a compiled fixture, in isolation from any test run (walking-skeleton story
 * 18).
 */
class MutationManifestTest {

    private val source = """
        package calc

        class Calc {
            fun add(a: Int, b: Int): Int {
                return a + b
            }
        }
    """.trimIndent()

    @Test fun `writes a manifest with one record per woven mutant`() {
        val compiled = FixtureCompiler.compile(
            "Calc.kt",
            source,
            disabledOperators = listOf("relational", "equality", "boolean-logic", "boolean-inversion",
                "constant-boundary", "boolean-return", "nullable-return", "increment", "empty-return", "void-call"),
            writeManifest = true,
        )
        assertTrue(compiled.ok, compiled.messages)

        val json = compiled.manifestText
        assertNotNull(json, "the plugin wrote no manifest")
        json!!

        assertTrue(json.contains("\"schemaVersion\": \"1.0.0\""), json)
        // The single `a + b` arithmetic site → one ARITH_PLUS_TO_MINUS mutant.
        assertEquals(1, Regex("\"id\":").findAll(json).count(), json)
        assertTrue(Regex(""""id": "Calc\.kt:5:\d+:ARITH_PLUS_TO_MINUS#0"""").containsMatchIn(json), json)
        assertTrue(json.contains("\"path\": \"Calc.kt\""), json)
        assertTrue(json.contains("\"startLine\": 5"), json)
        assertTrue(json.contains("\"operator\": \"arithmetic\""), json)
        assertTrue(json.contains("\"original\": \"+\""), json)
        assertTrue(json.contains("\"mutated\": \"-\""), json)
        assertTrue(json.contains("\"enclosingSymbol\": \"add\""), json)
        assertTrue(json.contains("\"binaryClassName\": \"calc.Calc\""), json)
    }

    @Test fun `no manifest option means no file written`() {
        val compiled = FixtureCompiler.compile("Calc.kt", source, writeManifest = false)
        assertTrue(compiled.ok, compiled.messages)
        assertEquals(null, compiled.manifestText)
    }

    @Test fun `same filename and position in different packages can be activated independently`() {
        val source = "fun add(a: Int, b: Int): Int = a + b"
        val compiled = FixtureCompiler.compile(
            "first/Calc.kt",
            "package first\n$source",
            extraFiles = listOf("second source/Calc.kt" to "package second\n$source"),
            disabledOperators = listOf("empty-return"),
            writeManifest = true,
        )
        assertTrue(compiled.ok, compiled.messages)
        val ids = Regex("""\"id\": \"([^"]+)\"""").findAll(compiled.manifestText!!)
            .map { it.groupValues[1] }
            .toList()
        assertEquals(2, ids.size, compiled.manifestText)
        val (firstId, secondId) = ids
        assertTrue(firstId.startsWith("first/Calc.kt:"), firstId)
        assertTrue(secondId.startsWith("second+source/Calc.kt:"), secondId)
        assertEquals(firstId.substringAfter(':'), secondId.substringAfter(':'))

        try {
            MutantRegistry.activate(firstId)
            assertEquals(3, compiled.call("first.CalcKt", "add", 5, 2))
            assertEquals(7, compiled.call("second.CalcKt", "add", 5, 2))
            MutantRegistry.activate(secondId)
            assertEquals(7, compiled.call("first.CalcKt", "add", 5, 2))
            assertEquals(3, compiled.call("second.CalcKt", "add", 5, 2))
        } finally {
            MutantRegistry.clear()
        }
    }

    @Test fun `compilation fails when the requested manifest cannot be written`(@TempDir directory: File) {
        val compiled = FixtureCompiler.compile("Calc.kt", source, manifestDestination = directory)

        assertFalse(compiled.ok, compiled.messages)
        assertTrue(compiled.messages.contains("could not write the mutation manifest"), compiled.messages)
    }

    @Test fun `manifest names the JVM file class that implements a top-level function`() {
        val compiled = FixtureCompiler.compile(
            "Named.kt",
            """
            @file:JvmName("PublicApi")
            package calc
            fun add(a: Int, b: Int): Int = a + b
            """.trimIndent(),
            extraFiles = listOf(
                "Part.kt" to """
                @file:JvmName("Combined")
                @file:JvmMultifileClass
                package calc
                fun subtract(a: Int, b: Int): Int = a - b
                """.trimIndent(),
            ),
            writeManifest = true,
        )
        assertTrue(compiled.ok, compiled.messages)
        val json = compiled.manifestText!!
        assertTrue(json.contains("\"binaryClassName\": \"calc.PublicApi\""), json)
        assertTrue(json.contains("\"binaryClassName\": \"calc.Combined__PartKt\""), json)
        assertEquals(7, compiled.call("calc.PublicApi", "add", 5, 2))
        assertEquals(3, compiled.call("calc.Combined", "subtract", 5, 2))
    }

    @Test fun `manifest records are sorted by path then line then id and endLine spans the symbol`() {
        val compiled = FixtureCompiler.compile(
            "Calc.kt",
            """
            package calc
            fun a(x: Int, y: Int): Int {
                return x + y
            }
            fun b(x: Int, y: Int): Int {
                return x - y
            }
            """.trimIndent(),
            disabledOperators = listOf("relational", "equality", "boolean-logic", "boolean-inversion",
                "constant-boundary", "boolean-return", "nullable-return", "increment", "empty-return", "void-call"),
            writeManifest = true,
        )
        assertTrue(compiled.ok, compiled.messages)
        val json = compiled.manifestText!!
        val lineOfPlus = json.indexOf("ARITH_PLUS_TO_MINUS")
        val lineOfMinus = json.indexOf("ARITH_MINUS_TO_PLUS")
        assertTrue(lineOfPlus in 0 until lineOfMinus, "records not in (path, line, id) order:\n$json")
        // `a`'s body spans lines 2..4 — endLine is the symbol's last line, not the site line.
        assertTrue(json.contains("\"startLine\": 3, \"endLine\": 4"), json)
    }
}
