package io.komust.gradle

import org.gradle.api.GradleException
import org.w3c.dom.Element
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardCopyOption.COPY_ATTRIBUTES
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import java.util.HexFormat
import java.util.Properties
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.io.path.extension

internal data class ReplayEdit(
    val path: String,
    val startOffset: Int,
    val endOffset: Int,
    val original: String,
    val replacement: String,
) {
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

internal enum class ReplayStage(val label: String) {
    ORIGINAL("original"),
    LITERAL("literal"),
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
    val projectDirectory: Path,
    val exitCode: Int,
    val tests: List<ReplayTest>,
    val metadata: String,
    val log: Path,
) {
    fun requireHealthyBaseline() {
        val reason = when {
            exitCode != 0 -> "Gradle exited with $exitCode"
            tests.any { it.outcome == ReplayTestOutcome.FAILED } -> "the task reported a test failure"
            tests.none { it.outcome == ReplayTestOutcome.PASSED } -> "no passing tests executed (empty or entirely skipped suite)"
            else -> return
        }
        throw GradleException("Replay stopped: ${stage.label} baseline is unhealthy: $reason.\n${Files.readString(log)}")
    }
}

internal data class ReplayInputs(val source: String, val fingerprint: String, val wrapper: String)

internal class LiteralReplay(
    private val projectRoot: Path,
    private val scratchRoot: Path,
    private val testTask: String,
    private val offline: Boolean,
    private val buildOutput: Path = projectRoot.resolve("build"),
) {
    fun replay(
        edit: ReplayEdit,
        reportInputs: (ReplayInputs) -> Unit = {},
        observe: (ReplayRun) -> Unit = {},
    ): List<ReplayRun> {
        val snapshot = scratchRoot.resolve("inputs")
        copyTree(projectRoot, snapshot, setOf(buildOutput) + PRIVATE_ROOT_DIRS.map(projectRoot::resolve))
        val wrapper = snapshot.resolve("gradlew")
        if (!Files.isRegularFile(wrapper) || !Files.isExecutable(wrapper)) {
            throw GradleException("Literal replay requires an executable consumer wrapper at ${projectRoot.resolve("gradlew")}.")
        }
        val relativeSource = Path.of(edit.path)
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
        reportInputs(ReplayInputs(original, fingerprint(snapshot), wrapperProperties.getProperty("distributionUrl")))

        val initScript = scratchRoot.resolve("capture.gradle")
        javaClass.getResourceAsStream("literal-replay.init.gradle")!!.use { Files.copy(it, initScript) }

        return ReplayStage.entries.map { stage ->
            val stageRoot = scratchRoot.resolve(stage.label)
            val project = stageRoot.resolve("project")
            copyTree(snapshot, project)
            if (stage == ReplayStage.LITERAL) {
                Files.writeString(project.resolve(snapshot.relativize(source)), replacement)
            }
            val run = runTest(stage, stageRoot, project, initScript)
            observe(run)
            if (stage != ReplayStage.LITERAL) run.requireHealthyBaseline()
            run
        }
    }

    private fun runTest(stage: ReplayStage, stageRoot: Path, project: Path, initScript: Path): ReplayRun {
        val xml = stageRoot.resolve("junit-xml")
        val metadata = stageRoot.resolve("metadata.txt")
        val output = stageRoot.resolve("gradle.log")
        val command = buildList {
            add("./gradlew")
            addAll(listOf("--rerun-tasks", "--no-build-cache", "--no-configuration-cache", "--no-daemon", "--console=plain"))
            if (offline) add("--offline")
            addAll(listOf("--init-script", initScript.toString()))
            add("-Dkomust.replay.testTask=$testTask")
            add("-Dkomust.replay.junitXml=$xml")
            add("-Dkomust.replay.metadata=$metadata")
            add(testTask)
        }
        val process = ProcessBuilder(command)
            .directory(project.toFile())
            .redirectErrorStream(true)
            .redirectOutput(output.toFile())
            .start()
        val shutdown = Thread { stopReplayProcess(process) }
        Runtime.getRuntime().addShutdownHook(shutdown)
        val status = try {
            process.waitFor()
        } catch (interrupted: InterruptedException) {
            stopReplayProcess(process)
            Thread.currentThread().interrupt()
            throw GradleException("Literal replay interrupted during ${stage.label}.", interrupted)
        } finally {
            runCatching { Runtime.getRuntime().removeShutdownHook(shutdown) }
        }

        return ReplayRun(
            stage, project, status, readReplayTests(xml),
            if (Files.isRegularFile(metadata)) Files.readString(metadata) else "",
            output,
        )
    }

    private companion object {
        val PRIVATE_ROOT_DIRS = setOf(".git", ".gradle", ".kotlin")
    }
}

private fun stopReplayProcess(process: Process) {
    val descendants = process.descendants().use { it.toList() }
    descendants.asReversed().forEach { it.destroyForcibly() }
    process.destroyForcibly()
}

private fun copyTree(source: Path, destination: Path, excludes: Set<Path> = emptySet()) {
    Files.walkFileTree(source, object : SimpleFileVisitor<Path>() {
        override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
            if (dir in excludes) return FileVisitResult.SKIP_SUBTREE
            Files.createDirectories(destination.resolve(source.relativize(dir)))
            return FileVisitResult.CONTINUE
        }

        override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
            if (file in excludes) return FileVisitResult.CONTINUE
            if (!attrs.isRegularFile) {
                throw GradleException("Literal replay cannot safely copy a symbolic link or special input: $file")
            }
            Files.copy(file, destination.resolve(source.relativize(file)), COPY_ATTRIBUTES)
            return FileVisitResult.CONTINUE
        }
    })
}

private fun fingerprint(root: Path): String {
    val digest = MessageDigest.getInstance("SHA-256")
    val hashFile = MessageDigest.getInstance("SHA-256")
    Files.walk(root).use { paths ->
        paths.filter { Files.isRegularFile(it) }.sorted().forEach { path ->
            digest.update(root.relativize(path).toString().toByteArray())
            digest.update(0)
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
            val cases = parser.parse(file.toFile()).getElementsByTagName("testcase")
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
