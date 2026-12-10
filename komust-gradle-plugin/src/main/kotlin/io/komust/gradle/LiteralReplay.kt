package io.komust.gradle

import org.gradle.api.GradleException
import org.w3c.dom.Element
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardCopyOption.COPY_ATTRIBUTES
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.PosixFileAttributeView
import java.nio.file.attribute.PosixFilePermissions
import java.security.MessageDigest
import java.util.HexFormat
import java.util.Properties
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.io.path.extension

internal data class ReplayEdit(
    val path: String,
    val startOffset: Int,
    val endOffset: Int,
    val original: String,
    val replacement: String,
    val authoredId: String? = null,
    val module: String,
    val declaration: String? = null,
    val replayPath: String = path,
) {
    // An external witness must identify both the expression and this exact patch.
    fun witnessFingerprint(): String =
        HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(
            listOf(path, startOffset, endOffset, original, replacement).joinToString("\u0000").toByteArray(),
        ))

    fun applyTo(source: String): String {
        if (startOffset !in 0..source.length || endOffset !in startOffset..source.length ||
            source.substring(startOffset, endOffset) != original
        ) {
            throw GradleException("Stale replay edit: $path [$startOffset, $endOffset) does not match the supplied original text.")
        }
        if (original == replacement) {
            throw GradleException("Literal replay requires the replacement to differ from the original text.")
        }
        return source.replaceRange(startOffset, endOffset, replacement)
    }
}

internal enum class ReplayStage(val label: String, val ir: Boolean = false, val activeIr: Boolean = false) {
    ORIGINAL("original"),
    PRIORITY("priority"),
    LITERAL("literal"),
    CONFIRMATION("confirmation"),
    IR_INACTIVE("ir-inactive", ir = true),
    IR_ACTIVE("ir-active", ir = true, activeIr = true),
    IR_INACTIVE_CONFIRMATION("ir-inactive-confirmation", ir = true),
    IR_ACTIVE_CONFIRMATION("ir-active-confirmation", ir = true, activeIr = true),
    RESTORED("restored"),
}

internal enum class ReplayTestOutcome { PASSED, FAILED, SKIPPED }

internal data class ReplayTest(
    val id: String,
    val outcome: ReplayTestOutcome,
    val failure: String?,
    val output: String,
)

internal data class ReplayRun(
    val stage: ReplayStage,
    val taskPath: String,
    val exitCode: Int,
    val wrapperExitCode: Int,
    val tests: List<ReplayTest>,
    val metadata: String,
    val log: Path,
    val observation: ReplayObservation,
    val rebuilds: List<ReplayRebuild>,
    val cutoff: String? = null,
    val compilerDiagnostic: String? = null,
) {
    fun requireHealthyBaseline() {
        val reason = when {
            cutoff != null -> cutoff
            exitCode != 0 -> "Gradle exited with $exitCode"
            tests.any { it.outcome == ReplayTestOutcome.FAILED } ||
                observation.events.any { it.outcome == "FAILED" } -> "the task reported a test failure"
            tests.none { it.outcome == ReplayTestOutcome.PASSED } &&
                observation.events.none { it.kind == "TEST" && it.outcome == "PASSED" } ->
                "no passing tests executed (empty or entirely skipped suite)"
            else -> return
        }
        throw ReplayBaselineException("Replay stopped: ${stage.label} baseline is unhealthy: $reason " +
            "($taskPath).\n${Files.readString(log)}", cutoff)
    }
}

internal class ReplayBaselineException(message: String, val cutoff: String? = null) : GradleException(message)

internal data class ReplayTestPriority(val taskPath: String, val pattern: String)

internal class ReplayTimeoutException(val stage: ReplayStage, val taskPath: String, seconds: Int) :
    GradleException("Literal replay timed out after ${seconds}s in ${stage.label} $taskPath.")

internal data class ReplayInputs(val source: String, val fingerprint: String, val wrapper: String)

internal data class ReplayResult(
    val proof: String? = null,
    val reuse: ReusedReplayVerdict? = null,
)


internal fun replayPriority(value: String?, paths: List<String>): ReplayTestPriority? = value?.let {
    val path = ":" + it.substringBefore('=').trim().removePrefix(":")
    val pattern = it.substringAfter('=', "").trim()
    if (path !in paths || pattern.isBlank() || pattern.startsWith('-')) {
        throw GradleException("--prioritize-test requires a declared Gradle Test task and filter in TASK=PATTERN form.")
    }
    ReplayTestPriority(path, pattern)
}

internal fun replayTimeout(value: String?): Int? = value?.let {
    it.toIntOrNull()?.takeIf { seconds -> seconds > 0 }
        ?: throw GradleException("--test-timeout-seconds must be a positive integer.")
}

internal class LiteralReplay(
    private val projectRoot: Path,
    private val scratchRoot: Path,
    private val testTasks: List<String>,
    private val offline: Boolean,
    private val buildOutputs: Set<Path> = setOf(projectRoot.resolve("build")),
    private val reachSite: String? = null,
    private val rebuildTasks: List<String> = emptyList(),
    private val testTimeoutSeconds: Int? = null,
    private val priority: ReplayTestPriority? = null,
    private val verdictReuse: ReplayVerdictReuse? = null,
    private val irBinding: IrReplayBinding? = null,
    private val projectProperties: Map<String, String> = emptyMap(),
    private val systemProperties: Map<String, String> = emptyMap(),
    private val maxWorkers: Int? = null,
) {
    // The capture scripts own this namespace.
    private val consumerSystemProperties = systemProperties.filterKeys { !it.startsWith("komust.replay.") }

    fun replay(
        edit: ReplayEdit,
        reportInputs: (ReplayInputs) -> Unit = {},
        observe: (ReplayRun) -> Unit = {},
    ): ReplayResult {
        val snapshot = scratchRoot.resolve("inputs")
        require(buildOutputs.all { it != projectRoot && it.startsWith(projectRoot) }) {
            "Literal replay requires Gradle build directories inside the consumer project."
        }
        copyTree(projectRoot, snapshot, buildOutputs, excludeBuildState = true)
        val wrapper = snapshot.resolve("gradlew")
        if (!Files.isRegularFile(wrapper) || !Files.isExecutable(wrapper)) {
            throw GradleException("Literal replay requires an executable consumer wrapper at ${projectRoot.resolve("gradlew")}.")
        }
        val relativeSource = Path.of(edit.replayPath)
        val source = snapshot.resolve(relativeSource).normalize()
        if (relativeSource.isAbsolute || !source.startsWith(snapshot) || !Files.isRegularFile(source) ||
            source.extension != "kt"
        ) {
            throw GradleException("Literal replay requires a Kotlin source path inside the consumer project: ${edit.path}")
        }
        val original = Files.readString(source)
        val replacement = edit.applyTo(original)
        val wrapperProperties = Properties()
        Files.newInputStream(snapshot.resolve("gradle/wrapper/gradle-wrapper.properties")).use(wrapperProperties::load)
        val snapshotFingerprint = fingerprint(snapshot)
        reportInputs(ReplayInputs(original, snapshotFingerprint, wrapperProperties.getProperty("distributionUrl")))

        val initScript = scratchRoot.resolve("capture.gradle")
        javaClass.getResourceAsStream("literal-replay.init.gradle")!!.use { Files.copy(it, initScript) }
        val rebuildScript = if (rebuildTasks.isEmpty()) null else scratchRoot.resolve("rebuild.gradle").also { script ->
            javaClass.getResourceAsStream("literal-rebuild.init.gradle")!!.use { Files.copy(it, script) }
        }
        val irScript = irBinding?.takeIf { it.matchesSource(original) }?.let {
            scratchRoot.resolve("qualified-ir.gradle").also { script ->
                javaClass.getResourceAsStream("qualified-ir-replay.init.gradle")!!.use { Files.copy(it, script) }
            }
        }
        val listener = scratchRoot.resolve("replay-listener.jar")
        javaClass.getResourceAsStream("/replay-listener.jar")!!.use { Files.copy(it, listener) }

        val cache = verdictReuse?.takeUnless { priority != null || testTimeoutSeconds != null || irBinding != null }
        val verdictInputs = cache?.let {
            scratchRoot.resolve("verdict-inputs.gradle").also { script ->
                javaClass.getResourceAsStream("replay-verdict-inputs.init.gradle")!!.use { Files.copy(it, script) }
            }
        }
        val snapshotKey = verdictInputs?.let {
            runCatching {
                replaySha256(listOf(
                    fingerprint(snapshot, includePermissions = true), reachSite, offline, maxWorkers, testTasks, rebuildTasks,
                    fingerprint(initScript.parent, setOf(snapshot)),
                    propertyFingerprint(projectProperties), propertyFingerprint(consumerSystemProperties),
                ).joinToString("\u0000"))
            }.getOrNull()
        }
        val editKey = edit.witnessFingerprint()
        val runs = mutableListOf<ReplayRun>()
        fun runStage(stage: ReplayStage, focused: ReplayTestPriority? = null, inputProbe: Boolean = false) {
            val stageRoot = scratchRoot.resolve(stage.label)
            val project = stageRoot.resolve("project")
            // Logs and capture files live beside the project and remain available for the final report.
            AutoCloseable { deleteReplayTree(project) }.use {
                copyTree(snapshot, project)
                if (stage == ReplayStage.LITERAL || stage == ReplayStage.CONFIRMATION || stage == ReplayStage.PRIORITY) {
                    Files.writeString(project.resolve(snapshot.relativize(source)), replacement)
                }
                val irArguments = if (stage.ir) {
                    checkNotNull(irBinding).commandArguments(checkNotNull(irScript), stageRoot, edit.module, stage.activeIr)
                } else emptyList()
                runTests(stage, stageRoot, project, initScript, rebuildScript, listener, edit, editKey,
                    focused, verdictInputs.takeIf { snapshotKey != null }, inputProbe, irArguments) { run ->
                    runs.add(run)
                    observe(run)
                }
            }
        }

        if (verdictInputs != null && snapshotKey != null && cache.mayReuse(editKey, snapshotKey) == true) {
            val verified = runCatching {
                for (stage in listOf(ReplayStage.ORIGINAL, ReplayStage.LITERAL)) {
                    runStage(stage, inputProbe = true)
                }
                cache.lookup(editKey, verdictInputProof(snapshotKey))
            }
            if (verified.exceptionOrNull()?.cause is InterruptedException || Thread.currentThread().isInterrupted) {
                verified.getOrThrow()
            }
            for (stage in listOf(ReplayStage.ORIGINAL, ReplayStage.LITERAL)) {
                deleteReplayTree(scratchRoot.resolve(stage.label))
            }
            verified.getOrNull()?.let { return ReplayResult(reuse = it) }
        }

        for (stage in ReplayStage.entries) {
            val focused = priority.takeIf { stage == ReplayStage.PRIORITY }
            if (stage == ReplayStage.PRIORITY && focused == null) continue
            if (stage.ir && irScript == null) continue
            if (stage == ReplayStage.CONFIRMATION && irScript == null && !needsConfirmation(runs)) continue
            runStage(stage, focused)
            if (stage == ReplayStage.ORIGINAL || stage == ReplayStage.RESTORED) {
                val baseline = runs.filter { it.stage == stage }
                val failed = baseline.firstOrNull {
                    it.cutoff != null || it.exitCode != 0 || it.observation.events.any { event -> event.outcome == "FAILED" }
                }
                if (failed != null) failed.requireHealthyBaseline()
                baseline.forEach(ReplayRun::requireHealthyBaseline)
            }
        }
        return ReplayResult(proof = snapshotKey?.let(::verdictInputProof))
    }

    private fun verdictInputProof(snapshotKey: String): String? {
        val fingerprints = mutableListOf<String>()
        for (stage in listOf(ReplayStage.ORIGINAL, ReplayStage.LITERAL)) {
            for (index in testTasks.indices) {
                val file = scratchRoot.resolve("${stage.label}/task-$index/verdict-inputs")
                if (!Files.isRegularFile(file)) return null
                val digest = Files.readString(file).trim()
                if (!digest.matches(Regex("[0-9a-f]{64}"))) return null
                fingerprints.add(digest)
            }
        }
        return "$snapshotKey:${replaySha256(fingerprints.joinToString("\n"))}"
    }

    private fun needsConfirmation(runs: List<ReplayRun>): Boolean =
        runs.filter { it.stage == ReplayStage.LITERAL }.any { run ->
            run.observation.events.any { it.outcome == "FAILED" } ||
                run.observation.reach.visits?.let { it > 0 } == true
        }

    private fun runTests(
        stage: ReplayStage,
        stageRoot: Path,
        project: Path,
        initScript: Path,
        rebuildScript: Path?,
        listener: Path,
        edit: ReplayEdit,
        witnessFingerprint: String,
        focused: ReplayTestPriority?,
        verdictInputs: Path?,
        inputProbe: Boolean,
        irArguments: List<String>,
        observe: (ReplayRun) -> Unit,
    ) {
        val paths = if (focused == null) testTasks else listOf(focused.taskPath)
        val captures = paths.indices.map { Files.createDirectory(stageRoot.resolve("task-$it")) }
        val output = stageRoot.resolve("gradle.log")
        val command = buildList {
            add("./gradlew")
            addAll(listOf("--rerun-tasks", "--no-build-cache", "--no-configuration-cache", "--no-daemon", "--console=plain"))
            addAll(listOf("--continue", "--init-script", initScript.toString()))
            if (rebuildScript != null) {
                addAll(listOf("--init-script", rebuildScript.toString(), "-Dkomust.replay.rebuildTasks=${rebuildTasks.joinToString(",")}"))
            }
            if (verdictInputs != null) addAll(listOf("--init-script", verdictInputs.toString()))
            if (inputProbe) add("-Dkomust.replay.inputProbe=true")
            if (offline) add("--offline")
            if (maxWorkers != null) add("--max-workers=$maxWorkers")
            add("-Dkomust.replay.testTasks=${paths.joinToString(",")}")
            add("-Dkomust.replay.capture=$stageRoot")
            add("-Dkomust.replay.listener=$listener")
            if (testTimeoutSeconds != null) add("-Dkomust.replay.testTimeout=true")
            if (reachSite != null) {
                add("-Dkomust.replay.reachSite=$reachSite")
                add("-Dkomust.replay.reachEdit=$witnessFingerprint")
            }
            addAll(irArguments)
            projectProperties.forEach { (key, value) -> add("-P$key=$value") }
            consumerSystemProperties.forEach { (key, value) -> add("-D$key=$value") }
            addAll(paths)
            if (focused != null) addAll(listOf("--tests", focused.pattern))
        }
        val execution = runCatching {
            val process = ProcessBuilder(command)
                .directory(project.toFile())
                .redirectErrorStream(true)
                .redirectOutput(output.toFile())
                .start()
            val shutdown = Thread { stopReplayProcess(process) }
            Runtime.getRuntime().addShutdownHook(shutdown)
            try {
                awaitReplayProcess(process, stage, paths.zip(captures))
            } catch (interrupted: InterruptedException) {
                stopReplayProcess(process)
                Thread.interrupted() // Read partial evidence before restoring the cancellation.
                throw GradleException("Literal replay interrupted during ${stage.label}.", interrupted)
            } finally {
                runCatching { Runtime.getRuntime().removeShutdownHook(shutdown) }
            }
        }
        val status = execution.getOrDefault(-1)
        if (inputProbe) {
            execution.getOrThrow()
            if (status != 0) throw GradleException("Could not verify ${stage.label} test inputs (wrapper exit $status).")
            return
        }
        val stopped = execution.exceptionOrNull()
        val timeout = stopped as? ReplayTimeoutException
        val rebuilds = readReplayRebuilds(stageRoot, rebuildTasks)
        val failureLog = stageRoot.resolve("failed-tasks")
        val failedTasks = if (Files.isRegularFile(failureLog)) Files.readAllLines(failureLog).toSet() else emptySet()
        val diagnostic = if (stage == ReplayStage.LITERAL) compilerDiagnostic(project, output, failedTasks, edit) else null
        val observations = captures.map { readReplayObservation(it, reachSite, witnessFingerprint) }
        val testResults = captures.map { readReplayTests(it.resolve("junit-xml")) }
        val failedTestTasks = paths.indices.filter { index ->
            observations[index].events.any { it.outcome == "FAILED" } ||
                testResults[index].any { it.outcome == ReplayTestOutcome.FAILED }
        }.mapTo(mutableSetOf()) { paths[it] }
        val remainingFailures = failedTasks - failedTestTasks
        val wrapperCutoff = if (stopped == null && status != 0 &&
            (failedTasks.isEmpty() || remainingFailures.isNotEmpty())
        ) {
            "${stage.label} wrapper exit $status without an eligible test failure explaining every failure" +
                remainingFailures.sorted().joinToString(prefix = " (", postfix = ")").takeIf {
                    remainingFailures.isNotEmpty()
                }.orEmpty()
        } else null
        paths.zip(captures).forEachIndexed { index, (taskPath, capture) ->
            val observation = observations[index]
            val tests = testResults[index]
            val metadata = capture.resolve("metadata.txt")
            val taskExitCode = when {
                taskPath in failedTestTasks || taskPath in failedTasks -> status.takeUnless { it == 0 } ?: 1
                Files.exists(capture.resolve("task-completed")) -> 0
                else -> status
            }
            val cutoff = timeout?.takeIf { it.taskPath == taskPath }?.message ?: wrapperCutoff
            observe(ReplayRun(stage, taskPath, taskExitCode, status, tests,
                if (Files.isRegularFile(metadata)) Files.readString(metadata) else "", output, observation, rebuilds,
                cutoff, diagnostic))
        }
        if (stopped?.cause is InterruptedException) Thread.currentThread().interrupt()
        if (focused != null && timeout != null) return
        execution.getOrThrow()
        if (status < 0 || status >= 128) {
            throw GradleException("Literal replay interrupted during ${stage.label} (wrapper exit $status).")
        }
    }

    private fun awaitReplayProcess(
        process: Process,
        stage: ReplayStage,
        captures: List<Pair<String, Path>>,
    ): Int {
        val seconds = testTimeoutSeconds ?: return process.waitFor()
        val budget = TimeUnit.SECONDS.toNanos(seconds.toLong())
        val starts = mutableMapOf<Path, Long>()
        while (!process.waitFor(50, TimeUnit.MILLISECONDS)) {
            val now = System.nanoTime()
            for ((taskPath, capture) in captures) {
                if (Files.exists(capture.resolve("test-started")) && !Files.exists(capture.resolve("test-finished"))) {
                    val started = starts.getOrPut(capture) { now }
                    if (now - started >= budget && !Files.exists(capture.resolve("test-finished"))) {
                        stopReplayProcess(process)
                        throw ReplayTimeoutException(stage, taskPath, seconds)
                    }
                }
            }
        }
        return process.exitValue()
    }
}

private fun stopReplayProcess(process: Process) {
    val descendants = process.descendants().use { it.toList() }
    descendants.asReversed().forEach { it.destroyForcibly() }
    process.destroyForcibly()
    val stopped = CompletableFuture.allOf(*(descendants + process.toHandle()).map { it.onExit() }.toTypedArray())
    try {
        stopped.get(2, TimeUnit.SECONDS)
    } catch (_: TimeoutException) {
        // Give the killed test JVMs time to release their captured output before reading it.
    } catch (_: InterruptedException) {
        Thread.currentThread().interrupt()
    } catch (_: ExecutionException) {
        // A process may already have been reaped when its exit future was registered.
    }
}

private fun copyTree(
    source: Path,
    destination: Path,
    excludes: Set<Path> = emptySet(),
    excludeBuildState: Boolean = false,
) {
    Files.walkFileTree(source, object : SimpleFileVisitor<Path>() {
        override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
            if (dir in excludes || (excludeBuildState && dir != source &&
                    dir.fileName.toString() in setOf(".git", ".gradle", ".kotlin"))) {
                return FileVisitResult.SKIP_SUBTREE
            }
            Files.createDirectories(destination.resolve(source.relativize(dir)))
            return FileVisitResult.CONTINUE
        }

        override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
            if (file in excludes || (excludeBuildState && file.fileName.toString() == ".git")) {
                return FileVisitResult.CONTINUE
            }
            if (!attrs.isRegularFile) {
                throw GradleException("Literal replay cannot safely copy a symbolic link or special input: $file")
            }
            Files.copy(file, destination.resolve(source.relativize(file)), COPY_ATTRIBUTES)
            return FileVisitResult.CONTINUE
        }

        override fun postVisitDirectory(dir: Path, failure: IOException?): FileVisitResult {
            if (failure != null) throw failure
            val target = destination.resolve(source.relativize(dir))
            Files.getFileAttributeView(target, PosixFileAttributeView::class.java)?.let { attributes ->
                Files.getFileAttributeView(dir, PosixFileAttributeView::class.java)?.let { original ->
                    attributes.setPermissions(original.readAttributes().permissions())
                }
            }
            return FileVisitResult.CONTINUE
        }
    })
}

private val ownerDirectoryAccess = PosixFilePermissions.fromString("rwx------")

internal fun deleteReplayTree(path: Path) {
    if (Files.isDirectory(path, NOFOLLOW_LINKS)) {
        // Copied or generated directories can be read-only. Only relax modes during disposal.
        Files.getFileAttributeView(path, PosixFileAttributeView::class.java, NOFOLLOW_LINKS)?.let { attributes ->
            val permissions = attributes.readAttributes().permissions()
            if (!permissions.containsAll(ownerDirectoryAccess)) {
                attributes.setPermissions(permissions + ownerDirectoryAccess)
            }
        }
        Files.newDirectoryStream(path).use { children -> children.forEach(::deleteReplayTree) }
    }
    Files.deleteIfExists(path)
}

private fun propertyFingerprint(properties: Map<String, String>): String =
    properties.toSortedMap().entries.joinToString("") { (key, value) -> "${key.length}:$key${value.length}:$value" }

private fun fingerprint(root: Path, excludes: Set<Path> = emptySet(), includePermissions: Boolean = false): String {
    val digest = MessageDigest.getInstance("SHA-256")
    val hashFile = MessageDigest.getInstance("SHA-256")
    Files.walk(root).use { paths ->
        paths.filter { path -> excludes.none { path.startsWith(it) } }
            .sorted().forEach { path ->
            val directory = Files.isDirectory(path)
            digest.update(if (directory) 0 else 1)
            digest.update(root.relativize(path).toString().toByteArray())
            digest.update(0)
            if (includePermissions) {
                digest.update(PosixFilePermissions.toString(Files.getPosixFilePermissions(path)).toByteArray())
            }
            if (directory) return@forEach
            Files.newInputStream(path).use { stream ->
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                var count = stream.read(buffer)
                while (count != -1) {
                    hashFile.update(buffer, 0, count)
                    count = stream.read(buffer)
                }
            }
            digest.update(hashFile.digest())
        }
    }
    return HexFormat.of().formatHex(digest.digest())
}

private fun readReplayTests(directory: Path): List<ReplayTest> {
    if (!Files.isDirectory(directory)) return emptyList()
    val parser = DocumentBuilderFactory.newInstance().apply {
        setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
        setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "")
        setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "")
    }.newDocumentBuilder()
    return Files.list(directory).use { paths ->
        paths.filter { it.extension == "xml" }.sorted().toList().flatMap { file ->
            val cases = try {
                parser.parse(file.toFile()).getElementsByTagName("testcase")
            } catch (_: org.xml.sax.SAXException) {
                // A killed Gradle worker can leave one unfinished report, alongside valid files.
                return@flatMap emptyList()
            }
            (0 until cases.length).map { index ->
                val test = cases.item(index) as Element
                val failure = (test.getElementsByTagName("failure").item(0)
                    ?: test.getElementsByTagName("error").item(0)) as? Element
                val outcome = when {
                    failure != null -> ReplayTestOutcome.FAILED
                    test.getElementsByTagName("skipped").length > 0 -> ReplayTestOutcome.SKIPPED
                    else -> ReplayTestOutcome.PASSED
                }
                val output = test.getElementsByTagName("system-out").item(0)?.textContent.orEmpty().trim()
                ReplayTest(
                    test.getAttribute("classname") + "#" + test.getAttribute("name"),
                    outcome,
                    failure?.getAttribute("message"),
                    output,
                )
            }
        }
    }
}
