package io.komust.gradle

import io.komust.scope.AuthoredCatalog
import io.komust.scope.AuthoredEdit
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.gradle.testfixtures.ProjectBuilder
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.DisabledOnOs
import org.junit.jupiter.api.condition.OS
import org.junit.jupiter.api.io.TempDir
import java.io.File

class VerifiedCampaignTest {
    @Test
    @DisabledOnOs(OS.WINDOWS)
    fun `campaign continues after an edited timeout and stops on a baseline timeout`(@TempDir temp: File) {
        val root = temp.resolve("consumer").apply { mkdir() }
        val output = root.resolve("build")
        val project = ProjectBuilder.builder().withProjectDir(root).build()
        val task = project.tasks.register("mutationTest", MutationTestTask::class.java).get().apply {
            outputDirectory.set(output)
            verifiedRoot.set(root)
            verifiedStandalone.set(true)
            verifiedTestTasks.set(listOf(":test"))
            verifiedTimeout.set("1")
            verifiedOffline.set(true)
            verifiedBuildOutputs.set(listOf(output.absolutePath))
            verifiedSystemProperties.put("fixtureBaseline", temp.resolve("baseline-ran").absolutePath)
            kotlinVersion.set("2.4.0")
        }

        val source = "fun value() = 1"
        root.resolve("Sample.kt").writeText(source)
        val edits = (2..4).map { replacement ->
            AuthoredEdit.create(":", "main", "Sample.kt", "value", source.lastIndex, source.length,
                "1", replacement.toString(), "constant-boundary", "default")
        }
        val catalog = output.resolve("authored.json")
        AuthoredCatalog.write(catalog.toPath(), edits)
        task.verifiedCatalog.from(catalog)
        root.resolve("gradle/wrapper/gradle-wrapper.properties").apply {
            parentFile.mkdirs()
            writeText("distributionUrl=fixture")
        }
        root.resolve("gradlew").apply {
            writeText(
                $$"""
                #!/bin/sh
                set -eu
                for arg do
                    case "$arg" in
                        -Dkomust.replay.capture=*) capture=${arg#*=} ;;
                        -DfixtureBaseline=*) baseline=${arg#*=} ;;
                    esac
                done
                task="$capture/task-0"
                if [ "${capture##*/}" = original ] && [ ! -e "$baseline" ]; then
                    touch "$baseline" "$task/task-completed"
                    mkdir "$task/junit-xml"
                    printf '%s\n' '<testsuite><testcase classname="Fixture" name="passes"/></testsuite>' > "$task/junit-xml/test.xml"
                    exit 0
                fi
                touch "$task/test-started"
                exec sleep 15
                """.trimIndent(),
            )
            check(setExecutable(true))
        }

        val failure = assertThrows(ReplayTimeoutException::class.java, task::runVerifiedCampaign)
        assertEquals(ReplayStage.ORIGINAL, failure.stage)
        val report = Json.parseToJsonElement(output.resolve(MutationTestTask.VERIFIED_REPORT).readText()).jsonObject
        assertFalse(report.getValue("complete").jsonPrimitive.boolean)
        val findings = report.getValue("findings").jsonArray.map { it.jsonObject }
        val findingIds = findings.map { it.getValue("edit").jsonObject.getValue("id").jsonPrimitive.content }
        assertEquals(edits.take(2).map { it.id }, findingIds)
        val timedOutStages = findings.map { finding ->
            val evidence = output.resolve(finding.getValue("evidence").jsonPrimitive.content)
            Json.parseToJsonElement(evidence.readText()).jsonObject.getValue("runs").jsonArray
                .last().jsonObject.getValue("stage").jsonPrimitive.content
        }
        assertEquals(listOf("LITERAL", "ORIGINAL"), timedOutStages)
    }
}
