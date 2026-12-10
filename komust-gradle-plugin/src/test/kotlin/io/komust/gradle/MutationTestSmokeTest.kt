package io.komust.gradle

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.gradle.testkit.runner.GradleRunner
import org.gradle.testkit.runner.TaskOutcome
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/**
 * The single Gradle TestKit **assembly smoke test** (#38, walking-skeleton story
 * 22). It proves the whole product wires together in a real build: apply
 * `io.komust` to a fixture project with a git-modified production file, run
 * `mutationTest`, and assert
 *
 *  - `report.json` / `survivors.json` land under `build/komust/` for the
 *    fixture's diff,
 *  - the ordinary `compileKotlin` output carries no woven guard,
 *  - `mutationTest` is not part of `check`.
 *
 * Depth lives in the compiler-plugin and engine seams; this test is deliberately
 * thin (it forks a Gradle build that forks compiler + engine JVMs).
 */
class MutationTestSmokeTest {

    private val testMavenRepo = System.getProperty("komust.testMavenRepo")
        ?: error("komust.testMavenRepo system property not set — see komust-gradle-plugin/build.gradle.kts")
    private val komustVersion = System.getProperty("komust.version") ?: error("komust.version not set")
    private val kotlinVersion = System.getProperty("komust.kotlinVersion") ?: error("komust.kotlinVersion not set")

    @Test
    fun `mutationTest produces report_json and survivors_json for the git diff, and is absent from check`(
        @TempDir dir: File,
    ) {
        writeFixture(dir)

        val run = gradle(dir, "clean", "test", "mutationTest", "mutationDiscover", "--refresh-dependencies", "--stacktrace")
        assertEquals(
            TaskOutcome.SUCCESS,
            run.task(":app:mutationTest")?.outcome,
            "mutationTest did not succeed:\n${run.output}",
        )
        assertTrue(run.output.contains("komust:") && run.output.contains("killed"), run.output)
        assertTrue(run.output.contains("komust: report →") && run.output.contains("report.json"), run.output)
        assertTrue(run.output.contains("komust: survivors →") && run.output.contains("survivors.json"), run.output)
        assertTrue(run.output.contains("komust: human report →") && run.output.contains("report.txt"), run.output)

        val app = dir.resolve("app")
        val komustDir = app.resolve("build/komust")
        val report = komustDir.resolve("report.json")
        val survivors = komustDir.resolve("survivors.json")
        assertTrue(komustDir.resolve("authored-edits-main.json").isFile, "no authored edit catalog")
        assertTrue(report.isFile, "no report.json under build/komust/\n${run.output}")
        assertTrue(survivors.isFile, "no survivors.json under build/komust/")
        assertTrue(komustDir.resolve("mutants-main.json").isFile, "no mutation manifest")
        val engineInput = Json.parseToJsonElement(komustDir.resolve("engine-input.json").readText()).jsonObject
        assertEquals(app.resolve("build/test-launcher-version.txt").readText(), engineInput.getValue("jdkVersion").jsonPrimitive.content)

        val reportText = report.readText()
        assertTrue(reportText.contains("\"schemaVersion\""), reportText)
        // The edited method is `scale`; only its mutants are in scope for this diff.
        assertTrue(reportText.contains("\"path\": \"app/src/main/kotlin/fixture/Calc.kt\""), reportText)
        assertTrue(reportText.contains("\"enclosingSymbol\": \"scale\""), reportText)
        assertTrue(reportText.contains("[class:fixture.ResourceTest]"), reportText)
        assertFalse(reportText.contains("\"enclosingSymbol\": \"add\""), "add() was not edited — it must be out of scope")
        // `scale` is only loosely tested → at least one survivor.
        assertTrue(survivors.readText().contains("\"enclosingSymbol\": \"scale\""), survivors.readText())

        // The ordinary compile is mutant-free; the dedicated one is not.
        val ordinary = app.resolve("build/classes/kotlin/main/fixture/Calc.class")
        val mutation = komustDir.resolve("classes/main/fixture/Calc.class")
        assertTrue(ordinary.isFile && mutation.isFile, "expected both compiles to have run")
        assertFalse(ordinary.readBytes().containsUtf8("mutantActive"), "compileKotlin output carries a woven guard")
        assertTrue(mutation.readBytes().containsUtf8("mutantActive"), "the mutation compile did not weave")

        // mutationTest is not wired into check.
        val dryRun = gradle(dir, "check", "--dry-run")
        assertFalse(dryRun.tasks.any { it.path == ":app:mutationTest" }, dryRun.output)
        assertFalse(dryRun.tasks.any { it.path == ":app:compileKomustKotlin" }, dryRun.output)

        val rerun = gradle(dir, "mutationTest", "--stacktrace")
        assertEquals(TaskOutcome.UP_TO_DATE, rerun.task(":app:compileKomustKotlin")?.outcome, rerun.output)
        assertEquals(TaskOutcome.UP_TO_DATE, rerun.task(":app:mutationTest")?.outcome, rerun.output)
        assertTrue(
            rerun.output.contains("komust: mutationTest is up-to-date — reports →") &&
                rerun.output.contains("build/komust"),
            rerun.output,
        )

        // The source is unchanged but the Git scope is now empty.
        git(dir, "add", "app/src/main/kotlin/fixture/Calc.kt")
        git(dir, "commit", "-m", "keep the scale change")
        val committed = gradle(dir, "mutationTest", "--stacktrace")
        assertEquals(TaskOutcome.SUCCESS, committed.task(":app:compileKomustKotlin")?.outcome, committed.output)
        assertFalse(report.readText().contains("\"enclosingSymbol\": \"scale\""), report.readText())
        assertFalse(mutation.readBytes().containsUtf8("mutantActive"), "the empty scope left a woven guard")

        val verified = gradle(dir, "clean", "mutationTest", "--verified", "compileKomustKotlin", "--stacktrace")
        assertEquals(TaskOutcome.SUCCESS, verified.task(":app:mutationTest")?.outcome, verified.output)
        assertEquals(TaskOutcome.SUCCESS, verified.task(":app:compileKomustKotlin")?.outcome, verified.output)
        assertTrue(komustDir.resolve("verified-report.json").isFile, verified.output)
        assertFalse(report.exists(), "verified mode produced a legacy report")

        val persistedVerdict = komustDir.resolve("verdict-cache/previous.json")
        persistedVerdict.parentFile.mkdirs()
        persistedVerdict.writeText("{}")
        val verifiedOnly = gradle(dir, "mutationTest", "--verified", "--stacktrace")
        assertEquals(TaskOutcome.SUCCESS, verifiedOnly.task(":app:mutationTest")?.outcome, verifiedOnly.output)
        assertEquals(null, verifiedOnly.task(":app:compileKomustKotlin"), verifiedOnly.output)
        assertTrue(persistedVerdict.isFile, "verified mode removed saved verdict state")

        git(app, "init", "--initial-branch=main")
        git(app, "add", "src")
        git(app, "-c", "user.name=komust smoke", "-c", "user.email=smoke@komust.test", "commit", "-m", "nested baseline")
        val source = app.resolve("src/main/kotlin/fixture/Calc.kt")
        source.writeText(source.readText().replace("b * Inputs.factor(a)", "Inputs.factor(a) * b"))
        val nested = gradle(dir, "mutationTest", "--stacktrace")
        assertEquals(TaskOutcome.SUCCESS, nested.task(":app:mutationTest")?.outcome, nested.output)
        assertTrue(report.readText().contains("\"path\": \"src/main/kotlin/fixture/Calc.kt\""), report.readText())

        // An existing fixture can lose its final Kotlin production source.
        source.delete()
        gradle(dir, "compileKomustKotlin", "--stacktrace")
        assertFalse(mutation.exists(), "stale mutation class remains after removing its source")
        assertFalse(komustDir.resolve("mutants-main.json").exists(), "stale manifest remains after removing its source")
    }

    @Test
    fun `explicit scope works from a subproject in an exported build`(@TempDir dir: File) {
        writeFixture(dir, commitBaseline = false)
        val source = "app/src/main/kotlin/fixture/Calc.kt"
        val app = dir.resolve("app")
        val scope = """{"version":1,"files":[{"path":"$source","wholeFile":true}]}"""
        app.resolve("selection.json").writeText(scope)

        val explicit = gradle(dir, ":app:mutationTest", "--scope", "selection.json", "--refresh-dependencies")
        assertEquals(TaskOutcome.SUCCESS, explicit.task(":app:mutationTest")?.outcome, explicit.output)
        assertTrue(app.resolve("build/komust/report.json").readText().contains(source))

        val patterns = gradle(dir, ":app:mutationTest", "--files", source)
        assertEquals(TaskOutcome.SUCCESS, patterns.task(":app:mutationTest")?.outcome, patterns.output)
        assertTrue(app.resolve("build/komust/report.json").readText().contains(source))

        val discovery = gradle(dir, ":app:mutationDiscover", "--scope", "selection.json")
        assertEquals(TaskOutcome.SUCCESS, discovery.task(":app:mutationDiscover")?.outcome, discovery.output)
        assertTrue(app.resolve("build/komust/authored-edits-main.json").readText().contains(source))
    }

    private fun gradle(dir: File, vararg args: String) =
        GradleRunner.create()
            .withProjectDir(dir)
            .withArguments(*args)
            .forwardOutput()
            .build()

    private fun writeFixture(dir: File, commitBaseline: Boolean = true) {
        dir.resolve("settings.gradle.kts").writeText(
            """
            pluginManagement {
                repositories {
                    maven { url = uri("$testMavenRepo") }
                    gradlePluginPortal()
                    mavenCentral()
                }
            }
            dependencyResolutionManagement {
                repositories {
                    maven { url = uri("$testMavenRepo") }
                    mavenCentral()
                }
            }
            rootProject.name = "fixture"
            include("app")
            """.trimIndent(),
        )
        val project = dir.resolve("app").apply { mkdir() }
        project.resolve("build.gradle.kts").writeText(
            """
            plugins {
                kotlin("jvm") version "$kotlinVersion"
                id("io.komust") version "$komustVersion"
            }
            dependencies {
                testImplementation("org.junit.jupiter:junit-jupiter:5.11.4")
                testRuntimeOnly("org.junit.platform:junit-platform-launcher")
            }
            kotlin { jvmToolchain(21) }
            tasks.test {
                useJUnitPlatform()
                doLast {
                    layout.buildDirectory.file("test-launcher-version.txt").get().asFile
                        .writeText(javaLauncher.get().metadata.javaRuntimeVersion)
                }
            }
            """.trimIndent(),
        )

        val main = project.resolve("src/main/kotlin/fixture").apply { mkdirs() }
        val test = project.resolve("src/test/kotlin/fixture").apply { mkdirs() }
        main.resolve("Calc.kt").writeText(
            """
            package fixture

            import io.komust.runtime.SuppressMutations

            class Calc {
                @SuppressMutations
                fun add(a: Int, b: Int): Int = a + b
                fun scale(a: Int, b: Int): Int = a * Inputs.factor(b)
            }
            """.trimIndent(),
        )
        test.resolve("CalcTest.kt").writeText(
            """
            package fixture

            import org.junit.jupiter.api.Test
            import org.junit.jupiter.api.Assertions.assertEquals
            import org.junit.jupiter.api.Assertions.assertTrue

            class CalcTest {
                @Test fun addExact() { assertEquals(5, Calc().add(2, 3)) }
                @Test fun scaleLoose() { assertTrue(Calc().scale(3, 4) > 0) }
            }
            """.trimIndent(),
        )
        project.resolve("src/main/java/fixture").apply { mkdirs() }.resolve("Inputs.java").writeText(
            """
            package fixture;

            public class Inputs {
                static int factor(int value) throws Exception {
                    try (var resource = Inputs.class.getResourceAsStream("/factor.txt")) {
                        return value * Integer.parseInt(new String(resource.readAllBytes()).trim());
                    }
                }
            }
            """.trimIndent(),
        )
        project.resolve("src/test/java/fixture").apply { mkdirs() }.resolve("ResourceTest.java").writeText(
            """
            package fixture;

            import org.junit.jupiter.api.Test;
            import static org.junit.jupiter.api.Assertions.assertTrue;

            class ResourceTest {
                @Test void scaleFromResource() throws Exception {
                    try (var resource = getClass().getResourceAsStream("/minimum.txt")) {
                        int minimum = Integer.parseInt(new String(resource.readAllBytes()).trim());
                        assertTrue(new Calc().scale(3, 4) >= minimum);
                    }
                }
            }
            """.trimIndent(),
        )
        project.resolve("src/main/resources").apply { mkdirs() }.resolve("factor.txt").writeText("1\n")
        project.resolve("src/test/resources").apply { mkdirs() }.resolve("minimum.txt").writeText("1\n")

        if (commitBaseline) {
            git(dir, "init", "--initial-branch=main")
            git(dir, "config", "user.email", "smoke@komust.test")
            git(dir, "config", "user.name", "komust smoke")
            git(dir, "add", "-A")
            git(dir, "commit", "-m", "fixture baseline")
        }

        // The modified-files diff: edit `scale` only. `add` stays out of scope.
        main.resolve("Calc.kt").writeText(
            """
            package fixture

            import io.komust.runtime.SuppressMutations

            class Calc {
                @SuppressMutations
                fun add(a: Int, b: Int): Int = a + b
                fun scale(a: Int, b: Int): Int = b * Inputs.factor(a)
            }
            """.trimIndent(),
        )
    }

    private fun git(dir: File, vararg args: String) {
        val code = ProcessBuilder(listOf("git", *args))
            .directory(dir)
            .inheritIO()
            .start()
            .waitFor()
        check(code == 0) { "git ${args.joinToString(" ")} failed ($code)" }
    }

    private fun ByteArray.containsUtf8(needle: String): Boolean =
        String(this, Charsets.ISO_8859_1).contains(needle)
}
