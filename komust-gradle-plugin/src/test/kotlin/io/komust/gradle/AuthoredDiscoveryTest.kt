package io.komust.gradle

import io.komust.scope.AuthoredCatalog
import org.gradle.testkit.runner.GradleRunner
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class AuthoredDiscoveryTest {
    @Test
    fun `Gradle discovers scoped authored Kotlin without executing tests`(@TempDir dir: File) {
        val repository = System.getProperty("komust.testMavenRepo")
        val pluginVersion = System.getProperty("komust.version")
        val pluginId = System.getProperty("komust.pluginId")
        val kotlinVersion = System.getProperty("komust.kotlinVersion")
        dir.resolve("settings.gradle").writeText(
            """
            pluginManagement {
                repositories {
                    maven { url = uri('$repository') }
                    gradlePluginPortal()
                }
            }
            dependencyResolutionManagement {
                repositories {
                    maven { url = uri('$repository') }
                    mavenCentral()
                }
            }
            rootProject.name = 'discovery-fixture'
            """.trimIndent(),
        )
        dir.resolve("build.gradle").writeText(
            """
            plugins {
                id 'org.jetbrains.kotlin.jvm' version '$kotlinVersion'
                id '$pluginId' version '$pluginVersion'
            }
            kotlin {
                jvmToolchain(21)
                sourceSets.main.kotlin.srcDir('src/generated/kotlin')
            }
            tasks.test { doFirst { throw new GradleException('Discovery ran the consumer tests') } }
            """.trimIndent(),
        )
        check(ProcessBuilder("git", "init", "--quiet").directory(dir).start().waitFor() == 0)
        val included = dir.resolve("src/main/kotlin/Included.kt").apply {
            parentFile.mkdirs()
            writeText(
                """
                import io.komust.runtime.SuppressMutations
                import kotlin.require as validate
                // 😀
                fun untouchedByTests(a: Int, b: Int) = a * b
                @SuppressMutations fun suppressed(a: Int, b: Int) = a * b
                // komust:ignore
                fun commentSuppressed(a: Int, b: Int) = a * b
                fun fallback(name: String?) = name ?: "anonymous"
                fun assertions(ready: Boolean, enabled: Boolean, a: Int, b: Int) {
                    validate(ready && enabled) { (a * b).toString() }
                    kotlin.check(ready || enabled)
                    kotlin.assert(ready && enabled)
                    kotlin.error((a * b).toString())
                }
                fun notNull(first: Int?, a: Int, b: Int) = (first?.takeIf { a * b > 0 })!!
                fun require(value: Boolean) = value
                fun customRequire(ready: Boolean, enabled: Boolean) = require(ready && enabled)

                data class Invoice(val paid: Boolean, val number: Int)
                class Lookalike(val paid: Boolean) {
                    fun copy(paid: Boolean = this.paid) = Lookalike(paid)
                }
                fun settle(invoice: Invoice) = invoice.copy(paid = true)
                fun fake(invoice: Lookalike) = invoice.copy(paid = true)
                """.trimIndent().replace("\n", "\r\n"),
            )
        }
        dir.resolve("src/main/kotlin/Excluded.kt").writeText("fun excluded(a: Int, b: Int) = a * b")
        for (side in listOf("left", "right")) {
            dir.resolve("src/main/kotlin/$side/Twin.kt").apply {
                parentFile.mkdirs()
                writeText("package $side\nfun nested(a: Int, b: Int, c: Int) = (a + b) + c")
            }
        }
        dir.resolve("src/generated/kotlin/Generated.kt").apply {
            parentFile.mkdirs()
            writeText("fun generated(a: Int, b: Int) = a * b")
        }
        dir.resolve("scope.json").writeText(
            """
            {"version":1,"files":[
              {"path":"src/main/kotlin/Included.kt","wholeFile":true},
              {"path":"src/main/kotlin/left/Twin.kt","wholeFile":true},
              {"path":"src/main/kotlin/right/Twin.kt","wholeFile":true},
              {"path":"src/generated/kotlin/Generated.kt","wholeFile":true}
            ]}
            """.trimIndent(),
        )

        val run = GradleRunner.create()
            .withProjectDir(dir)
            .withArguments("mutationDiscover", "--scope", dir.resolve("scope.json").absolutePath, "--refresh-dependencies")
            .forwardOutput()
            .build()

        val edits = AuthoredCatalog.read(dir.resolve("build/komust/authored-edits-main.json").toPath()).edits
        val product = edits.single { it.declaration == "untouchedByTests" }
        assertEquals("a * b", product.original)
        assertEquals("a / b", product.replacement)
        assertEquals(included.readText().indexOf("a * b"), product.startOffset)
        assertEquals(product.startOffset + 5, product.endOffset)
        val copy = edits.single { it.operator == "copy-argument-omission" }
        assertEquals("settle", copy.declaration)
        assertEquals("invoice.copy()", copy.replacement)
        val twins = edits.filter { it.path.endsWith("/Twin.kt") }
        assertEquals(4, twins.size)
        assertEquals(4, twins.map { it.id }.toSet().size)
        assertEquals(setOf("a + b", "(a + b) + c"), twins.map { it.original }.toSet())
        assertTrue(edits.all { it.sourceSet == "main" && it.module == ":" })
        assertFalse(edits.any { it.declaration.contains("uppressed") || it.declaration == "fallback" })
        assertFalse(edits.any { it.declaration in setOf("assertions", "notNull") }, edits.toString())
        assertEquals("ready || enabled", edits.single { it.declaration == "customRequire" }.replacement)
        assertFalse(edits.any { it.path.endsWith("Excluded.kt") || it.path.endsWith("Generated.kt") })
        assertFalse(run.tasks.any { it.path == ":test" }, run.output)
    }
}
