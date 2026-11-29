package io.komust.gradle

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.TaskAction
import org.gradle.api.tasks.options.Option
import org.gradle.work.DisableCachingByDefault
import java.nio.file.Files

@DisableCachingByDefault(because = "A literal replay always runs fresh builds and tests")
abstract class LiteralReplayTask : DefaultTask() {
    @get:Internal abstract val rootDirectory: DirectoryProperty
    @get:Internal abstract val buildOutput: DirectoryProperty
    @get:Internal abstract val standalone: Property<Boolean>
    @get:Internal abstract val offline: Property<Boolean>
    @get:Internal abstract val testTask: Property<String>
    @get:Internal abstract val authoredCatalog: RegularFileProperty
    @get:Internal abstract val authoredEditId: Property<String>

    @Option(option = "edit", description = "Replay one identity from the mutationDiscover catalog.")
    fun selectAuthoredEdit(value: String) = authoredEditId.set(value)

    @Option(option = "test-task", description = "The existing Gradle Test task to replay.")
    fun selectTestTask(value: String) = testTask.set(value)

    @get:Internal abstract val source: Property<String>
    @Option(option = "source", description = "The Kotlin file path relative to the consumer root.")
    fun selectSource(value: String) = source.set(value)

    @get:Internal abstract val startOffset: Property<String>
    @Option(option = "start-offset", description = "The zero-based UTF-16 offset where the edit starts.")
    fun selectStartOffset(value: String) = startOffset.set(value)

    @get:Internal abstract val endOffset: Property<String>
    @Option(option = "end-offset", description = "The exclusive UTF-16 offset where the edit ends.")
    fun selectEndOffset(value: String) = endOffset.set(value)

    @get:Internal abstract val original: Property<String>
    @Option(option = "original", description = "The exact source text at the supplied offsets.")
    fun selectOriginal(value: String) = original.set(value)

    @get:Internal abstract val replacement: Property<String>
    @Option(option = "replacement", description = "The replacement Kotlin source text.")
    fun selectReplacement(value: String) = replacement.set(value)

    @TaskAction
    fun runReplay() {
        if (!standalone.get()) {
            throw GradleException("Literal replay currently requires a standalone, one-module Gradle build.")
        }
        val root = rootDirectory.get().asFile.toPath().normalize()
        val output = buildOutput.get().asFile.toPath().normalize()
        if (output == root || !output.startsWith(root)) {
            throw GradleException("Literal replay requires the Gradle build directory inside the consumer project.")
        }
        val testPath = ":" + required(testTask, "test-task").removePrefix(":")
        if (!testPath.matches(Regex(":[A-Za-z0-9_][A-Za-z0-9_.-]*"))) {
            throw GradleException("Literal replay requires an explicit Test task in the consumer root project.")
        }
        val id = authoredEditId.orNull
        val edit = if (id == null) {
            ReplayEdit(
                required(source, "source"),
                parseOffset(startOffset, "start-offset"),
                parseOffset(endOffset, "end-offset"),
                required(original, "original"),
                required(replacement, "replacement"),
            )
        } else {
            if (listOf(source, startOffset, endOffset, original, replacement).any { it.isPresent }) {
                throw GradleException("--edit cannot be combined with explicit source edit options.")
            }
            readAuthoredReplayEdit(authoredCatalog.get().asFile.toPath(), id, root)
        }
        val scratch = Files.createTempDirectory("komust-literal-replay-")
        try {
            val runs = LiteralReplay(root, scratch, testPath, offline.get(), output).replay(edit, { inputs ->
                val start = inputs.source.take(edit.startOffset)
                val end = inputs.source.take(edit.endOffset)
                logger.lifecycle("komust: literal replay $testPath with fresh tasks, build-cache and verdict reuse off")
                if (id != null) logger.lifecycle("komust: authored edit $id")
                logger.lifecycle("komust: ${edit.path}:${location(start)}-${location(end)} [${edit.startOffset}, ${edit.endOffset})")
                logger.lifecycle("komust: -${edit.original}\nkomust: +${edit.replacement}")
                logger.lifecycle("komust: inputs SHA-256=${inputs.fingerprint}; wrapper=${inputs.wrapper}; offline=${offline.get()}")
            }, { run ->
                logger.lifecycle("komust: ${run.stage.label} $testPath exit=${run.exitCode} tests=${run.tests.size}")
                if (run.metadata.isNotBlank()) logger.lifecycle(run.metadata)
                run.tests.forEach { test ->
                    logger.lifecycle("komust: ${test.id} ${test.outcome}${test.failure?.let { " $it" }.orEmpty()}")
                    if (test.output.isNotBlank()) logger.lifecycle(test.output)
                }
            })

            val baseline = runs.first().tests.map { it.id to it.outcome }
            if (runs.last().tests.map { it.id to it.outcome } != baseline) {
                throw GradleException("Replay inconclusive: original and restored test inventories or outcomes differ.")
            }
            val literal = runs[1]
            val opportunities = baseline.map { (id, outcome) -> id to (outcome != ReplayTestOutcome.SKIPPED) }
            if (literal.tests.map { it.id to (it.outcome != ReplayTestOutcome.SKIPPED) } != opportunities ||
                (literal.exitCode != 0 && literal.tests.none { it.outcome == ReplayTestOutcome.FAILED })
            ) {
                throw GradleException("Replay inconclusive: literal test execution did not reproduce the baseline inventory.\n${Files.readString(literal.log)}")
            }
        } finally {
            if (!scratch.toFile().deleteRecursively()) {
                logger.warn("komust: could not remove isolated replay directory $scratch")
            }
        }
    }

    private fun required(property: Property<String>, name: String): String =
        property.orNull ?: throw GradleException("Literal replay requires --$name.")

    private fun parseOffset(property: Property<String>, name: String): Int =
        required(property, name).toIntOrNull() ?: throw GradleException("--$name must be an integer.")

    private fun location(prefix: String): String =
        "${prefix.count { it == '\n' } + 1}:${prefix.length - prefix.lastIndexOf('\n')}"
}
