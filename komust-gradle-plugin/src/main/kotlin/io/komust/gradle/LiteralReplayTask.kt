package io.komust.gradle

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.MapProperty
import org.gradle.api.provider.SetProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.TaskAction
import org.gradle.api.tasks.options.Option
import org.gradle.work.DisableCachingByDefault
import java.io.File
import java.nio.file.Files

@DisableCachingByDefault(because = "A literal replay always runs fresh builds and tests")
abstract class LiteralReplayTask : DefaultTask() {
    @get:Internal abstract val rootDirectory: DirectoryProperty
    @get:Internal abstract val buildOutput: DirectoryProperty
    @get:Internal abstract val buildOutputs: ListProperty<String>
    @get:Internal abstract val ownerModule: Property<String>
    @get:Internal abstract val rebuildTasks: ListProperty<String>
    @get:Internal abstract val standalone: Property<Boolean>
    @get:Internal abstract val offline: Property<Boolean>
    @get:Internal abstract val authoredCatalog: RegularFileProperty
    @get:Internal abstract val authoredEditId: Property<String>
    @get:Internal abstract val reuseVerifiedVerdict: Property<Boolean>

    @Option(option = "reuse-verified-verdict", description = "Reuse an exact verdict for a closed-input consumer build.")
    fun enableVerdictReuse(value: Boolean) = reuseVerifiedVerdict.set(value)

    @Option(option = "edit", description = "Replay one identity from the mutationDiscover catalog.")
    fun selectAuthoredEdit(value: String) = authoredEditId.set(value)

    @get:Internal abstract val qualifiedIr: Property<Boolean>
    @get:Internal abstract val replayKotlinVersion: Property<String>
    @get:Internal abstract val replayMaxWorkers: Property<Int>
    @get:Internal abstract val replayProjectProperties: MapProperty<String, String>
    @get:Internal abstract val replaySystemProperties: MapProperty<String, String>
    @get:Internal abstract val enabledOperators: SetProperty<String>
    @get:Internal abstract val disabledOperators: SetProperty<String>
    @get:Internal abstract val experimentalOperators: Property<Boolean>

    @Option(option = "qualified-ir", description = "Compare a qualified edit against repeated inactive and active IR executions.")
    fun selectQualifiedIr(value: Boolean) = qualifiedIr.set(value)

    @get:Internal abstract val testTasks: ListProperty<String>

    @Option(option = "test-task", description = "One existing Gradle Test task to replay.")
    fun selectTestTask(value: String) = testTasks.set(listOf(value))

    @Option(option = "test-tasks", description = "Ordered comma-separated paths of existing Gradle Test tasks.")
    fun selectTestTasks(value: String) = testTasks.set(value.split(','))

    @get:Internal abstract val testPriority: Property<String>

    @Option(option = "prioritize-test", description = "Try a test pattern in a declared task before running the full suites (TASK=PATTERN).")
    fun selectTestPriority(value: String) = testPriority.set(value)

    @get:Internal abstract val testTimeoutSeconds: Property<String>

    @Option(option = "test-timeout-seconds", description = "Stop replay when a Gradle Test task exceeds this budget.")
    fun selectTestTimeout(value: String) = testTimeoutSeconds.set(value)

    @get:Internal abstract val reachSite: Property<String>

    @Option(option = "reach-site", description = "Independently verified expression probe ID for the supplied edit.")
    fun selectReachSite(value: String) = reachSite.set(value)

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
            throw GradleException("Literal replay currently requires a standalone Gradle build without included builds.")
        }
        val root = rootDirectory.get().asFile.canonicalFile.toPath()
        val output = buildOutput.get().asFile.canonicalFile.toPath()
        if (output == root || !output.startsWith(root)) {
            throw GradleException("Literal replay requires the Gradle build directory inside the consumer project.")
        }
        val paths = testTasks.get().map { ":" + it.trim().removePrefix(":") }
        val pathPattern = Regex("(:[A-Za-z0-9_][A-Za-z0-9_.-]*)+")
        if (paths.isEmpty() || paths.any { !it.matches(pathPattern) } || paths.size != paths.toSet().size) {
            throw GradleException("Literal replay requires distinct existing Gradle Test paths via --test-task or --test-tasks.")
        }
        val priority = replayPriority(testPriority.orNull, paths)
        val timeout = replayTimeout(testTimeoutSeconds.orNull)
        val id = authoredEditId.orNull
        val edit = if (id == null) {
            explicitEdit()
        } else {
            if (listOf(source, startOffset, endOffset, original, replacement).any { it.isPresent }) {
                throw GradleException("--edit cannot be combined with explicit source edit options.")
            }
            readAuthoredReplayEdit(authoredCatalog.get().asFile.toPath(), id, root)
        }
        val initialRoute = if (qualifiedIr.getOrElse(false)) {
            val source = root.resolve(edit.replayPath).normalize()
            if (!source.startsWith(root) || !Files.isRegularFile(source)) {
                throw GradleException("Qualified replay requires a source inside the isolated build: ${edit.path}")
            }
            val enabled = enabledOperators.get()
            val candidate = qualifiedIrRoute(edit, Files.readString(source), replayKotlinVersion.get(),
                allowExperimentalElvis = experimentalOperators.get() || "elvis-default" in enabled)
            val operator = candidate.binding?.operator
            when {
                operator in disabledOperators.get() -> ReplayRoute(null, "The operator is disabled.")
                operator == "relational" && operator !in enabled ->
                    ReplayRoute(null, "Verified non-inline comparators require explicit relational operator opt-in.")
                else -> candidate
            }
        } else null
        val scratch = Files.createTempDirectory("komust-literal-replay-")
        val report = output.resolve("komust/replay.json")
        val runs = mutableListOf<ReplayRun>()
        var inputs: ReplayInputs? = null
        var stopped: Exception? = null
        var result = ReplayResult()
        val reuse = if (reuseVerifiedVerdict.getOrElse(false) && priority == null && timeout == null && initialRoute?.binding == null) {
            ReplayVerdictReuse(output.resolve("komust/verdict-cache"))
        } else {
            null
        }
        try {
            val pending = ReplayVerdict(ReplayStatus.INCONCLUSIVE, "Replay has not completed its original stage.",
                cutoff = "The original test tasks have not finished.")
            writeReplayReport(report, edit, paths, inputs, runs, pending, priority, timeout)
            val runner = LiteralReplay(
                root, scratch, paths, offline.get(),
                buildOutputs.get().map { File(it).canonicalFile.toPath() }.toSet() + setOf(output),
                reachSite = reachSite.orNull,
                rebuildTasks = rebuildTasks.get(),
                testTimeoutSeconds = timeout,
                priority = priority,
                verdictReuse = reuse,
                irBinding = initialRoute?.binding,
                projectProperties = replayProjectProperties.get(),
                systemProperties = replaySystemProperties.get(),
                maxWorkers = replayMaxWorkers.orNull,
            )
            result = runner.replay(edit, { replayInputs ->
                inputs = replayInputs
                val start = replayInputs.source.take(edit.startOffset)
                val end = replayInputs.source.take(edit.endOffset)
                logger.lifecycle("komust: literal replay ${paths.joinToString()} with fresh Gradle Test tasks on a verdict miss")
                if (id != null) logger.lifecycle("komust: authored edit $id")
                logger.lifecycle("komust: ${edit.path}:${location(start)}-${location(end)} [${edit.startOffset}, ${edit.endOffset})")
                logger.lifecycle("komust: -${edit.original}\nkomust: +${edit.replacement}")
                logger.lifecycle("komust: inputs SHA-256=${replayInputs.fingerprint}; wrapper=${replayInputs.wrapper}; offline=${offline.get()}")
            }, { run ->
                runs.add(run)
                logger.lifecycle("komust: ${run.stage.label} ${run.taskPath} exit=${run.exitCode} tests=${run.tests.size}")
                if (run.stage != ReplayStage.CONFIRMATION) logTests(run)
                if (run.taskPath == paths.last()) {
                    val unfinished = GradleException("Replay has not completed after ${run.stage.label}.")
                    writeReplayReport(report, edit, paths, inputs, runs, replayVerdict(edit, runs, unfinished), priority, timeout)
                }
            })
        } catch (failure: Exception) {
            stopped = failure
            throw failure
        } finally {
            val interrupted = Thread.interrupted()
            try {
                val route = initialRoute?.let { verifyIrReplay(it, runs, scratch) }
                val hit = result.reuse
                val verdict = hit?.verdict ?: replayVerdict(edit, runs, stopped, route)
                val evidence = writeReplayReport(report, edit, paths, inputs, runs, verdict, priority, timeout,
                    reuse = hit, cacheEnabled = reuse != null, inputProof = result.proof, route = route)
                if (hit != null) {
                    logger.lifecycle("komust: per-edit verdict cache hit → ${hit.evidenceFile}")
                } else {
                    val complete = stopped == null && runs.isNotEmpty() && runs.all { it.observation.complete }
                    reuse?.record(edit.witnessFingerprint(), result.proof, verdict, evidence, complete)
                    logger.lifecycle("komust: fresh Gradle test executions=${runs.count { it.observation.events.isNotEmpty() }}")
                }
                logger.lifecycle("komust: ${verdict.status}: ${verdict.reason}")
                logger.lifecycle("komust: replay report → $report")
            } finally {
                runCatching { deleteReplayTree(scratch) }.onFailure {
                    logger.warn("komust: could not remove isolated replay directory $scratch", it)
                }
                if (interrupted) Thread.currentThread().interrupt()
            }
        }
    }

    private fun explicitEdit(): ReplayEdit =
        ReplayEdit(
            required(source, "source"),
            parseOffset(startOffset, "start-offset"),
            parseOffset(endOffset, "end-offset"),
            required(original, "original"),
            required(replacement, "replacement"), module = ownerModule.get(),
        )

    private fun logTests(run: ReplayRun) {
        if (run.metadata.isNotBlank()) logger.lifecycle(run.metadata)
        run.tests.forEach { test ->
            logger.lifecycle("komust: ${test.id} ${test.outcome}${test.failure?.let { " $it" }.orEmpty()}")
            if (test.output.isNotBlank()) logger.lifecycle(test.output)
        }
    }

    private fun required(property: Property<String>, name: String): String =
        property.orNull ?: throw GradleException("Literal replay requires --$name.")

    private fun parseOffset(property: Property<String>, name: String): Int =
        required(property, name).toIntOrNull() ?: throw GradleException("--$name must be an integer.")

    private fun location(prefix: String): String =
        "${prefix.count { it == '\n' } + 1}:${prefix.length - prefix.lastIndexOf('\n')}"
}
