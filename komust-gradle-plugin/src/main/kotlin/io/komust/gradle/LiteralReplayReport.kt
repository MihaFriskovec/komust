package io.komust.gradle

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

internal enum class ReplayStatus {
    KILLED, SURVIVED, UNCOVERED, INVALID, UNSUPPORTED, INCONCLUSIVE, BASELINE_FAILED,
}

internal data class ReplayVerdict(
    val status: ReplayStatus,
    val reason: String,
    val cutoff: String? = null,
    val taskPath: String? = null,
    val eventId: String? = null,
    val evidenceStage: ReplayStage? = null,
)

internal fun replayVerdict(edit: ReplayEdit, runs: List<ReplayRun>, stopped: Exception?, route: ReplayRoute? = null): ReplayVerdict {
    if (stopped is ReplayBaselineException && runs.none { it.stage == ReplayStage.RESTORED }) {
        return ReplayVerdict(ReplayStatus.BASELINE_FAILED, stopped.message.orEmpty().substringBefore('\n'),
            cutoff = stopped.cutoff)
    }

    val interrupted = stopped != null
    val requiredRuns = runs.filter { run ->
        !run.stage.ir && run.stage != ReplayStage.PRIORITY && !(run.stage == ReplayStage.RESTORED && interrupted)
    }
    val incomplete = requiredRuns.firstNotNullOfOrNull { run ->
        run.rebuilds.filter { !it.completed || (it.module == edit.module && it.status == "NO_SOURCES") }
            // An upstream failure can prevent several downstream tasks from running.
            .minByOrNull { rebuild ->
                when {
                    rebuild.status == "NOT_RUN" -> 2
                    rebuild.module != edit.module -> 1
                    else -> 0
                }
            }
            ?.let { run to it }
    }
    val diagnostic = runs.filter { it.stage == ReplayStage.LITERAL }.firstNotNullOfOrNull { compilerDiagnostic(it, edit) }
    if (diagnostic != null) {
        return ReplayVerdict(ReplayStatus.INVALID, "The Kotlin compiler rejected the literal edit at ${edit.path}: $diagnostic")
    }
    if (incomplete != null) {
        val (run, rebuild) = incomplete
        val reason = "${run.stage.label} ${rebuild.module} (${rebuild.taskPath}): ${rebuild.reason}"
        return ReplayVerdict(ReplayStatus.INCONCLUSIVE, "Required JVM recompilation was incomplete. $reason", cutoff = reason,
            taskPath = rebuild.taskPath)
    }

    val qualifiedIr = route?.activationId != null
    val original = runs.filter { it.stage == if (qualifiedIr) ReplayStage.IR_INACTIVE else ReplayStage.ORIGINAL }
    val active = runs.filter { it.stage == if (qualifiedIr) ReplayStage.IR_ACTIVE else ReplayStage.LITERAL }
    val confirmation = runs.filter {
        it.stage == if (qualifiedIr) ReplayStage.IR_ACTIVE_CONFIRMATION else ReplayStage.CONFIRMATION
    }
    val restored = runs.filter { it.stage == if (qualifiedIr) ReplayStage.IR_INACTIVE_CONFIRMATION else ReplayStage.RESTORED }
    val mutationRuns = active + confirmation + restored
    val cutoff = stopped?.message?.substringBefore('\n')
        ?: mutationRuns.firstNotNullOfOrNull { it.cutoff }
        ?: mutationRuns.firstOrNull { !it.observation.complete }
        ?.let { "${it.stage.label} ${it.taskPath} did not produce a complete JUnit Platform trace" }

    if (stopped == null && original.any { it.observation.events.isEmpty() && it.tests.isNotEmpty() }) {
        return ReplayVerdict(ReplayStatus.UNSUPPORTED, "A declared task does not expose JUnit Platform leaf and container events.")
    }
    val confirmedFailures = confirmation.flatMap { it.triplets() }
        .filter { it.second.outcome == "FAILED" }
        .associate { (run, event) -> (run.taskPath to event.id) to event.detail }
    val baselinePasses = original.filter { it.exitCode == 0 && it.observation.complete }.flatMap { it.triplets() }
        .filter { it.second.outcome == "PASSED" }
        .map { (run, event) -> run.taskPath to event.id }.toSet()
    val restoredEvents = restored.flatMap { it.triplets() }
        .groupBy({ (run, event) -> run.taskPath to event.id }, { (_, event) -> event })
    val restoredTraces = restored.associateBy { it.taskPath }
    val killingEvent = active.flatMap { it.triplets() }.firstOrNull { (run, event) ->
        val key = run.taskPath to event.id
        val restoredOutcomes = restoredEvents[key].orEmpty()
        // An incomplete restored trace can lack this event. A contrary outcome still defeats attribution.
        val consistentRestore = restoredOutcomes.all { it.outcome == "PASSED" } &&
            (restoredOutcomes.isNotEmpty() || (cutoff != null && restoredTraces[run.taskPath]?.observation?.complete != true))
        event.outcome == "FAILED" && event.detail.isNotBlank() && key in baselinePasses &&
            consistentRestore && confirmedFailures[key] == event.detail
    }
    if (killingEvent != null) {
        val (run, event) = killingEvent
        return ReplayVerdict(ReplayStatus.KILLED, event.detail, cutoff, run.taskPath, event.id, run.stage)
    }

    if (stopped is ReplayBaselineException) {
        return ReplayVerdict(ReplayStatus.BASELINE_FAILED, stopped.message.orEmpty().substringBefore('\n'),
            cutoff = stopped.cutoff)
    }

    val healthyOriginal = original.isNotEmpty() && original.size == restored.size &&
        (original + restored).all { it.exitCode == 0 && it.observation.complete }
    if (cutoff != null || !healthyOriginal || original.inventory() != restored.inventory()) {
        return ReplayVerdict(ReplayStatus.INCONCLUSIVE, "The original and restored opportunities could not be verified.", cutoff)
    }
    val evidenceStage = active.firstOrNull()?.stage
    if (active.any { it.observation.events.any { event -> event.outcome == "ABORTED" } }) {
        return ReplayVerdict(ReplayStatus.INCONCLUSIVE, "At least one eligible leaf or container aborted during the edited run.",
            evidenceStage = evidenceStage)
    }
    if (!active.matches(original)) {
        return ReplayVerdict(ReplayStatus.INCONCLUSIVE, "Edited outcomes or opportunities differed without a reproducible attributed failure.",
            evidenceStage = evidenceStage)
    }
    if (active.all { it.observation.reach.visits == 0 }) {
        return ReplayVerdict(ReplayStatus.UNCOVERED, "The qualified probe completed in every edited test JVM and observed zero visits.",
            evidenceStage = evidenceStage)
    }
    if (confirmation.matches(original) && active.provesReach() && confirmation.provesReach()) {
        val reason = if (qualifiedIr) {
            "The exact edit was reached in both complete IR activations, with matching independent literal executions."
        } else {
            "The exact edit was reached in both complete, independent literal executions."
        }
        return ReplayVerdict(ReplayStatus.SURVIVED, reason, evidenceStage = evidenceStage)
    }
    return ReplayVerdict(ReplayStatus.INCONCLUSIVE, "Exact expression reach or independent literal confirmation is unavailable.")
}

private fun ReplayRun.triplets() = observation.events.filter(ReplayEvent::terminal).map { this to it }

private fun List<ReplayRun>.inventory() = flatMap { it.triplets() }
    .groupingBy { (run, event) -> listOf(run.taskPath, event.kind, event.id, event.outcome) }.eachCount()

private fun List<ReplayRun>.matches(baseline: List<ReplayRun>): Boolean =
    size == baseline.size && all { it.exitCode == 0 && it.observation.complete } && inventory() == baseline.inventory()

private fun List<ReplayRun>.provesReach(): Boolean =
    all { it.observation.reach.visits != null } && any { (it.observation.reach.visits ?: 0) > 0 }

private val kotlinDiagnostic = Regex("^e: (.+?\\.kt):[0-9]+(?::[0-9]+)?(?:\\s|$).*")

private fun compilerDiagnostic(run: ReplayRun, edit: ReplayEdit): String? {
    val task = edit.module.trimEnd(':') + ":compileKotlin"
    if (task !in run.failedTasks || !Files.isRegularFile(run.log)) return null
    val source = run.projectDirectory.resolve(edit.replayPath).toRealPath()
    var currentTask: String? = null
    return Files.newBufferedReader(run.log).useLines { lines ->
        lines.firstOrNull { line ->
            if (line.startsWith("> Task ")) currentTask = line.removePrefix("> Task ").substringBefore(' ')
            val reported = kotlinDiagnostic.matchEntire(line)?.groupValues?.get(1)
            if (currentTask != task || reported == null) return@firstOrNull false
            val path = runCatching {
                if (reported.startsWith("file:")) Path.of(URI(reported)) else Path.of(reported)
            }.getOrNull() ?: return@firstOrNull false
            path.isAbsolute && runCatching { path.toRealPath() == source }.getOrDefault(false)
        }
    }
}

internal fun writeReplayReport(
    file: Path,
    edit: ReplayEdit,
    paths: List<String>,
    inputs: ReplayInputs?,
    runs: List<ReplayRun>,
    verdict: ReplayVerdict,
    priority: ReplayTestPriority? = null,
    testTimeoutSeconds: Int? = null,
    reuse: ReusedReplayVerdict? = null,
    cacheEnabled: Boolean = false,
    inputProof: String? = null,
    route: ReplayRoute? = null,
): JsonObject {
    val report = buildJsonObject {
        put("schemaVersion", 1)
        put("edit", buildJsonObject {
            put("id", edit.authoredId ?: edit.witnessFingerprint())
            put("module", edit.module)
            put("declaration", edit.declaration)
            put("path", edit.path)
            put("startOffset", edit.startOffset)
            put("endOffset", edit.endOffset)
            put("original", edit.original)
            put("replacement", edit.replacement)
        })
        put("tasks", buildJsonArray { paths.forEach { add(it) } })
        put("priority", if (priority == null) JsonNull else buildJsonObject {
            put("taskPath", priority.taskPath)
            put("pattern", priority.pattern)
        })
        if (testTimeoutSeconds != null) put("testTimeoutSeconds", testTimeoutSeconds)
        put("inputsSha256", inputs?.fingerprint)
        put("wrapper", inputs?.wrapper)
        if (route != null) {
            put("backend", if (route.binding == null) "literal" else "ir")
            put("routingReason", route.reason)
            put("activationId", route.activationId)
            put("jvmClass", route.binding?.binaryClass)
        }
        put("provenance", buildJsonObject {
            put("verdict", if (reuse == null) "FRESH" else "REUSED")
            put("verdictCache", when {
                reuse != null -> "HIT"
                !cacheEnabled -> "DISABLED"
                inputProof == null -> "UNVERIFIED"
                else -> "MISS"
            })
            put("evidenceId", reuse?.evidenceId)
            put("evidenceFile", reuse?.let { file.parent.relativize(it.evidenceFile).toString() })
            put("freshTestTaskExecutions", runs.count { it.observation.events.isNotEmpty() })
        })
        put("verdict", buildJsonObject {
            put("status", verdict.status.name)
            put("reason", verdict.reason)
            put("cutoff", verdict.cutoff)
            put("taskPath", verdict.taskPath)
            put("eventId", verdict.eventId)
            put("evidenceStage", verdict.evidenceStage?.name)
        })
        put("runs", buildJsonArray {
            runs.forEach { run -> add(buildJsonObject {
                put("stage", run.stage.name)
                put("taskPath", run.taskPath)
                put("exitCode", run.exitCode)
                put("wrapperExitCode", run.wrapperExitCode)
                put("complete", run.observation.complete)
                put("cutoff", run.cutoff)
                put("metadata", run.metadata)
                put("rebuilds", buildJsonArray {
                    run.rebuilds.forEach { rebuild -> add(buildJsonObject {
                        put("module", rebuild.module)
                        put("taskPath", rebuild.taskPath)
                        put("status", rebuild.status)
                        put("reason", rebuild.reason)
                    }) }
                })
                put("tests", buildJsonArray {
                    run.tests.filter { it.output.isNotBlank() }.forEach { test -> add(buildJsonObject {
                        put("id", test.id)
                        put("output", test.output)
                    }) }
                })
                put("events", buildJsonArray {
                    run.observation.events.forEach { event -> add(buildJsonObject {
                        put("worker", event.worker)
                        put("kind", event.kind)
                        put("id", event.id)
                        put("displayName", event.displayName)
                        put("outcome", event.outcome)
                        put("failure", event.detail.takeIf { event.outcome == "FAILED" || event.outcome == "ABORTED" })
                        put("detail", event.detail.ifBlank { null })
                        put("artifact", event.artifact.ifBlank { null })
                    }) }
                })
                put("reach", buildJsonObject {
                    put("site", run.observation.reach.site)
                    put("editSha256", run.observation.reach.editSha256)
                    val count = run.observation.reach.visits
                    if (count == null) put("visits", JsonNull) else put("visits", count)
                    put("observations", buildJsonArray {
                        run.observation.reach.observations.forEach { visit -> add(buildJsonObject {
                            put("worker", visit.worker)
                            put("eventId", visit.testId.ifBlank { null })
                            put("artifact", visit.artifact)
                            put("detail", visit.detail)
                        }) }
                    })
                })
            }) }
        })
    }
    Files.createDirectories(file.parent)
    val temporary = Files.createTempFile(file.parent, "replay-", ".tmp")
    try {
        Files.writeString(temporary, Json { prettyPrint = true }.encodeToString(report) + "\n")
        Files.move(temporary, file, ATOMIC_MOVE, REPLACE_EXISTING)
    } finally {
        Files.deleteIfExists(temporary)
    }
    return report
}
